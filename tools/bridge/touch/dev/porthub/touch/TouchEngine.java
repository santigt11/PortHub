package dev.porthub.touch;

import java.util.HashMap;
import java.util.Map;

/**
 * Turns fingers into a controller's state. Each finger keeps the control it landed on until it's lifted, so a stick can be
 * pushed past its edge and several buttons held at once. Nothing here knows about Android.
 */
public final class TouchEngine {
    /** A finger may land a little outside a control. */
    private static final float REACH = 1.2f;
    private TouchProfile profile;
    private float left, top, width = 1, height = 1;
    private final Map<Integer, Held> held = new HashMap<>();

    private static final class Held {
        final TouchControl control; float dx, dy;
        Held(TouchControl c) { control = c; }
    }

    public TouchEngine(TouchProfile p) { profile = p; }

    /** Another layout. Whatever was held is let go. */
    public void use(TouchProfile p) { profile = p; releaseAll(); }
    public TouchProfile profile() { return profile; }

    /** The part of the screen without cutouts. */
    public void area(float l, float t, float w, float h) { left = l; top = t; width = Math.max(1, w); height = Math.max(1, h); releaseAll(); }

    /** The middle of a control, kept far enough from the edges that all of it shows. */
    public float x(TouchControl c) { return left + inside(c.x * width, halfWidth(c), width); }
    public float y(TouchControl c) { return top + inside(c.y * height, halfHeight(c), height); }
    private static float inside(float v, float half, float all) { return 2 * half >= all ? all / 2 : Math.max(half, Math.min(all - half, v)); }
    public float halfWidth(TouchControl c) { return c.halfWidth(unit()); }
    public float halfHeight(TouchControl c) { return c.halfHeight(unit()); }
    /** What sizes go by: the height, or less on a squarer screen, where controls next to each other would touch. */
    private float unit() { return Math.min(height, width * 9 / 16); }
    /** A point on the screen as a part of the area. */
    public float partX(float px) { return (px - left) / width; }
    public float partY(float py) { return (py - top) / height; }

    /** The control at a point: of those in reach, the one whose middle is closest for its size. */
    public TouchControl at(float px, float py) {
        TouchControl best = null;
        float least = REACH;
        for (TouchControl c : profile.controls) {
            float dx = Math.abs(px - x(c)) / halfWidth(c), dy = Math.abs(py - y(c)) / halfHeight(c);
            float d = c.wide() ? Math.max(dx, dy) : (float) Math.hypot(dx, dy);
            if (d <= least) { least = d; best = c; }
        }
        return best;
    }

    /** Gives a new finger the control under it. Returns null when there's none: the finger belongs to the game. */
    public TouchControl down(int finger, float px, float py) {
        TouchControl c = at(px, py);
        if (c == null) return null;
        held.put(finger, new Held(c));
        move(finger, px, py);
        return c;
    }

    public void move(int finger, float px, float py) {
        Held h = held.get(finger);
        if (h == null) return;
        h.dx = (px - x(h.control)) / halfWidth(h.control);
        h.dy = (py - y(h.control)) / halfHeight(h.control);
    }

    /** Returns the control that was let go, or null if the finger had none. */
    public TouchControl up(int finger) { Held h = held.remove(finger); return h == null ? null : h.control; }
    public void releaseAll() { held.clear(); }

    public boolean pressed(TouchControl c) {
        for (Held h : held.values()) if (h.control == c) return true;
        return false;
    }

    /** SDL's button bits. */
    public int buttons() {
        int bits = 0;
        for (Held h : held.values()) bits |= TouchControl.DPAD.equals(h.control.kind) ? directions(h.dx, h.dy) : h.control.bit();
        return bits;
    }

    /** Eight ways: a diagonal counts as both. */
    private static int directions(float dx, float dy) {
        float ax = Math.abs(dx), ay = Math.abs(dy);
        if (Math.hypot(dx, dy) < 0.25) return 0;
        int bits = 0;
        if (ax > ay * 0.414f) bits |= dx < 0 ? TouchControl.LEFT : TouchControl.RIGHT;   // tan 22.5
        if (ay > ax * 0.414f) bits |= dy < 0 ? TouchControl.UP : TouchControl.DOWN;
        return bits;
    }

    /** Left x and y, right x and y from -1 to 1 (down is positive), then LT and RT from 0 to 1. */
    public float[] axes() {
        float[] a = new float[6];
        for (Held h : held.values()) {
            if (h.control.trigger() >= 0) a[h.control.trigger()] = 1;
            if (!TouchControl.STICK.equals(h.control.kind)) continue;
            float m = (float) Math.hypot(h.dx, h.dy);
            if (m <= profile.deadzone || m == 0) continue;
            float v = Math.min(1, (m - profile.deadzone) / (1 - profile.deadzone) * profile.sensitivity);
            int at = "RIGHT".equals(h.control.bind) ? 2 : 0;
            a[at] = h.dx / m * v;
            a[at + 1] = h.dy / m * v;
        }
        return a;
    }

    /** Where a held stick's knob is, from -1 to 1 of its radius. Null: at rest. */
    public float[] knob(TouchControl c) {
        for (Held h : held.values()) if (h.control == c) {
            float m = Math.max(1, (float) Math.hypot(h.dx, h.dy));
            return new float[] { h.dx / m, h.dy / m };
        }
        return null;
    }
}
