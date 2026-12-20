// Minimal WASAPI shared-mode render backend for Keep Driving: an in-memory
// frame ring fed by the game's IAudioRenderClient calls and drained to AAudio.
#pragma once
#include <stdint.h>

// fmt points at a guest WAVEFORMATEX / WAVEFORMATEXTENSIBLE.
int kd_audio_init(const void *fmt, uint64_t hns_buffer_duration);
uint32_t kd_audio_buffer_frames(void);
uint32_t kd_audio_padding(void);
uint8_t *kd_audio_get_buffer(uint32_t frames);
void kd_audio_release_buffer(uint32_t frames);
void kd_audio_set_event(uint64_t event_handle);
void kd_audio_start(void);
void kd_audio_stop(void);
void kd_audio_reset(void);
