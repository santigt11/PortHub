package dev.porthub.touch;

import java.util.ArrayList;
import java.util.List;

/** A named layout and how its controls feel. */
public final class TouchProfile {
    public static final int MOST_CONTROLS = 32;
    public String name;
    public float opacity = 0.65f;
    /** How far a stick has to leave the middle before it counts, as a part of its radius. */
    public float deadzone = 0.12f;
    /** Above 1, a stick reaches full tilt before its edge. */
    public float sensitivity = 1;
    public boolean haptics = true;
    public final List<TouchControl> controls = new ArrayList<>();

    public TouchProfile(String name) { this.name = name; }

    public TouchProfile copy() {
        TouchProfile p = new TouchProfile(name);
        p.opacity = opacity; p.deadzone = deadzone; p.sensitivity = sensitivity; p.haptics = haptics;
        for (TouchControl c : controls) p.controls.add(c.copy());
        return p;
    }

    private TouchProfile add(String kind, String bind, double x, double y, double size) {
        controls.add(new TouchControl(kind, bind, (float) x, (float) y, (float) size));
        return this;
    }
    private TouchProfile stick(String bind, double x, double y, double size) { return add(TouchControl.STICK, bind, x, y, size); }
    private TouchProfile dpad(double x, double y, double size) { return add(TouchControl.DPAD, "DPAD", x, y, size); }
    private TouchProfile button(String bind, double x, double y) { return add(TouchControl.BUTTON, bind, x, y, 1); }
    private TouchProfile face(double x, double y) {
        return button("Y", x, y - 0.14).button("X", x - 0.065, y).button("B", x + 0.065, y).button("A", x, y + 0.14);
    }
    // Xbox order: the triggers (LT/RT) sit above the bumpers (LB/RB), like on the physical pad.
    private TouchProfile shoulders() { return button("LB", 0.07, 0.2).button("RB", 0.93, 0.2); }
    private TouchProfile triggers() { return button("LT", 0.07, 0.07).button("RT", 0.93, 0.07); }
    private TouchProfile menu() { return button("START", 0.58, 0.93).add(TouchControl.MENU, "MENU", 0.5, 0.07, 1); }

    /** The layouts PortHub comes with (V7 pages 35 and 36). The first is the recommended one. */
    public static List<TouchProfile> presets() {
        List<TouchProfile> all = new ArrayList<>();
        all.add(new TouchProfile("Action").stick("LEFT", 0.13, 0.7, 1.15).face(0.87, 0.68).shoulders().triggers()
            .dpad(0.31, 0.85, 0.7).stick("RIGHT", 0.7, 0.85, 0.7).button("SELECT", 0.42, 0.93).menu());
        all.add(new TouchProfile("Standard gamepad").dpad(0.1, 0.65, 1).stick("LEFT", 0.27, 0.83, 0.8)
            .stick("RIGHT", 0.72, 0.83, 0.8).face(0.89, 0.6).shoulders().triggers().button("SELECT", 0.42, 0.93).menu());
        all.add(new TouchProfile("2D platformer").dpad(0.12, 0.72, 1.2).face(0.87, 0.68).shoulders().menu());
        all.add(new TouchProfile("Twin-stick").stick("LEFT", 0.13, 0.7, 1.25).stick("RIGHT", 0.87, 0.7, 1.25).shoulders().triggers()
            .button("A", 0.71, 0.88).button("B", 0.71, 0.68).menu());
        TouchProfile racing = new TouchProfile("Racing").stick("LEFT", 0.13, 0.7, 1.15).button("LT", 0.72, 0.82).button("RT", 0.9, 0.82)
            .button("A", 0.81, 0.55).button("B", 0.92, 0.55).shoulders().menu();
        for (TouchControl c : racing.controls) if (c.trigger() >= 0) c.size = 1.6f;
        all.add(racing);
        all.add(new TouchProfile("Minimal").stick("LEFT", 0.13, 0.72, 1).button("A", 0.9, 0.8).button("B", 0.82, 0.62).menu());
        return all;
    }
}
