#include "shim.h"
#include "display.h"
#include "../macos-runner/src/m0.h"
#include <android/native_activity.h>
#include <android/keycodes.h>
#include <android/input.h>
#include <android/looper.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <time.h>

static u32 buttons, hat;
// The SDL event loop can drain both down and up before the game samples
// the controller. Cover two presentations for the fixed-rate update loop.
static u32 pending;
static u32 previous;
// Physical controller state, merged with PortHub's touch gamepad for the game.
static int16_t g_axis[6];
static int16_t g_touch_axis[6];
static u32 g_touch;
static int g_suspended;
static long long g_back_until;
static pthread_mutex_t g_in = PTHREAD_MUTEX_INITIALIZER;

static long long monotonic_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

static void publish_locked(u32 physical)
{
    u32 pulse = g_back_until && monotonic_ms() < g_back_until ? (1u << 1) : 0;
    if (g_back_until && !pulse) g_back_until = 0;
    u32 b = g_suspended ? 0 : (physical | g_touch | pulse);
    u32 was = __atomic_exchange_n(&m0_pad.buttons, b, __ATOMIC_RELAXED);
    if (b & ~was) __atomic_or_fetch(&m0_pad.latched, b & ~was, __ATOMIC_RELAXED);
    for (int i = 0; i < 6; i += 2) {
        int16_t t0 = g_suspended ? 0 : g_touch_axis[i], t1 = g_suspended ? 0 : g_touch_axis[i + 1];
        int16_t p0 = g_axis[i], p1 = g_axis[i + 1];
        int use = i < 4 && (int32_t)t0 * t0 + (int32_t)t1 * t1 > (int32_t)p0 * p0 + (int32_t)p1 * p1;
        int16_t v0 = i == 4 ? (t0 > p0 ? t0 : p0) : (use ? t0 : p0);
        int16_t v1 = i == 4 ? (t1 > p1 ? t1 : p1) : (use ? t1 : p1);
        __atomic_store_n(&m0_pad.axis[i], g_suspended ? 0 : v0, __ATOMIC_RELAXED);
        __atomic_store_n(&m0_pad.axis[i + 1], g_suspended ? 0 : v1, __ATOMIC_RELAXED);
    }
}

void input_frame(void)
{
    u32 state = __atomic_fetch_and(&pending, 0xffff, __ATOMIC_ACQ_REL);
    u32 extra = __atomic_exchange_n(&previous, state >> 16, __ATOMIC_ACQ_REL);
    pthread_mutex_lock(&g_in);
    publish_locked((state & 0xffff) | (state >> 16) | extra);
    pthread_mutex_unlock(&g_in);
}
static int16_t analog[2];
static unsigned digital[2];
static void trigger(int i)
{
    pthread_mutex_lock(&g_in);
    int16_t v = digital[i] ? 32767 : analog[i];
    __atomic_store_n(&g_axis[4 + i], v, __ATOMIC_RELAXED);
    pthread_mutex_unlock(&g_in);
}
void input_focus(ANativeActivity *app, int focused)
{
    (void)app;
    if (focused) return;
    buttons = hat = 0;
    __atomic_store_n(&pending, 0, __ATOMIC_RELEASE);
    __atomic_store_n(&previous, 0, __ATOMIC_RELEASE);
    memset(analog, 0, sizeof analog);
    memset(digital, 0, sizeof digital);
    pthread_mutex_lock(&g_in);
    memset(g_axis, 0, sizeof g_axis);
    memset(g_touch_axis, 0, sizeof g_touch_axis);
    g_touch = 0;
    g_back_until = 0;
    for (int i = 0; i < 6; ++i) __atomic_store_n(&m0_pad.axis[i], 0, __ATOMIC_RELAXED);
    __atomic_store_n(&m0_pad.buttons, 0, __ATOMIC_RELAXED);
    __atomic_store_n(&m0_pad.latched, 0, __ATOMIC_RELAXED);
    __atomic_store_n(&m0_pad.touch_down, 0, __ATOMIC_RELAXED);
    pthread_mutex_unlock(&g_in);
}
static int key(int k)
{
    switch (k) {
        case AKEYCODE_BUTTON_A: case AKEYCODE_ENTER: case AKEYCODE_DPAD_CENTER: return 0;
        case AKEYCODE_BUTTON_B: case AKEYCODE_ESCAPE: case AKEYCODE_BACK: return 1;
        case AKEYCODE_BUTTON_X: return 2;
        case AKEYCODE_BUTTON_Y: return 3;
        case AKEYCODE_BUTTON_SELECT: return 4;
        case AKEYCODE_BUTTON_START: return 6;
        case AKEYCODE_BUTTON_THUMBL: return 7;
        case AKEYCODE_BUTTON_THUMBR: return 8;
        case AKEYCODE_BUTTON_L1: return 9;
        case AKEYCODE_BUTTON_R1: return 10;
        case AKEYCODE_DPAD_UP: return 11;
        case AKEYCODE_DPAD_DOWN: return 12;
        case AKEYCODE_DPAD_LEFT: return 13;
        case AKEYCODE_DPAD_RIGHT: return 14;
        default: return -1;
    }
}
static int handle(AInputEvent *e)
{
    if (g_suspended) {
        if (AInputEvent_getType(e) == AINPUT_EVENT_TYPE_KEY) {
            int k = AKeyEvent_getKeyCode(e);
            if (k == AKEYCODE_VOLUME_UP || k == AKEYCODE_VOLUME_DOWN || k == AKEYCODE_VOLUME_MUTE) return 0;
        }
        return 1;
    }
    if (AInputEvent_getType(e) == AINPUT_EVENT_TYPE_KEY) {
        int code = AKeyEvent_getKeyCode(e);
        int down = AKeyEvent_getAction(e) == AKEY_EVENT_ACTION_DOWN;
        if (code == AKEYCODE_BUTTON_L2 || code == AKEYCODE_BUTTON_R2) {
            int i = code == AKEYCODE_BUTTON_R2;
            digital[i] = down;
            trigger(i);
            return 1;
        }
        int bit = key(code);
        if (bit < 0) return 0;
        if (down) buttons |= 1u << bit;
        else buttons &= ~(1u << bit);
    } else if (AInputEvent_getType(e) == AINPUT_EVENT_TYPE_MOTION &&
               (AInputEvent_getSource(e) & AINPUT_SOURCE_CLASS_JOYSTICK)) {
        static const int axes[] = {AMOTION_EVENT_AXIS_X, AMOTION_EVENT_AXIS_Y,
            AMOTION_EVENT_AXIS_Z, AMOTION_EVENT_AXIS_RZ, AMOTION_EVENT_AXIS_LTRIGGER,
            AMOTION_EVENT_AXIS_RTRIGGER};
        for (int i = 0; i < 6; ++i) {
            float v = AMotionEvent_getAxisValue(e, axes[i], 0);
            v = fmaxf(i < 4 ? -1.f : 0.f, fminf(1.f, v));
            if (i < 4) {
                __atomic_store_n(&g_axis[i], (int16_t)(v * 32767), __ATOMIC_RELAXED);
            } else {
                int fallback = i == 4 ? AMOTION_EVENT_AXIS_BRAKE : AMOTION_EVENT_AXIS_GAS;
                v = fmaxf(v, fminf(1.f, AMotionEvent_getAxisValue(e, fallback, 0)));
                analog[i - 4] = (int16_t)(v * 32767);
                trigger(i - 4);
            }
        }
        float x = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_HAT_X, 0);
        float y = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_HAT_Y, 0);
        hat = (x < -.5f) << 13 | (x > .5f) << 14 | (y < -.5f) << 11 | (y > .5f) << 12;
    } else return 0;
    u32 next = buttons | hat;
    u32 old = __atomic_load_n(&pending, __ATOMIC_RELAXED);
    u32 state;
    do {
        state = (old & 0xffff0000u) | ((next & ~old) << 16) | next;
    } while (!__atomic_compare_exchange_n(&pending, &old, state, 0, __ATOMIC_RELEASE, __ATOMIC_RELAXED));
    return 1;
}

static int drain(int fd, int events, void *data)
{
    (void)fd; (void)events;
    AInputQueue *queue = data;
    AInputEvent *event;
    while (AInputQueue_getEvent(queue, &event) >= 0) {
        if (AInputQueue_preDispatchEvent(queue, event)) continue;
        AInputQueue_finishEvent(queue, event, handle(event));
    }
    return 1;
}
void attach_input(ANativeActivity *app, AInputQueue *queue)
{
    (void)app;
    __atomic_store_n(&m0_pad.connected, 1, __ATOMIC_RELAXED);
    AInputQueue_attachLooper(queue, ALooper_forThread(), ALOOPER_POLL_CALLBACK, drain, queue);
}
void detach_input(ANativeActivity *app, AInputQueue *queue)
{
    (void)app;
    AInputQueue_detachLooper(queue);
    input_focus(app, 0);
    __atomic_store_n(&m0_pad.connected, 0, __ATOMIC_RELAXED);
}

static const unsigned char guid[16] = {3,0,0,0,0x5e,4,0,0,0x8e,2,0,0,0,0,0x72,0};
// Win64 returns a 16-byte SDL GUID through a hidden result pointer.
static void *get_guid(void *dest) { return memcpy(dest, guid, sizeof guid); }
static void guid_string(const unsigned char *src, char *dest, int length)
{
    for (int i = 0; i < 16 && length >= 3; ++i, dest += 2, length -= 2)
        snprintf(dest, 3, "%02x", src[i]);
}
static void sdl_set_window_size(void *window, int w, int h)
{
    (void)window;
    display_set_render_size(w, h);
}
static void sdl_set_window_position(void *window, int x, int y)
{
    (void)window; (void)x; (void)y;
}
static int sdl_set_window_fullscreen(void *window, u32 flags)
{
    (void)window; (void)flags;
    return 0;
}
static void sdl_set_window_bordered(void *window, int bordered)
{
    (void)window; (void)bordered;
}
void *sdl_impl(const char *name)
{
    if (!strcmp(name, "SDL_JoystickGetGUID")) return get_guid;
    if (!strcmp(name, "SDL_JoystickGetGUIDString")) return guid_string;
    if (!strcmp(name, "SDL_SetWindowSize")) return sdl_set_window_size;
    if (!strcmp(name, "SDL_SetWindowPosition")) return sdl_set_window_position;
    if (!strcmp(name, "SDL_SetWindowFullscreen")) return sdl_set_window_fullscreen;
    if (!strcmp(name, "SDL_SetWindowBordered")) return sdl_set_window_bordered;
    for (const struct m0_shim *s = m0_sdl_shims; s->name; ++s)
        if (!strcmp(name, s->name + 1)) return s->addr;
    return NULL;
}


// ---------------------------------------------------------------- PortHub's touch gamepad (JNI, UI thread)

static int16_t axis16(float v)
{
    if (!isfinite(v)) return 0;
    if (v < -1.f) v = -1.f;
    if (v > 1.f) v = 1.f;
    return (int16_t)(v * 32767.f);
}

static int16_t trigger16(float v)
{
    if (!isfinite(v)) return 0;
    if (v < 0.f) v = 0.f;
    if (v > 1.f) v = 1.f;
    return (int16_t)(v * 32767.f);
}

JNIEXPORT void JNICALL Java_dev_porthub_hadesprobe_GameActivity_nativePad(JNIEnv *e, jclass c,
        jint b, jfloat lx, jfloat ly, jfloat rx, jfloat ry, jfloat l2, jfloat r2)
{
    (void)e; (void)c;
    pthread_mutex_lock(&g_in);
    if (g_suspended) {
        g_touch = 0;
        memset(g_touch_axis, 0, sizeof g_touch_axis);
    } else {
        g_touch = (u32)b & 0x7fffu;
        g_touch_axis[0] = axis16(lx); g_touch_axis[1] = axis16(ly);
        g_touch_axis[2] = axis16(rx); g_touch_axis[3] = axis16(ry);
        g_touch_axis[4] = trigger16(l2); g_touch_axis[5] = trigger16(r2);
    }
    pthread_mutex_unlock(&g_in);
}

JNIEXPORT void JNICALL Java_dev_porthub_hadesprobe_GameActivity_nativeTouch(JNIEnv *e, jclass c, jfloat x, jfloat y, jboolean down)
{
    (void)e; (void)c;
    if (g_suspended && down) return;
    __atomic_store_n(&m0_pad.touch_x, (int)x, __ATOMIC_RELAXED);
    __atomic_store_n(&m0_pad.touch_y, (int)y, __ATOMIC_RELAXED);
    __atomic_store_n(&m0_pad.touch_down, down && !g_suspended ? 1 : 0, __ATOMIC_RELAXED);
}

JNIEXPORT void JNICALL Java_dev_porthub_hadesprobe_GameActivity_nativeSuspend(JNIEnv *e, jclass c, jboolean on)
{
    (void)e; (void)c;
    pthread_mutex_lock(&g_in);
    g_suspended = on ? 1 : 0;
    if (on) {
        g_back_until = 0;
        g_touch = 0;
        memset(g_touch_axis, 0, sizeof g_touch_axis);
        __atomic_store_n(&m0_pad.buttons, 0, __ATOMIC_RELAXED);
        __atomic_store_n(&m0_pad.latched, 0, __ATOMIC_RELAXED);
        __atomic_store_n(&m0_pad.touch_down, 0, __ATOMIC_RELAXED);
        for (int i = 0; i < 6; ++i) __atomic_store_n(&m0_pad.axis[i], 0, __ATOMIC_RELAXED);
    }
    pthread_mutex_unlock(&g_in);
}

// Android's Back/gesture is the gamepad B/cancel button instead of finishing the activity.
JNIEXPORT void JNICALL Java_dev_porthub_hadesprobe_GameActivity_nativeBack(JNIEnv *e, jclass c)
{
    (void)e; (void)c;
    pthread_mutex_lock(&g_in);
    if (!g_suspended) g_back_until = monotonic_ms() + 120;
    pthread_mutex_unlock(&g_in);
}
