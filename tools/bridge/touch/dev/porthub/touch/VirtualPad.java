package dev.porthub.touch;

import android.app.Activity;
import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;

/**
 * Gives the touch controls to a game engine that only reads Android's own controllers. The game gets the events an Xbox
 * controller sends. While a real controller is connected they come from that one; otherwise from one this adds to Android's
 * list of input devices, which engines look controllers up in. Only this process's copy of the list changes: other apps and
 * the system never see it. All calls on the main thread.
 */
public final class VirtualPad {
    private static final String TAG = "PortHub";
    /** Far above the numbers Android gives out, which count up from 1. */
    private static final int ID = 0x5048;
    private static final int SOURCES = InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK | InputDevice.SOURCE_KEYBOARD;
    /** Android's keys for the bits of [TouchControl], and its axes for the overlay's. */
    private static final int[] KEYS = { KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_THUMBL,
        KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 };
    private static final int[] AXES = { MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER };

    private final Activity activity;
    private final InputManager inputs;
    private final InputManager.InputDeviceListener watch = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) { if (id != ID) update(); }
        @Override public void onInputDeviceRemoved(int id) { update(); }
        @Override public void onInputDeviceChanged(int id) { if (id != ID) update(); }
    };
    /** What Android keeps its devices in, or null if it can't be reached: then only a real controller's events work. */
    private Object manager;
    private SparseArray<InputDevice> devices;
    private Field lock;
    private boolean on;
    private int device = ID;

    private int buttons;
    private float[] axes = new float[6];
    private long pressedAt, touchedAt;
    private boolean touching;

    /** [on]: the player uses the touch controls. Call before the engine starts, so it finds the controller right away. */
    public VirtualPad(Activity a, boolean on) {
        activity = a; this.on = on;
        inputs = (InputManager) a.getSystemService(Context.INPUT_SERVICE);
        inputs.getInputDeviceIds();   // fills the list
        try { reach(); } catch (Throwable t) { Log.w(TAG, "Touch controls: Android's device list can't be reached", t); }
        inputs.registerInputDeviceListener(watch, null);
        update();
    }

    public void destroy() { inputs.unregisterInputDeviceListener(watch); }

    /** The player turned the touch controls on or off. */
    public void use(boolean now) { if (on != now) { on = now; update(); } }

    @SuppressWarnings("unchecked")
    private void reach() throws ReflectiveOperationException {
        // Apps may not look into these classes from Android 9 on; the library lifts that for the two used here.
        if (Build.VERSION.SDK_INT >= 28) System.loadLibrary("porthub_pad");
        Object m = inputs;
        if (Build.VERSION.SDK_INT >= 34) m = Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null);
        Field f = m.getClass().getDeclaredField("mInputDevices");
        f.setAccessible(true);
        devices = (SparseArray<InputDevice>) f.get(m);
        manager = m;
    }

    /** Adds or takes away the made-up controller, and picks the one events come from. */
    private void update() {
        int real = realPad();
        device = real >= 0 ? real : ID;
        if (devices == null) return;
        boolean want = on && real < 0;
        try {
            synchronized (lock().get(manager)) {
                boolean have = devices.get(ID) != null;
                if (want == have) return;
                if (want) devices.put(ID, make()); else devices.remove(ID);
                // What the list does itself when a device comes or goes: 1 is added, 2 removed.
                java.lang.reflect.Method tell = manager.getClass().getDeclaredMethod("sendMessageToInputDeviceListenersLocked", int.class, int.class);
                tell.setAccessible(true);
                tell.invoke(manager, want ? 1 : 2, ID);
            }
            Log.i(TAG, "Touch controls: controller " + (want ? "added" : "removed"));
        } catch (Throwable t) { Log.w(TAG, "Touch controls: no controller for the game", t); devices = null; lock = null; }
    }

    /** Android 13 and earlier lock InputManager's list with mInputDevicesLock; 14 and later use InputManagerGlobal's listener list. */
    private Field lock() throws NoSuchFieldException {
        if (lock != null) return lock;
        NoSuchFieldException missing = null;
        for (String name : new String[] { "mInputDevicesLock", "mInputDeviceListeners" }) {
            try {
                Field f = manager.getClass().getDeclaredField(name);
                f.setAccessible(true);
                return lock = f;
            } catch (NoSuchFieldException e) { if (missing == null) missing = e; }
        }
        throw missing;
    }

    private int realPad() {
        for (int id : inputs.getInputDeviceIds()) if (id != ID && TouchOverlay.isPad(inputs.getInputDevice(id))) return id;
        return -1;
    }

    /** A copy of Android's built-in virtual keyboard, changed into an Xbox 360 controller, which every engine has a layout for. */
    @SuppressWarnings("unchecked")
    @android.annotation.SuppressLint("SoonBlockedPrivateApi") // where Android refuses it, the caller goes on without
    private InputDevice make() throws ReflectiveOperationException {
        Parcel p = Parcel.obtain();
        InputDevice d;
        try {
            InputDevice from = inputs.getInputDevice(-1);
            if (from == null) for (int id : inputs.getInputDeviceIds()) {
                from = inputs.getInputDevice(id);
                if (from != null) break;
            }
            if (from == null) throw new ReflectiveOperationException("No input device to copy");
            from.writeToParcel(p, 0);
            p.setDataPosition(0);
            d = InputDevice.CREATOR.createFromParcel(p);
        } finally { p.recycle(); }
        String name = "Microsoft X-Box 360 pad", descriptor = "porthub-touch-controls";
        set(d, "mId", ID); set(d, "mControllerNumber", 1); set(d, "mSources", SOURCES);
        set(d, "mName", name); set(d, "mVendorId", 0x045e); set(d, "mProductId", 0x028e); set(d, "mDescriptor", descriptor);
        try { set(d, "mIsExternal", true); } catch (NoSuchFieldException ignored) { }
        try {
            set(d, "mIdentifier", Class.forName("android.hardware.input.InputDeviceIdentifier").getConstructor(String.class, int.class, int.class).newInstance(descriptor, 0x045e, 0x028e));
        } catch (ReflectiveOperationException ignored) { }   // only for keyboard layouts
        Field f = InputDevice.class.getDeclaredField("mMotionRanges");
        f.setAccessible(true);
        ArrayList<InputDevice.MotionRange> ranges = (ArrayList<InputDevice.MotionRange>) f.get(d);
        ranges.clear();
        Constructor<InputDevice.MotionRange> range = InputDevice.MotionRange.class.getDeclaredConstructor(int.class, int.class, float.class, float.class, float.class, float.class, float.class);
        range.setAccessible(true);
        for (int i = 0; i < AXES.length; i++) ranges.add(range.newInstance(AXES[i], InputDevice.SOURCE_JOYSTICK, i < 4 ? -1f : 0f, 1f, 0f, 0f, 0f));
        for (int hat : new int[] { MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y }) ranges.add(range.newInstance(hat, InputDevice.SOURCE_JOYSTICK, -1f, 1f, 0f, 0f, 0f));
        return d;
    }

    private static void set(Object o, String field, Object value) throws ReflectiveOperationException {
        Field f = o.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(o, value);
    }

    /** The controls' state, as [TouchOverlay.Backend] gets it. */
    public void pad(int now, float[] a) {
        int before = buttons;
        long t = SystemClock.uptimeMillis();
        boolean moved = (now ^ before) >> KEYS.length != 0;
        for (int i = 0; i < a.length; i++) moved |= a[i] != axes[i];
        buttons = now;
        axes = a.clone();
        if (moved) {
            MotionEvent.PointerProperties[] who = { new MotionEvent.PointerProperties() };
            MotionEvent.PointerCoords[] at = { new MotionEvent.PointerCoords() };
            for (int i = 0; i < AXES.length; i++) at[0].setAxisValue(AXES[i], a[i]);
            at[0].setAxisValue(MotionEvent.AXIS_HAT_X, side(now, TouchControl.LEFT, TouchControl.RIGHT));
            at[0].setAxisValue(MotionEvent.AXIS_HAT_Y, side(now, TouchControl.UP, TouchControl.DOWN));
            MotionEvent e = MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, 1, who, at, 0, 0, 1, 1, device, 0, InputDevice.SOURCE_JOYSTICK, 0);
            activity.dispatchGenericMotionEvent(e);
            e.recycle();
        }
        for (int i = 0; i < KEYS.length; i++) {
            if (((now ^ before) >> i & 1) == 0) continue;
            boolean down = (now >> i & 1) != 0;
            if (down) pressedAt = t;
            activity.dispatchKeyEvent(new KeyEvent(pressedAt, t, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, KEYS[i], 0, 0, device, 0, 0, InputDevice.SOURCE_GAMEPAD));
        }
    }
    private static float side(int bits, int less, int more) { return ((bits & more) != 0 ? 1 : 0) - ((bits & less) != 0 ? 1 : 0); }

    /** A finger beside the controls, in the window's pixels. */
    public void touch(float x, float y, boolean down) {
        if (!down && !touching) return;
        long t = SystemClock.uptimeMillis();
        int action = !down ? MotionEvent.ACTION_UP : touching ? MotionEvent.ACTION_MOVE : MotionEvent.ACTION_DOWN;
        if (action == MotionEvent.ACTION_DOWN) touchedAt = t;
        touching = down;
        MotionEvent e = MotionEvent.obtain(touchedAt, t, action, x, y, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        activity.dispatchTouchEvent(e);
        e.recycle();
    }
}
