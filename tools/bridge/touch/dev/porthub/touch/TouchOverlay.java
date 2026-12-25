package dev.porthub.touch;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * The touch controls over a running game, with the quick menu and a small layout editor (V7 pages 35 and 36). It's a window
 * of the game's own activity: no permission, and nothing is sent to other apps. Touches that aren't on a control go on to
 * the game. All calls on the main thread.
 */
public final class TouchOverlay implements InputManager.InputDeviceListener {
    /** What the game's runner does with the controls. */
    public interface Backend {
        void pad(int buttons, float[] axes);
        void touch(float x, float y, boolean down);
        /** True while the menu or editor is open: the game gets no input at all, from a controller either. */
        void suspend(boolean on);
        void exit();
    }

    private static final int PANEL = 0xF2231F2C, ITEM = 0xFF362F42, SUBTLE = 0xFFB4AEC2, ACCENT = 0xFFBB8FFF, DANGER = 0xFFF2A0A8;
    private final Activity activity;
    private final Backend backend;
    /** PortHub's package name, for "Game settings". Null: unknown. */
    private final String host;
    private final WindowManager windows;
    private final InputManager inputs;
    private final int[] here = new int[2], there = new int[2];
    private TouchSettings settings;
    private FrameLayout root;
    private TouchView pad;
    private View panel;
    private TouchEdit edit;
    /** True while the game's soft keyboard is up: the pad is gone from the screen and releases everything. */
    private boolean typing;

    public TouchOverlay(Activity a, String host, Backend b) {
        activity = a; this.host = host; backend = b;
        windows = a.getWindowManager();
        inputs = (InputManager) a.getSystemService(Context.INPUT_SERVICE);
    }

    /** Call once the activity's window is on screen. Further calls do nothing. */
    public void show() {
        if (root != null || activity.getWindow().getDecorView().getWindowToken() == null) return;
        settings = load();
        pad = new TouchView(activity, settings.profile(), new TouchView.Listener() {
            // The canonical Xbox pad is the single source runners read; the backend call stays for native runners.
            @Override public void pad(int buttons, float[] axes) { VirtualXboxPad.publish(buttons, axes); backend.pad(buttons, axes); }
            @Override public void menu() { openMenu(); }
            @Override public void game(float x, float y, boolean down) {
                // The game's window may start beside a cutout, which this one covers.
                View game = activity.getWindow().getDecorView();
                pad.getLocationOnScreen(here);
                game.getLocationOnScreen(there);
                backend.touch(x + here[0] - there[0], y + here[1] - there[1], down);
            }
        });
        root = new FrameLayout(activity);
        root.addView(pad, new FrameLayout.LayoutParams(-1, -1));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 28) {
                DisplayCutout cut = insets.getDisplayCutout();
                if (cut != null) {
                    pad.insets(cut.getSafeInsetLeft(), cut.getSafeInsetTop(), cut.getSafeInsetRight(), cut.getSafeInsetBottom());
                    return insets;
                }
            }
            pad.insets(0, 0, 0, 0);
            return insets;
        });
        // Not focusable, so controller buttons keep going to the game. FLAG_ALT_FOCUSABLE_IM keeps this panel
        // below the soft keyboard instead of layered over it (a plain FLAG_NOT_FOCUSABLE window wins the
        // z-order against the IME and swallows the touches meant for the keyboard).
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
        p.token = activity.getWindow().getDecorView().getWindowToken();
        if (Build.VERSION.SDK_INT >= 28) p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        windows.addView(root, p);
        inputs.registerInputDeviceListener(this, new Handler(Looper.getMainLooper()));
        refresh();
    }

    /** The player came back: PortHub may have changed the settings meanwhile. */
    public void resume() {
        if (root == null) return;
        if (edit == null) { settings = load(); pad.use(settings.profile()); }
        refresh();
    }
    public void pause() { if (root != null) pad.release(); }
    public void destroy() {
        if (root == null) return;
        inputs.unregisterInputDeviceListener(this);
        windows.removeViewImmediate(root);
        root = null;
        VirtualXboxPad.clear();
    }

    private TouchSettings load() { TouchSettings s = TouchStore.load(activity); return s == null ? TouchSettings.standard() : s; }

    /**
     * The soft keyboard is up (or just went away). While typing, the whole pad leaves the screen, every held
     * control is let go and the game gets no pad input, so nothing writes or taps behind the keyboard.
     */
    public void typing(boolean on) {
        if (typing == on) return;
        typing = on;
        if (root == null) return;
        if (on) { pad.release(); backend.suspend(true); }
        else if (panel == null) backend.suspend(false);
        refresh();
    }

    /** Hidden altogether while a controller is connected, if the player wants that. An open menu stays. */
    private void refresh() {
        pad.onlyMenu(!settings.on && edit == null);
        boolean hide = typing || settings.hideWithPad && panel == null && padConnected(inputs);
        if (hide) pad.release();
        root.setVisibility(hide ? View.GONE : View.VISIBLE);
    }
    @Override public void onInputDeviceAdded(int id) { if (root != null) refresh(); }
    @Override public void onInputDeviceRemoved(int id) { if (root != null) refresh(); }
    @Override public void onInputDeviceChanged(int id) { if (root != null) refresh(); }

    /** A real controller: phones list keys and sensors as input devices too. */
    public static boolean padConnected(InputManager inputs) {
        for (int id : inputs.getInputDeviceIds()) if (isPad(inputs.getInputDevice(id))) return true;
        return false;
    }
    /** Not [VirtualPad]'s either: Android itself doesn't know that one, so it has no keys. */
    static boolean isPad(InputDevice d) {
        if (d == null || d.isVirtual() || (d.getSources() & InputDevice.SOURCE_GAMEPAD) != InputDevice.SOURCE_GAMEPAD) return false;
        boolean[] has = d.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B);
        return has[0] && has[1];
    }
    /** Whether the player has the controls on, as last saved or changed in the menu. */
    public boolean on() { return (settings == null ? load() : settings).on; }

    // ---------------------------------------------------------------- panels

    private int dp(float v) { return Math.round(v * activity.getResources().getDisplayMetrics().density); }

    private void close() {
        if (panel != null) root.removeView(panel);
        panel = null;
    }

    private void open(View v, FrameLayout.LayoutParams p) {
        close();
        panel = v;
        root.addView(v, p);
        backend.suspend(true);
        refresh();
    }

    private void backToGame() {
        close();
        edit = null;
        pad.edit(null);
        pad.setVisibility(View.VISIBLE);
        pad.use(settings.profile());
        TouchStore.save(activity, settings);
        refresh();
        backend.suspend(false);
    }

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(activity);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18), dp(12), dp(18), dp(12));
        return c;
    }

    private void card(LinearLayout rows) {
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(rows);
        scroll.setBackground(shape(PANEL, 16));
        // Takes the touches next to its rows, so none reach what's underneath.
        scroll.setClickable(true);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Math.min(dp(440), root.getWidth() - dp(24)), -2, Gravity.CENTER);
        p.topMargin = p.bottomMargin = dp(10);
        open(scroll, p);
    }

    private GradientDrawable shape(int color, float corner) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(corner));
        return g;
    }

    private TextView text(String s, int color, float size, boolean bold) {
        TextView t = new TextView(activity);
        t.setText(s); t.setTextColor(color); t.setTextSize(size);
        if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    private void row(LinearLayout into, String label, int color, View.OnClickListener click) {
        LinearLayout r = new LinearLayout(activity);
        r.addView(text(label, color, 15, false), new LinearLayout.LayoutParams(0, -1, 1));
        r.addView(text(">", SUBTLE, 15, false));
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(44));
        r.setContentDescription(label);
        r.setOnClickListener(click);
        into.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    private LinearLayout title(LinearLayout into, String name, Runnable onClose) {
        LinearLayout top = new LinearLayout(activity);
        top.addView(text(name, 0xFFFFFFFF, 18, true), new LinearLayout.LayoutParams(0, -1, 1));
        TextView x = text("x", 0xFFFFFFFF, 18, false);
        x.setGravity(Gravity.CENTER);
        x.setContentDescription("Close");
        x.setOnClickListener(v -> onClose.run());
        top.addView(x, new LinearLayout.LayoutParams(dp(48), dp(44)));
        into.addView(top, new LinearLayout.LayoutParams(-1, -2));
        return top;
    }

    private void openMenu() {
        LinearLayout rows = column();
        title(rows, "Quick controls", this::backToGame);
        LinearLayout line = new LinearLayout(activity);
        CheckBox shown = new CheckBox(activity);
        shown.setText("Show touch controls"); shown.setTextColor(0xFFFFFFFF); shown.setTextSize(15);
        shown.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        shown.setChecked(settings.on);
        shown.setOnCheckedChangeListener((v, on) -> { settings.on = on; refresh(); });
        line.addView(shown, new LinearLayout.LayoutParams(0, dp(44), 1));
        TextView opacity = text("", ACCENT, 15, false);
        line.addView(opacity, new LinearLayout.LayoutParams(-2, -1));
        rows.addView(line, new LinearLayout.LayoutParams(-1, -2));
        SeekBar bar = new SeekBar(activity);
        bar.setContentDescription("Opacity");
        bar.setMax(90);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        bar.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int v, boolean user) {
                opacity.setText("Opacity " + (v + 10) + "%");
                if (user) { settings.profile().opacity = (v + 10) / 100f; pad.invalidate(); }
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });
        bar.setProgress(1);
        bar.setProgress(Math.round(settings.profile().opacity * 100) - 10);
        rows.addView(bar, new LinearLayout.LayoutParams(-1, dp(32)));
        row(rows, "Edit touch layout", 0xFFFFFFFF, v -> openEditor());
        row(rows, "Switch layout: " + settings.profile().name, 0xFFFFFFFF, v -> openLayouts());
        if (host != null) row(rows, "Game settings in PortHub", 0xFFFFFFFF, v -> {
            Intent i = activity.getPackageManager().getLaunchIntentForPackage(host);
            backToGame();
            if (i != null) activity.startActivity(i.putExtra("porthub_game_app", activity.getPackageName()));
        });
        row(rows, "Exit game", DANGER, v -> openExit());
        card(rows);
    }

    private void openExit() {
        LinearLayout rows = column();
        title(rows, "Exit the game?", this::openMenu);
        rows.addView(text("Anything the game hasn't saved is lost.", SUBTLE, 14, false));
        row(rows, "Exit game", DANGER, v -> { TouchStore.save(activity, settings); backend.exit(); });
        row(rows, "Keep playing", 0xFFFFFFFF, v -> backToGame());
        card(rows);
    }

    /** The player's layouts, then the ones PortHub comes with. */
    private void openLayouts() {
        LinearLayout rows = column();
        title(rows, "Switch layout", this::openMenu);
        for (int i = 0; i < settings.profiles.size(); i++) {
            int at = i;
            row(rows, settings.profiles.get(i).name, i == settings.active ? ACCENT : 0xFFFFFFFF, v -> { settings.active = at; backToGame(); });
        }
        rows.addView(text("Add one", SUBTLE, 13, true));
        for (TouchProfile p : TouchProfile.presets()) {
            boolean have = false;
            for (TouchProfile mine : settings.profiles) have |= mine.name.equals(p.name);
            if (!have && settings.profiles.size() < TouchSettings.MOST_PROFILES) row(rows, p.name, 0xFFFFFFFF, v -> { settings.add(p); backToGame(); });
        }
        card(rows);
    }

    private void openEditor() {
        edit = new TouchEdit(settings.profile());
        pad.edit(edit);
        LinearLayout rows = column();
        rows.addView(text("Drag to move. Tap a control to change its size.", 0xFFFFFFFF, 14, false));
        LinearLayout change = new LinearLayout(activity), steps = new LinearLayout(activity);
        small(change, "Smaller", () -> size(-0.1f));
        small(change, "Bigger", () -> size(0.1f));
        small(change, "Copy", () -> edit.duplicate());
        small(change, "Delete", () -> edit.delete());
        small(steps, "Undo", () -> edit.undo());
        small(steps, "Redo", () -> edit.redo());
        small(steps, "Cancel", this::backToGame);
        small(steps, "Save", () -> { settings.profiles.set(settings.active, edit.profile()); backToGame(); });
        rows.addView(change);
        rows.addView(steps);
        rows.setBackground(shape(PANEL, 16));
        rows.setClickable(true);
        open(rows, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
    }

    private void size(float by) {
        TouchControl c = edit.control();
        if (c == null) return;
        edit.begin();
        edit.resize(edit.control().size + by);
    }

    private void small(LinearLayout into, String label, Runnable click) {
        TextView t = text(label, 0xFFFFFFFF, 14, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(shape(ITEM, 10));
        t.setOnClickListener(v -> { click.run(); if (pad != null) pad.invalidate(); });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(78), dp(44));
        p.setMargins(dp(4), dp(8), dp(4), 0);
        into.addView(t, p);
    }
}
