// WASAPI shared-mode render buffer -> Android AAudio output.
#include "kd_audio.h"
#include <aaudio/AAudio.h>
#include <pthread.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <errno.h>
#include <unistd.h>

extern void kd_shim_set_event(uint64_t h);

#define KD_RING_FRAMES 16384

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static uint8_t *g_ring, *g_stage, *g_outbuf;
static uint32_t g_block;      // bytes per frame
static uint32_t g_rate, g_channels;
static uint32_t g_buffer_frames, g_period_frames, g_chunk_frames;
static uint32_t g_written, g_played; // absolute frame counters
static AAudioStream *g_stream;
static int g_running, g_thread_valid;
static pthread_t g_thread;
static uint64_t g_event;

static const uint8_t ksd_float[16] = {0x03,0,0,0, 0,0,0x10,0, 0x80,0,0,0xaa, 0,0x38,0x9b,0x71};
static const uint8_t ksd_pcm[16]   = {0x01,0,0,0, 0,0,0x10,0, 0x80,0,0,0xaa, 0,0x38,0x9b,0x71};

static int parse_format(const void *fmt, uint32_t *tag, uint32_t *channels, uint32_t *rate,
                        uint32_t *bits, uint32_t *block, uint32_t *aaformat)
{
    if (!fmt) return -1;
    const uint8_t *p = fmt;
    uint16_t wtag = *(const uint16_t *)(p + 0);
    uint16_t nch = *(const uint16_t *)(p + 2);
    uint32_t nsr = *(const uint32_t *)(p + 4);
    uint16_t align = *(const uint16_t *)(p + 12);
    uint16_t wbits = *(const uint16_t *)(p + 14);
    uint16_t cbsize = *(const uint16_t *)(p + 16);
    int is_float = wtag == 3, is_pcm = wtag == 1;
    if (wtag == 0xfffe && cbsize >= 22) {
        const uint8_t *sub = p + 24;
        is_float = !memcmp(sub, ksd_float, 16);
        is_pcm = !memcmp(sub, ksd_pcm, 16);
    }
    if (!nch || nch > 2 || !nsr || nsr < 8000 || nsr > 192000) return -1;
    uint32_t aa = 0;
    if (is_float && wbits == 32) aa = AAUDIO_FORMAT_PCM_FLOAT;
    else if (is_pcm && wbits == 16) aa = AAUDIO_FORMAT_PCM_I16;
    else if (is_pcm && wbits == 32) {
#ifdef AAUDIO_FORMAT_PCM_I32
        aa = AAUDIO_FORMAT_PCM_I32;
#else
        return -2;
#endif
    } else return -2;
    if (!align) align = (uint16_t)(nch * (wbits / 8));
    *tag = wtag; *channels = nch; *rate = nsr; *bits = wbits; *block = align; *aaformat = aa;
    return 0;
}

int kd_audio_init(const void *fmt, uint64_t hns_buffer_duration)
{
    uint32_t tag = 0, ch = 0, rate = 0, bits = 0, block = 0, aaformat = 0;
    int r = parse_format(fmt, &tag, &ch, &rate, &bits, &block, &aaformat);
    if (r) {
        fprintf(stderr, "[kd] audio: unsupported WASAPI format (r=%d tag=%u ch=%u rate=%u bits=%u)\n",
                r, tag, ch, rate, bits);
        return -1;
    }
    pthread_mutex_lock(&g_lock);
    if (g_stream) {
        pthread_mutex_unlock(&g_lock);
        fprintf(stderr, "[kd] audio: Initialize called again, keeping existing stream\n");
        return 0;
    }
    g_block = block;
    g_rate = rate;
    g_channels = ch;
    g_period_frames = rate / 100; // 10 ms
    if (!g_period_frames) g_period_frames = 256;
    g_chunk_frames = g_period_frames * 2;  // output/signal every 20 ms
    g_buffer_frames = g_period_frames * 8; // 80 ms shared-mode buffer (jitter margin)
    g_written = g_played = 0;
    g_event = 0;
    g_running = 0;
    g_thread_valid = 0;
    g_ring = calloc((size_t)KD_RING_FRAMES * block, 1);
    g_stage = calloc((size_t)g_buffer_frames * block, 1);
    g_outbuf = calloc((size_t)g_chunk_frames * block, 1);
    if (!g_ring || !g_stage || !g_outbuf) {
        pthread_mutex_unlock(&g_lock);
        fprintf(stderr, "[kd] audio: out of memory\n");
        return -1;
    }
    pthread_mutex_unlock(&g_lock);

    AAudioStreamBuilder *b = NULL;
    aaudio_result_t ar = AAudio_createStreamBuilder(&b);
    if (ar != AAUDIO_OK || !b) {
        fprintf(stderr, "[kd] audio: AAudio_createStreamBuilder failed: %s\n", AAudio_convertResultToText(ar));
        return -1;
    }
    AAudioStreamBuilder_setDirection(b, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setFormat(b, aaformat);
    AAudioStreamBuilder_setChannelCount(b, ch);
    AAudioStreamBuilder_setSampleRate(b, rate);
    AAudioStreamBuilder_setUsage(b, AAUDIO_USAGE_MEDIA);
    AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    ar = AAudioStreamBuilder_openStream(b, &g_stream);
    if (ar != AAUDIO_OK || !g_stream) {
        // Some devices can't do low-latency MMAP for this format/rate; retry normal mode.
        fprintf(stderr, "[kd] audio: low-latency open failed (%s), retrying normal mode\n",
                AAudio_convertResultToText(ar));
        AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_NONE);
        ar = AAudioStreamBuilder_openStream(b, &g_stream);
    }
    AAudioStreamBuilder_delete(b);
    if (ar != AAUDIO_OK || !g_stream) {
        fprintf(stderr, "[kd] audio: AAudio open failed: %s (rate=%u ch=%u fmt=%u)\n",
                AAudio_convertResultToText(ar), rate, ch, aaformat);
        g_stream = NULL;
        return -1;
    }
    fprintf(stderr, "[kd] audio: AAudio opened rate=%d ch=%d fmt=%d buffer=%d frames (game buffer %u frames, wasapi dur=%llu, tag=%u bits=%u)\n",
            AAudioStream_getSampleRate(g_stream), AAudioStream_getChannelCount(g_stream),
            (int)AAudioStream_getFormat(g_stream), AAudioStream_getBufferSizeInFrames(g_stream),
            g_buffer_frames, (unsigned long long)hns_buffer_duration, tag, bits);
    return 0;
}

uint32_t kd_audio_buffer_frames(void) { return g_buffer_frames ? g_buffer_frames : 960; }

uint32_t kd_audio_padding(void)
{
    pthread_mutex_lock(&g_lock);
    uint32_t p = g_written - g_played;
    pthread_mutex_unlock(&g_lock);
    return p;
}

uint8_t *kd_audio_get_buffer(uint32_t frames)
{
    if (!g_stage || frames > g_buffer_frames) return NULL;
    memset(g_stage, 0, (size_t)frames * g_block);
    return g_stage;
}

void kd_audio_release_buffer(uint32_t frames)
{
    if (!g_ring || frames > g_buffer_frames) return;
    pthread_mutex_lock(&g_lock);
    uint32_t freef = KD_RING_FRAMES - (g_written - g_played);
    if (frames > freef) frames = freef;
    uint32_t start = g_written % KD_RING_FRAMES;
    uint32_t first = KD_RING_FRAMES - start;
    if (first > frames) first = frames;
    memcpy(g_ring + (size_t)start * g_block, g_stage, (size_t)first * g_block);
    if (frames > first)
        memcpy(g_ring, g_stage + (size_t)first * g_block, (size_t)(frames - first) * g_block);
    g_written += frames;
    pthread_mutex_unlock(&g_lock);
}

void kd_audio_set_event(uint64_t event_handle)
{
    pthread_mutex_lock(&g_lock);
    g_event = event_handle;
    pthread_mutex_unlock(&g_lock);
    fprintf(stderr, "[kd] audio: SetEventHandle %llx\n", (unsigned long long)event_handle);
}

static void *out_thread(void *arg)
{
    (void)arg;
    const uint32_t chunk = g_chunk_frames, block = g_block;
    uint32_t chunks = 0, underruns = 0, last_chunk_have = 0;
    for (;;) {
        pthread_mutex_lock(&g_lock);
        int run = g_running;
        uint64_t ev = g_event;
        if (!run) { pthread_mutex_unlock(&g_lock); break; }
        uint32_t have = g_written - g_played;
        if (have > KD_RING_FRAMES) have = KD_RING_FRAMES;
        uint32_t take = have < chunk ? have : chunk;
        if (take < chunk) ++underruns;
        last_chunk_have = have;
        if (take) {
            uint32_t start = g_played % KD_RING_FRAMES;
            uint32_t first = KD_RING_FRAMES - start;
            if (first > take) first = take;
            memcpy(g_outbuf, g_ring + (size_t)start * block, (size_t)first * block);
            if (take > first)
                memcpy(g_outbuf + (size_t)first * block, g_ring, (size_t)(take - first) * block);
            g_played += take;
        }
        pthread_mutex_unlock(&g_lock);
        if (++chunks % 300 == 0) // ~6 s at 20 ms chunks
            fprintf(stderr, "[kd] audio: %u chunks, written=%u played=%u underruns=%u have=%u\n",
                    chunks, g_written, g_played, underruns, last_chunk_have);
        if (take < chunk) memset(g_outbuf + (size_t)take * block, 0, (size_t)(chunk - take) * block);
        // Blocking write paces us at the device rate.
        uint32_t done = 0;
        int errors = 0;
        while (done < chunk) {
            int32_t w = AAudioStream_write(g_stream, g_outbuf + (size_t)done * block,
                                           (int32_t)(chunk - done), 100000000ll /* 100 ms */);
            if (w > 0) { done += (uint32_t)w; errors = 0; continue; }
            if (w == AAUDIO_ERROR_TIMEOUT) continue;
            static int err_logs;
            if (err_logs < 5) {
                ++err_logs;
                fprintf(stderr, "[kd] audio: AAudioStream_write error %d (%s)\n",
                        w, AAudio_convertResultToText(w));
            }
            if (++errors > 50) break;
            struct timespec ts = {0, 2000000};
            nanosleep(&ts, NULL);
        }
        if (ev) kd_shim_set_event(ev);
    }
    return NULL;
}

void kd_audio_start(void)
{
    pthread_mutex_lock(&g_lock);
    int was_running = g_running;
    if (!g_stream) { pthread_mutex_unlock(&g_lock); return; }
    if (!was_running) {
        g_running = 1;
        aaudio_result_t ar = AAudioStream_requestStart(g_stream);
        if (ar != AAUDIO_OK)
            fprintf(stderr, "[kd] audio: requestStart failed: %s\n", AAudio_convertResultToText(ar));
        if (!g_thread_valid) {
            if (pthread_create(&g_thread, NULL, out_thread, NULL) == 0) g_thread_valid = 1;
            else fprintf(stderr, "[kd] audio: cannot create output thread\n");
        }
    }
    pthread_mutex_unlock(&g_lock);
    fprintf(stderr, "[kd] audio: Start\n");
}

void kd_audio_stop(void)
{
    pthread_mutex_lock(&g_lock);
    int was_running = g_running;
    g_running = 0;
    int join = g_thread_valid;
    pthread_t th = g_thread;
    g_thread_valid = 0;
    AAudioStream *st = g_stream;
    pthread_mutex_unlock(&g_lock);
    if (st && was_running) AAudioStream_requestStop(st);
    if (join) pthread_join(th, NULL);
    fprintf(stderr, "[kd] audio: Stop\n");
}

void kd_audio_reset(void)
{
    pthread_mutex_lock(&g_lock);
    g_played = g_written;
    pthread_mutex_unlock(&g_lock);
    fprintf(stderr, "[kd] audio: Reset\n");
}
