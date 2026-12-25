// Android input queue -> Win32 keyboard/mouse + XInput gamepad state for the
// Keep Driving runner. Keyboard maps to virtual-key codes; touch maps to the
// left mouse button; gamepad events feed the XInput shim (kd_shims.c) so
// GameMaker's own controller support works.
#include <android/native_activity.h>
#include <android/input.h>
#include <android/keycodes.h>
#include <android/looper.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

void kd_input_key(uint32_t vk, int down);
void kd_input_mouse_move(int x, int y);
void kd_input_mouse_button(int down, int x, int y);

typedef struct {
    uint16_t buttons;
    int16_t lx, ly, rx, ry;
    uint8_t lt, rt;
} kd_pad_state_t;
void kd_pad_publish(const kd_pad_state_t *s);

static const struct { int code; uint32_t vk; } keymap[] = {
    {AKEYCODE_SPACE, 0x20}, {AKEYCODE_ENTER, 0x0D}, {AKEYCODE_DPAD_CENTER, 0x0D},
    {AKEYCODE_NUMPAD_ENTER, 0x0D}, {AKEYCODE_DEL, 0x08}, {AKEYCODE_ESCAPE, 0x1B},
    {AKEYCODE_TAB, 0x09}, {AKEYCODE_BACK, 0x1B},
    {AKEYCODE_DPAD_UP, 0x26}, {AKEYCODE_DPAD_DOWN, 0x28},
    {AKEYCODE_DPAD_LEFT, 0x25}, {AKEYCODE_DPAD_RIGHT, 0x27},
    {AKEYCODE_MOVE_HOME, 0x24}, {AKEYCODE_PAGE_UP, 0x21}, {AKEYCODE_PAGE_DOWN, 0x22},
    {AKEYCODE_SHIFT_LEFT, 0x10}, {AKEYCODE_SHIFT_RIGHT, 0x10},
    {AKEYCODE_CTRL_LEFT, 0x11}, {AKEYCODE_CTRL_RIGHT, 0x11},
    {AKEYCODE_ALT_LEFT, 0x12}, {AKEYCODE_ALT_RIGHT, 0x12},
    {AKEYCODE_MINUS, 0xBD}, {AKEYCODE_EQUALS, 0xBB},
    {AKEYCODE_LEFT_BRACKET, 0xDB}, {AKEYCODE_RIGHT_BRACKET, 0xDD},
    {AKEYCODE_BACKSLASH, 0xDC}, {AKEYCODE_SEMICOLON, 0xBA},
    {AKEYCODE_APOSTROPHE, 0xDE}, {AKEYCODE_SLASH, 0xBF},
    {AKEYCODE_COMMA, 0xBC}, {AKEYCODE_PERIOD, 0xBE}, {AKEYCODE_GRAVE, 0xC0},
};

static uint32_t vk_for_key(int code)
{
    if (code >= AKEYCODE_A && code <= AKEYCODE_Z) return (uint32_t)('A' + code - AKEYCODE_A);
    if (code >= AKEYCODE_0 && code <= AKEYCODE_9) return (uint32_t)('0' + code - AKEYCODE_0);
    if (code >= AKEYCODE_F1 && code <= AKEYCODE_F12) return (uint32_t)(0x70 + code - AKEYCODE_F1);
    for (size_t i = 0; i < sizeof keymap / sizeof keymap[0]; ++i)
        if (keymap[i].code == code) return keymap[i].vk;
    return 0;
}

// ---------------- gamepad -> XInput state ----------------
static kd_pad_state_t pad, last_published;
static int have_published;
static uint16_t pad_keys, pad_hat;
static uint8_t pad_key_lt, pad_key_rt, pad_axis_lt, pad_axis_rt;
static int16_t pad_lx, pad_ly, pad_rx, pad_ry;
static int pad_connected;
static float pad_hat_x, pad_hat_y;
static pthread_mutex_t pad_lock = PTHREAD_MUTEX_INITIALIZER;
// PortHub's on-screen gamepad (TouchOverlay), feeding the same XInput state as a physical controller.
static uint16_t touch_buttons;
static int16_t touch_lx, touch_ly, touch_rx, touch_ry;
static uint8_t touch_lt, touch_rt;
static int touch_suspended;
// The overlay's free finger as a left mouse button (menus).
static int touch_mouse_down, touch_mouse_x, touch_mouse_y;

static int16_t axis16(float v)
{
    if (v < -1.f) v = -1.f;
    if (v > 1.f) v = 1.f;
    return (int16_t)lrintf(v * 32767.f);
}
static uint8_t trig8(float v)
{
    if (v < 0.f) v = 0.f;
    if (v > 1.f) v = 1.f;
    return (uint8_t)lrintf(v * 255.f);
}
static int16_t pick_axis(int16_t physical, int16_t touch)
{
    int a = physical < 0 ? -physical : physical, b = touch < 0 ? -touch : touch;
    return b >= a ? touch : physical;
}

static uint8_t max_trig(uint8_t a, uint8_t b, uint8_t c)
{
    uint8_t m = a > b ? a : b;
    return m > c ? m : c;
}

// Call with pad_lock held.
static void pad_publish(void)
{
    uint16_t hat = 0;
    if (pad_hat_x < -0.5f) hat |= 0x0004;
    if (pad_hat_x >  0.5f) hat |= 0x0008;
    if (pad_hat_y < -0.5f) hat |= 0x0001;
    if (pad_hat_y >  0.5f) hat |= 0x0002;
    pad_hat = hat;
    if (touch_suspended) {
        pad.buttons = 0;
        pad.lx = pad.ly = pad.rx = pad.ry = 0;
        pad.lt = pad.rt = 0;
    } else {
        pad.buttons = pad_keys | pad_hat | touch_buttons;
        pad.lx = pick_axis(pad_lx, touch_lx);
        pad.ly = pick_axis(pad_ly, touch_ly);
        pad.rx = pick_axis(pad_rx, touch_rx);
        pad.ry = pick_axis(pad_ry, touch_ry);
        pad.lt = max_trig(pad_key_lt, pad_axis_lt, touch_lt);
        pad.rt = max_trig(pad_key_rt, pad_axis_rt, touch_rt);
    }
    pad_connected = 1;
    if (have_published && !memcmp(&last_published, &pad, sizeof pad)) return;
    last_published = pad;
    have_published = 1;
    kd_pad_publish(&pad);
}

static uint16_t touch_to_xinput(uint32_t buttons)
{
    uint16_t b = 0;
    if (buttons & (1u << 0)) b |= 0x1000;  // A
    if (buttons & (1u << 1)) b |= 0x2000;  // B
    if (buttons & (1u << 2)) b |= 0x4000;  // X
    if (buttons & (1u << 3)) b |= 0x8000;  // Y
    if (buttons & (1u << 4)) b |= 0x0020;  // SELECT / Back
    if (buttons & (1u << 6)) b |= 0x0010;  // START
    if (buttons & (1u << 7)) b |= 0x0040;  // L3
    if (buttons & (1u << 8)) b |= 0x0080;  // R3
    if (buttons & (1u << 9)) b |= 0x0100;  // L1
    if (buttons & (1u << 10)) b |= 0x0200; // R1
    if (buttons & (1u << 11)) b |= 0x0001; // D-pad up
    if (buttons & (1u << 12)) b |= 0x0002; // D-pad down
    if (buttons & (1u << 13)) b |= 0x0004; // D-pad left
    if (buttons & (1u << 14)) b |= 0x0008; // D-pad right
    return b;
}

// Returns nonzero when the Android keycode is a gamepad control.
static int pad_button(int code, uint16_t *bit, int *trigger)
{
    *bit = 0; *trigger = 0;
    switch (code) {
        case AKEYCODE_BUTTON_A: *bit = 0x1000; return 1;
        case AKEYCODE_BUTTON_B: *bit = 0x2000; return 1;
        case AKEYCODE_BUTTON_X: *bit = 0x4000; return 1;
        case AKEYCODE_BUTTON_Y: *bit = 0x8000; return 1;
        case AKEYCODE_BUTTON_L1: *bit = 0x0100; return 1;
        case AKEYCODE_BUTTON_R1: *bit = 0x0200; return 1;
        case AKEYCODE_BUTTON_L2: *trigger = 1; return 1;
        case AKEYCODE_BUTTON_R2: *trigger = 2; return 1;
        case AKEYCODE_BUTTON_THUMBL: *bit = 0x0040; return 1;
        case AKEYCODE_BUTTON_THUMBR: *bit = 0x0080; return 1;
        case AKEYCODE_BUTTON_START: *bit = 0x0010; return 1;
        case AKEYCODE_BUTTON_SELECT: *bit = 0x0020; return 1;
        case AKEYCODE_DPAD_UP: *bit = 0x0001; return 1;
        case AKEYCODE_DPAD_DOWN: *bit = 0x0002; return 1;
        case AKEYCODE_DPAD_LEFT: *bit = 0x0004; return 1;
        case AKEYCODE_DPAD_RIGHT: *bit = 0x0008; return 1;
        case AKEYCODE_DPAD_CENTER: *bit = 0x1000; return 1;
        // Generic HID controllers that don't map to named gamepad buttons.
        case AKEYCODE_BUTTON_1: *bit = 0x1000; return 1;
        case AKEYCODE_BUTTON_2: *bit = 0x2000; return 1;
        case AKEYCODE_BUTTON_3: *bit = 0x4000; return 1;
        case AKEYCODE_BUTTON_4: *bit = 0x8000; return 1;
        case AKEYCODE_BUTTON_5: *bit = 0x0100; return 1;
        case AKEYCODE_BUTTON_6: *bit = 0x0200; return 1;
        case AKEYCODE_BUTTON_7: *trigger = 1; return 1;
        case AKEYCODE_BUTTON_8: *trigger = 2; return 1;
        case AKEYCODE_BUTTON_9: *bit = 0x0020; return 1;
        case AKEYCODE_BUTTON_10: *bit = 0x0010; return 1;
        case AKEYCODE_BUTTON_11: *bit = 0x0001; return 1;
        case AKEYCODE_BUTTON_12: *bit = 0x0002; return 1;
        case AKEYCODE_BUTTON_13: *bit = 0x0004; return 1;
        case AKEYCODE_BUTTON_14: *bit = 0x0008; return 1;
        case AKEYCODE_BUTTON_15: *bit = 0x0040; return 1;
        case AKEYCODE_BUTTON_16: *bit = 0x0080; return 1;
        default: return 0;
    }
}

static int key_log_count;
static int handle(AInputEvent *e)
{
    int type = AInputEvent_getType(e);
    int source = AInputEvent_getSource(e);
    if (type == AINPUT_EVENT_TYPE_KEY) {
        int code = AKeyEvent_getKeyCode(e);
        int action = AKeyEvent_getAction(e);
        int down = action == AKEY_EVENT_ACTION_DOWN;
        uint16_t bit = 0; int trig = 0;
        int is_pad = (source & 0x00000400) != 0 || (code >= AKEYCODE_BUTTON_A && code <= AKEYCODE_BUTTON_16);
        if (is_pad && pad_button(code, &bit, &trig)) {
            if (key_log_count < 120) {
                fprintf(stderr, "[kd] pad key code=%d action=%d source=0x%x bit=0x%x trig=%d\n",
                        code, action, source, bit, trig);
                ++key_log_count;
            }
            pthread_mutex_lock(&pad_lock);
            if (bit) { if (down) pad_keys |= bit; else pad_keys &= (uint16_t)~bit; }
            else if (trig == 1) pad_key_lt = down ? 255 : 0;
            else if (trig == 2) pad_key_rt = down ? 255 : 0;
            pad_publish();
            pthread_mutex_unlock(&pad_lock);
            return 1;
        }
        uint32_t vk = vk_for_key(code);
        if (!vk) {
            if (code == AKEYCODE_BACK) return 1;
            return 0;
        }
        if (down) kd_input_key(vk, 1);
        else if (action == AKEY_EVENT_ACTION_UP) kd_input_key(vk, 0);
        return 1;
    }
    if (type != AINPUT_EVENT_TYPE_MOTION) return 0;
    if ((source & AINPUT_SOURCE_CLASS_JOYSTICK) || (source & 0x01000000)) {
        float lx = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_X, 0);
        float ly = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_Y, 0);
        float z  = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_Z, 0);
        float rz = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_RZ, 0);
        float rx = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_RX, 0);
        float ry = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_RY, 0);
        float hx = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_HAT_X, 0);
        float hy = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_HAT_Y, 0);
        float lt = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_LTRIGGER, 0);
        float rt = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_RTRIGGER, 0);
        float gas = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_GAS, 0);
        float brk = AMotionEvent_getAxisValue(e, AMOTION_EVENT_AXIS_BRAKE, 0);
        if (key_log_count < 120) {
            fprintf(stderr, "[kd] pad axes lx=%.2f ly=%.2f z=%.2f rz=%.2f rx=%.2f ry=%.2f hx=%.2f hy=%.2f lt=%.2f rt=%.2f gas=%.2f brk=%.2f\n",
                    lx, ly, z, rz, rx, ry, hx, hy, lt, rt, gas, brk);
            ++key_log_count;
        }
        pthread_mutex_lock(&pad_lock);
        pad_lx = axis16(lx);
        pad_ly = axis16(-ly);
        pad_rx = axis16(z);
        pad_ry = axis16(-rz);
        pad_hat_x = hx; pad_hat_y = hy;
        // Prefer dedicated trigger axes; fall back to gas/brake.
        float t_r = rt > gas ? rt : gas;
        float t_l = lt > brk ? lt : brk;
        pad_axis_lt = trig8(t_l);
        pad_axis_rt = trig8(t_r);
        pad_publish();
        pthread_mutex_unlock(&pad_lock);
        return 1;
    }
    int action = AMotionEvent_getAction(e) & AMOTION_EVENT_ACTION_MASK;
    int x = (int)AMotionEvent_getX(e, 0), y = (int)AMotionEvent_getY(e, 0);
    switch (action) {
        case AMOTION_EVENT_ACTION_DOWN:
            kd_input_mouse_move(x, y);
            kd_input_mouse_button(1, x, y);
            return 1;
        case AMOTION_EVENT_ACTION_MOVE:
            kd_input_mouse_move(x, y);
            return 1;
        case AMOTION_EVENT_ACTION_UP:
            kd_input_mouse_button(0, x, y);
            return 1;
        case AMOTION_EVENT_ACTION_CANCEL:
            kd_input_mouse_button(0, x, y);
            return 1;
    }
    return 0;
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

void kd_attach_input(ANativeActivity *app, AInputQueue *queue)
{
    (void)app;
    fprintf(stderr, "[kd] input queue attached\n");
    AInputQueue_attachLooper(queue, ALooper_forThread(), ALOOPER_POLL_CALLBACK, drain, queue);
}

void kd_detach_input(ANativeActivity *app, AInputQueue *queue)
{
    (void)app;
    AInputQueue_detachLooper(queue);
    pad_connected = 0;
}

void kd_input_focus(ANativeActivity *app, int focused)
{
    (void)app;
    fprintf(stderr, "[kd] window focus %d\n", focused);
    if (!focused && pad_connected) {
        pthread_mutex_lock(&pad_lock);
        pad_keys = pad_hat = 0;
        pad_key_lt = pad_key_rt = pad_axis_lt = pad_axis_rt = 0;
        pad_lx = pad_ly = pad_rx = pad_ry = 0;
        pad_hat_x = pad_hat_y = 0;
        touch_buttons = 0;
        touch_lx = touch_ly = touch_rx = touch_ry = 0;
        touch_lt = touch_rt = 0;
        pad_publish();
        pthread_mutex_unlock(&pad_lock);
    }
}

// ---------------------------------------------------------------- PortHub's touch gamepad (JNI, UI thread)

JNIEXPORT void JNICALL Java_dev_porthub_kdprobe_GameActivity_nativePad(JNIEnv *e, jclass c,
        jint buttons, jfloat lx, jfloat ly, jfloat rx, jfloat ry, jfloat l2, jfloat r2)
{
    (void)e; (void)c;
    pthread_mutex_lock(&pad_lock);
    touch_buttons = touch_suspended ? 0 : touch_to_xinput((uint32_t)buttons & 0x7fffu);
    // Physical Android pad axes have Y down; XInput has Y up.
    touch_lx = axis16(lx); touch_ly = axis16(-ly);
    touch_rx = axis16(rx); touch_ry = axis16(-ry);
    touch_lt = trig8(l2); touch_rt = trig8(r2);
    pad_publish();
    pthread_mutex_unlock(&pad_lock);
}

JNIEXPORT void JNICALL Java_dev_porthub_kdprobe_GameActivity_nativeTouch(JNIEnv *e, jclass c, jfloat x, jfloat y, jboolean down)
{
    (void)e; (void)c;
    int was;
    pthread_mutex_lock(&pad_lock);
    if (touch_suspended) {
        pthread_mutex_unlock(&pad_lock);
        return;
    }
    touch_mouse_x = (int)x; touch_mouse_y = (int)y;
    was = touch_mouse_down;
    if (down) touch_mouse_down = 1; else touch_mouse_down = 0;
    pthread_mutex_unlock(&pad_lock);
    if (down) {
        if (!was) kd_input_mouse_move(touch_mouse_x, touch_mouse_y);
        kd_input_mouse_button(1, touch_mouse_x, touch_mouse_y);
    } else if (was) {
        kd_input_mouse_button(0, touch_mouse_x, touch_mouse_y);
    }
}

JNIEXPORT void JNICALL Java_dev_porthub_kdprobe_GameActivity_nativeSuspend(JNIEnv *e, jclass c, jboolean on)
{
    (void)e; (void)c;
    int release_mouse;
    pthread_mutex_lock(&pad_lock);
    touch_suspended = on ? 1 : 0;
    if (on) {
        touch_buttons = 0;
        touch_lx = touch_ly = touch_rx = touch_ry = 0;
        touch_lt = touch_rt = 0;
    }
    release_mouse = on && touch_mouse_down;
    touch_mouse_down = 0;
    pad_publish();
    pthread_mutex_unlock(&pad_lock);
    if (release_mouse) kd_input_mouse_button(0, touch_mouse_x, touch_mouse_y);
}
