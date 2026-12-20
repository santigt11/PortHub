package dev.porthub.touch;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Everything about a game's touch controls, as it's kept on the device and exported. Anything that isn't plainly valid is refused. */
public final class TouchSettings {
    public static final int VERSION = 1, MOST_PROFILES = 12, MOST_CHARS = 64 << 10;
    public boolean on = true, hideWithPad = true;
    public int active;
    public final List<TouchProfile> profiles = new ArrayList<>();

    /** The recommended layout (Xbox-style gamepad), with nothing changed. */
    public static TouchSettings standard() {
        TouchSettings s = new TouchSettings();
        TouchProfile pad = null;
        for (TouchProfile p : TouchProfile.presets()) if ("Standard gamepad".equals(p.name)) pad = p;
        s.profiles.add(pad != null ? pad : TouchProfile.presets().get(0));
        return s;
    }

    public TouchProfile profile() { return profiles.get(active); }

    /** Adds [p] and uses it. It gets another name if its own is taken. */
    public void add(TouchProfile p) {
        if (profiles.size() >= MOST_PROFILES) throw new IllegalArgumentException("There's room for " + MOST_PROFILES + " layouts. Delete one first.");
        String name = p.name;
        for (int n = 2; named(name) != null; n++) name = p.name + " " + n;
        p.name = name;
        profiles.add(p);
        active = profiles.size() - 1;
    }

    private TouchProfile named(String name) {
        for (TouchProfile p : profiles) if (p.name.equals(name)) return p;
        return null;
    }

    public TouchSettings copy() {
        TouchSettings s = new TouchSettings();
        s.on = on; s.hideWithPad = hideWithPad; s.active = active;
        for (TouchProfile p : profiles) s.profiles.add(p.copy());
        return s;
    }

    public String toJson() {
        try {
            JSONArray all = new JSONArray();
            for (TouchProfile p : profiles) all.put(json(p));
            return new JSONObject().put("version", VERSION).put("on", on).put("hideWithPad", hideWithPad).put("active", active).put("profiles", all).toString();
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    private static JSONObject json(TouchProfile p) throws JSONException {
        JSONArray all = new JSONArray();
        for (TouchControl c : p.controls) {
            JSONObject o = new JSONObject().put("kind", c.kind).put("bind", c.bind).put("x", round(c.x)).put("y", round(c.y)).put("size", round(c.size));
            if (c.label != null && !c.label.isEmpty()) o.put("label", c.label);
            if (c.color >= 0) o.put("color", String.format("#%06X", c.color));
            all.put(o);
        }
        return new JSONObject().put("name", p.name).put("orientation", "landscape").put("opacity", round(p.opacity)).put("deadzone", round(p.deadzone))
            .put("sensitivity", round(p.sensitivity)).put("haptics", p.haptics).put("controls", all);
    }
    private static double round(float f) { return Math.round(f * 1000) / 1000.0; }

    /** One layout on its own, to share. */
    public static String export(TouchProfile p) {
        try {
            return new JSONObject().put("porthubTouchLayout", VERSION).put("profile", json(p)).toString(2);
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    public static TouchProfile importProfile(String text) {
        try {
            JSONObject o = read(text);
            if (o.optInt("porthubTouchLayout", 0) != VERSION) throw new IllegalArgumentException("That file isn't a touch layout this PortHub knows.");
            return profile(o.getJSONObject("profile"));
        } catch (JSONException e) { throw new IllegalArgumentException("That file isn't a touch layout.", e); }
    }

    /** Throws IllegalArgumentException with the reason when something isn't right. */
    public static TouchSettings fromJson(String text) {
        try {
            JSONObject o = read(text);
            if (o.getInt("version") != VERSION) throw new IllegalArgumentException("These touch settings are from another version of PortHub.");
            TouchSettings s = new TouchSettings();
            s.on = o.getBoolean("on");
            s.hideWithPad = o.getBoolean("hideWithPad");
            JSONArray all = o.getJSONArray("profiles");
            if (all.length() == 0 || all.length() > MOST_PROFILES) throw new IllegalArgumentException("That's not a usable number of layouts.");
            for (int i = 0; i < all.length(); i++) s.profiles.add(profile(all.getJSONObject(i)));
            s.active = o.getInt("active");
            if (s.active < 0 || s.active >= s.profiles.size()) throw new IllegalArgumentException("The chosen layout is missing.");
            return s;
        } catch (JSONException e) { throw new IllegalArgumentException("These touch settings can't be read.", e); }
    }

    private static JSONObject read(String text) throws JSONException {
        if (text == null || text.length() > MOST_CHARS) throw new IllegalArgumentException("That file is too big for a touch layout.");
        return new JSONObject(text);
    }

    private static TouchProfile profile(JSONObject o) throws JSONException {
        if (!"landscape".equals(o.optString("orientation", "landscape"))) throw new IllegalArgumentException("Only landscape layouts can be used.");
        TouchProfile p = new TouchProfile(text(o.getString("name"), 30));
        if (p.name.isEmpty()) throw new IllegalArgumentException("The layout has no name.");
        p.opacity = number(o, "opacity", 0.1f, 1);
        p.deadzone = number(o, "deadzone", 0, 0.5f);
        p.sensitivity = number(o, "sensitivity", 0.5f, 2);
        p.haptics = o.getBoolean("haptics");
        JSONArray all = o.getJSONArray("controls");
        if (all.length() > TouchProfile.MOST_CONTROLS) throw new IllegalArgumentException("The layout has too many controls.");
        int menus = 0;
        for (int i = 0; i < all.length(); i++) {
            JSONObject j = all.getJSONObject(i);
            TouchControl c = new TouchControl(j.getString("kind"), j.getString("bind"), number(j, "x", 0, 1), number(j, "y", 0, 1),
                number(j, "size", TouchControl.SMALLEST, TouchControl.BIGGEST));
            c.label = text(j.optString("label", ""), 8);
            String color = j.optString("color", "");
            if (!color.isEmpty()) {
                if (!color.matches("#[0-9A-Fa-f]{6}")) throw new IllegalArgumentException("The layout has a colour that isn't one.");
                c.color = Integer.parseInt(color.substring(1), 16);
            }
            if (!c.valid()) throw new IllegalArgumentException("The layout has a control PortHub doesn't know.");
            if (TouchControl.MENU.equals(c.kind)) menus++;
            p.controls.add(c);
        }
        if (menus > 1) throw new IllegalArgumentException("The layout has more than one PortHub button.");
        // Without it there'd be no way back to the controls while playing.
        if (menus == 0) p.controls.add(new TouchControl(TouchControl.MENU, "MENU", 0.5f, 0.07f, 1));
        return p;
    }

    private static float number(JSONObject o, String key, float low, float high) throws JSONException {
        float v = (float) o.getDouble(key);
        if (!(v >= low && v <= high)) throw new IllegalArgumentException("The layout's " + key + " is out of range.");
        return v;
    }

    /** One line of plain text. */
    public static String text(String s, int most) {
        String t = s.replaceAll("\\p{C}", "").trim();
        return t.length() > most ? t.substring(0, most).trim() : t;
    }
}
