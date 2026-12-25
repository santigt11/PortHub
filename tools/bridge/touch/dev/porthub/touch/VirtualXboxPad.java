package dev.porthub.touch;

/**
 * PortHub's virtual Xbox pad: the one canonical controller state every runner reads.
 *
 * <p>{@code TouchOverlay} is the only writer. Runners (native SDL/XInput stand-ins today, the Unity
 * legacy/Input System bridges next) consume snapshots of this state instead of inventing their own
 * event shapes per game, so the touch pad is always presented as the same Xbox controller:
 * bits A/B/X/Y (0-3), SELECT (4), GUIDE (5), START (6), L3/R3 (7/8), LB/RB (9/10),
 * D-pad (11-14), and axes [LX, LY, RX, RY, LT, RT] with sticks in [-1, 1] (down positive)
 * and triggers in [0, 1]. Native code can read the same state through the static getters
 * ({@link #buttons()}, {@link #axis(int)}, {@link #connected()}, {@link #sequence()}).
 */
public final class VirtualXboxPad {
    private VirtualXboxPad() { }

    /** One published state. [axes] is a copy; mutating it does not change the pad. */
    public static final class Snapshot {
        public final int buttons;
        public final float[] axes;
        public final boolean connected;
        /** Bumped on every publication, so pollers can tell fresh state from stale. */
        public final long sequence;

        Snapshot(int buttons, float[] axes, boolean connected, long sequence) {
            this.buttons = buttons; this.axes = axes; this.connected = connected; this.sequence = sequence;
        }
    }

    private static final Object LOCK = new Object();
    private static int buttons;
    private static final float[] axes = new float[6];
    private static boolean connected;
    private static long sequence;

    /** Publishes a new state (TouchOverlay listener output). Marks the pad connected, even at rest. */
    public static void publish(int newButtons, float[] newAxes) {
        synchronized (LOCK) {
            buttons = newButtons & 0x7fff;
            for (int i = 0; i < axes.length; i++) {
                float v = newAxes != null && i < newAxes.length ? newAxes[i] : 0f;
                if (!Float.isFinite(v)) v = 0f;
                axes[i] = i < 4 ? Math.max(-1f, Math.min(1f, v)) : Math.max(0f, Math.min(1f, v));
            }
            connected = true;
            sequence++;
        }
    }

    /** Lets go of everything but keeps presenting the pad (its resting state). */
    public static void publishZero() { publish(0, null); }

    /** The pad goes away (overlay destroyed): disconnected and at rest. */
    public static void clear() {
        synchronized (LOCK) {
            buttons = 0;
            java.util.Arrays.fill(axes, 0f);
            connected = false;
            sequence++;
        }
    }

    public static Snapshot snapshot() {
        synchronized (LOCK) {
            return new Snapshot(buttons, axes.clone(), connected, sequence);
        }
    }

    public static int buttons() { synchronized (LOCK) { return buttons; } }

    public static float axis(int i) {
        synchronized (LOCK) { return i >= 0 && i < axes.length ? axes[i] : 0f; }
    }

    public static boolean connected() { synchronized (LOCK) { return connected; } }

    public static long sequence() { synchronized (LOCK) { return sequence; } }
}
