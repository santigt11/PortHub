package dev.porthub.touch;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** One control on the screen. x and y are its middle, from 0 to 1 across the screen's safe area, so a layout fits any screen. */
public final class TouchControl {
    public static final String BUTTON = "button", STICK = "stick", DPAD = "dpad", MENU = "menu";
    public static final float SMALLEST = 0.5f, BIGGEST = 2.5f;
    /** The place in the list is the button's bit, as SDL numbers them. LT and RT are axes. */
    private static final List<String> BITS = Arrays.asList("A", "B", "X", "Y", "SELECT", "GUIDE", "START", "L3", "R3", "LB", "RB");
    public static final List<String> BUTTONS = Collections.unmodifiableList(Arrays.asList("A", "B", "X", "Y", "LB", "RB", "LT", "RT", "L3", "R3", "START", "SELECT"));
    public static final List<String> STICKS = Collections.unmodifiableList(Arrays.asList("LEFT", "RIGHT"));
    public static final int UP = 1 << 11, DOWN = 1 << 12, LEFT = 1 << 13, RIGHT = 1 << 14;

    public final String kind;
    public String bind;
    /** Null: named after what it does. */
    public String label;
    public float x, y, size;
    /** 0xRRGGBB, or -1 for the usual one. */
    public int color = -1;

    public TouchControl(String kind, String bind, float x, float y, float size) {
        this.kind = kind; this.bind = modern(bind); this.x = x; this.y = y; this.size = size;
    }

    /**
     * Layouts saved before the Xbox names were the binds forever ("L1"/"R1"/"L2"/"R2") migrate on load:
     * the same control, bit and axis, under its Xbox name. Anything else is kept as it is.
     */
    static String modern(String bind) {
        switch (bind) {
            case "L1": return "LB";
            case "R1": return "RB";
            case "L2": return "LT";
            case "R2": return "RT";
            default: return bind;
        }
    }

    public TouchControl copy() {
        TouchControl c = new TouchControl(kind, bind, x, y, size);
        c.label = label; c.color = color;
        return c;
    }

    /** What a control of this kind can do. */
    public static List<String> binds(String kind) {
        switch (kind) {
            case BUTTON: return BUTTONS;
            case STICK: return STICKS;
            case DPAD: return Collections.singletonList("DPAD");
            case MENU: return Collections.singletonList("MENU");
            default: return Collections.emptyList();
        }
    }

    public boolean valid() {
        return binds(kind).contains(bind) && x >= 0 && x <= 1 && y >= 0 && y <= 1 && size >= SMALLEST && size <= BIGGEST && color >= -1 && color <= 0xFFFFFF;
    }

    int bit() { int i = BITS.indexOf(bind); return BUTTON.equals(kind) && i >= 0 ? 1 << i : 0; }
    /** LT is axis 4 and RT axis 5; otherwise -1. */
    int trigger() { return !BUTTON.equals(kind) ? -1 : "LT".equals(bind) ? 4 : "RT".equals(bind) ? 5 : -1; }

    /** Shoulders, Start, Select and the PortHub button are wide; the rest are round. */
    boolean wide() { return MENU.equals(kind) || BUTTON.equals(kind) && !Arrays.asList("A", "B", "X", "Y", "L3", "R3").contains(bind); }
    /** Half its width and height, on a screen h high. */
    float halfWidth(float h) { return size * h * (MENU.equals(kind) ? 0.1f : wide() ? 0.085f : BUTTON.equals(kind) ? 0.07f : 0.15f); }
    float halfHeight(float h) { return wide() ? size * h * 0.045f : halfWidth(h); }

    /** The name a player sees for a bind. Binds are the Xbox names (LB/RB/LT/RT); only START reads as MENU. */
    public static String display(String bind) {
        return "START".equals(bind) ? "MENU" : modern(bind);
    }

    public String text() {
        if (label != null && !label.isEmpty()) return label;
        switch (kind) {
            case MENU: return "PortHub";
            case DPAD: return "+";
            case STICK: return bind.substring(0, 1);
            default: return display(bind);
        }
    }
}
