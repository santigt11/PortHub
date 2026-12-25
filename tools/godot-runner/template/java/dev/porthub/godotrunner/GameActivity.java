package dev.porthub.godotrunner;

import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Matrix;
import android.graphics.Point;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.Os;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import dev.porthub.bridge.BridgeProvider;
import dev.porthub.bridge.Starts;
import dev.porthub.bridge.SteamAnswer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.godotengine.godot.FullScreenGodotApp;
import org.godotengine.godot.GodotRenderView;

/**
 * Starts Godot's own player with the game's pack: the .pck, or .exe with a pack inside, that porthub.properties names. Godot also reads the
 * override.cfg that PortHub put next to it (GodotBuilder), which switches on the scripts in assets/porthub.
 */
public class GameActivity extends FullScreenGodotApp {
    /** How much smaller than the screen the game is drawn. */
    private float scale = 1;

    /** A minute on screen: past the logos and the first loading, where a broken setup would have crashed. */
    private static final long RAN_AFTER_MS = 60_000;
    private final Runnable ran = () -> Starts.ran(getApplicationContext());
    private File pack, saves;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        pack = new File(String.valueOf(BridgeProvider.property(base, "pack")));
        saves = new File(String.valueOf(BridgeProvider.property(base, "saves")));
        saves.mkdirs();
    }

    /** The game's user:// folder: Godot asks its activity for it. The app's own files stay in the app's folder. */
    @Override
    public File getFilesDir() { return saves; }

    /** Godot only opens files below the folders its activity names, so this is the one with the game's files. */
    @Override
    public File getExternalFilesDir(String type) { return type == null ? pack.getParentFile() : super.getExternalFilesDir(type); }

    /** The second folder Godot may open files in. It has the note about this start, which mobile.gd takes away once the game runs. */
    @Override
    public File getCacheDir() { return getApplicationContext().getFilesDir(); }

    /** From 4.6 on, Godot asks the app for the folders above, not its activity. This stands in for the app, for Godot only. */
    private void giveFolders(Context app) {
        Context folders = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getFilesDir() { return GameActivity.this.getFilesDir(); }
            @Override public File getExternalFilesDir(String type) { return GameActivity.this.getExternalFilesDir(type); }
            @Override public File getCacheDir() { return GameActivity.this.getCacheDir(); }
        };
        try {
            // Makes the one Godot object there is. Older versions make theirs from the activity and don't have this.
            org.godotengine.godot.Godot.class.getMethod("getInstance", Context.class).invoke(null, folders);
        } catch (NoSuchMethodException ignored) {
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void onCreate(Bundle state) {
        Context app = getApplicationContext();
        giveFolders(app);
        Starts start = Starts.begin(app);
        int height = start.safe ? 0 : BridgeProvider.setting(app, "height"), fps = start.safe ? 0 : BridgeProvider.setting(app, "fps");
        try {
            Os.setenv("PORTHUB_FPS", Integer.toString(fps), true);
            Os.setenv("PORTHUB_PACK", pack.getPath(), true);
            Os.setenv("PORTHUB_STEAM", Integer.toString(SteamAnswer.confirmed(app)), true);
            Os.setenv("PORTHUB_STARTING", Starts.startingFile(app), true);
        } catch (ErrnoException ignored) { }
        unpackCode();
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 28)
            getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        Point screen = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(screen);
        int shorter = Math.min(screen.x, screen.y);
        if (height > 0 && height < shorter) resize((float) height / shorter, Math.round((float) height / shorter * Math.max(screen.x, screen.y)), height);
    }

    /** Games written in C#: their code and .NET go where Godot looks for them, once for each build of the app (GodotDotnet). */
    private void unpackCode() {
        String name = BridgeProvider.property(this, "dotnet");
        if (name == null) return;
        File dir = new File(getCacheDir(), "data_" + name + "_android_arm64"), manifest = new File(dir, ".dotnet-publish-manifest");
        try {
            byte[] wanted = read(getAssets().open("dotnet.manifest"));
            if (manifest.isFile() && Arrays.equals(read(new FileInputStream(manifest)), wanted)) return;
            manifest.delete();
            dir.mkdirs();
            try (ZipInputStream zip = new ZipInputStream(getAssets().open("dotnet.zip"))) {
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null; )
                    try (OutputStream out = new FileOutputStream(new File(dir, new File(entry.getName()).getName()))) { copy(zip, out); }
            }
            // Last: without it, the next start does it all again.
            try (OutputStream out = new FileOutputStream(manifest)) { out.write(wanted); }
        } catch (IOException e) {
            throw new IllegalStateException("The game's code couldn't be unpacked. Is there room on the device?", e);
        }
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream from = in) { copy(from, out); }
        return out.toByteArray();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] part = new byte[1 << 16];
        for (int n; (n = in.read(part)) > 0; ) out.write(part, 0, n);
    }

    /** Android stretches it to the screen. Godot's own 3D scaling fails on its mobile renderer in 4.1. */
    private void resize(float to, int width, int height) {
        SurfaceView view = surface(getWindow().getDecorView());
        if (view == null) {
            // From 4.4 on, Godot adds it later.
            if (!isFinishing()) handler.postDelayed(() -> resize(to, width, height), 20);
            return;
        }
        scale = to;
        view.getHolder().setFixedSize(width, height);
    }

    /** Godot 4.6 takes --fullscreen as done and never hides Android's bars, not even when the game asks for it. */
    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus) return;
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController bars = getWindow().getInsetsController();
            if (bars == null) return;
            bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(WindowInsets.Type.systemBars());
        } else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    public void onResume() {
        super.onResume();
        getWindow().getDecorView().postDelayed(ran, RAN_AFTER_MS);
    }

    @Override
    public void onPause() {
        getWindow().getDecorView().removeCallbacks(ran);
        Starts.ok(getApplicationContext());
        super.onPause();
    }

    /** Desktop games open their menu with Escape, so Back is that. Godot would close the game. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_BACK) {
            if (event.isSystem()) return super.dispatchKeyEvent(event);
            beforeFrame(() -> super.dispatchKeyEvent(event));
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
            beforeFrame(() -> super.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
            handler.postDelayed(() -> beforeFrame(() -> super.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))), POINT_MS);
        }
        return true;
    }

    /** What the player did since the last frame, for Godot. Only used on Android's own thread. */
    private final List<Runnable> inputs = new ArrayList<>();

    /**
     * Has Godot take [input] right before its next frame, as on a PC. Godot up to 4.3 puts it in its queue whenever it comes, also halfway
     * through a frame, and so ahead of what the game itself sent in that frame. Digseum tells itself "a frame has passed" that way, and now and
     * then showed a box before its text had a size.
     */
    private void beforeFrame(Runnable input) {
        inputs.add(input);
        if (inputs.size() > 1) return;
        SurfaceView view = surface(getWindow().getDecorView());
        if (!(view instanceof GodotRenderView)) {
            giveInputs();
            return;
        }
        // Godot's thread waits while Android's hands them over. Never the other way round: a frame can take long.
        ((GodotRenderView) view).queueOnRenderThread(() -> {
            CountDownLatch given = new CountDownLatch(1);
            handler.postAtFrontOfQueue(() -> {
                giveInputs();
                given.countDown();
            });
            try {
                given.await(50, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void giveInputs() {
        List<Runnable> now = new ArrayList<>(inputs);
        inputs.clear();
        for (Runnable input : now) input.run();
    }

    /** How long a touch only points before it presses: a few frames, also at 30 fps. */
    private static final int POINT_MS = 80;

    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Touches that wait for the first one to press, or null. */
    private List<MotionEvent> waiting;

    /** The finger that is the mouse, or -1. */
    private int finger = -1;

    /**
     * The first finger is the mouse, because that's what desktop games are made for. As touches, a press would also be lost when pointing at
     * something opens a popup: Godot closes that first, and drops the mouse button it had made of the touch.
     *
     * Desktop games look at what's under the pointer in one frame and act on a click in the next, so a finger has to point before it presses.
     * Without this, the first tap only moves the pointer there. Positions are also brought to the size Godot draws in.
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) finger = event.getPointerId(0);
        int index = finger < 0 ? -1 : event.findPointerIndex(finger);
        if (index < 0) return true;
        if (action == MotionEvent.ACTION_POINTER_DOWN) return true;
        if (action == MotionEvent.ACTION_POINTER_UP) {
            if (event.getActionIndex() != index) return true;
            action = MotionEvent.ACTION_UP;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) finger = -1;
        if (action == MotionEvent.ACTION_DOWN && waiting == null) {
            waiting = new ArrayList<>();
            MotionEvent pointing = mouse(event, MotionEvent.ACTION_HOVER_MOVE, index);
            beforeFrame(() -> {
                super.dispatchGenericMotionEvent(pointing);
                pointing.recycle();
            });
            handler.postDelayed(this::press, POINT_MS);
        }
        MotionEvent mine = mouse(event, action, index);
        if (waiting != null) {
            waiting.add(mine);
            return true;
        }
        touch(mine);
        return true;
    }

    private void touch(MotionEvent event) {
        beforeFrame(() -> {
            super.dispatchTouchEvent(event);
            event.recycle();
        });
    }

    private MotionEvent mouse(MotionEvent event, int action, int index) {
        MotionEvent made = MotionEvent.obtain(event.getDownTime(), event.getEventTime(), action, event.getX(index) * scale, event.getY(index) * scale, 0);
        made.setSource(InputDevice.SOURCE_MOUSE);
        return made;
    }

    private void press() {
        List<MotionEvent> events = waiting;
        waiting = null;
        for (int i = 0; i < events.size(); i++) {
            MotionEvent event = events.get(i);
            // A short tap keeps its press for a moment, so that a game that asks "is it down?" sees it.
            boolean up = event.getActionMasked() == MotionEvent.ACTION_UP;
            handler.postDelayed(() -> touch(event), up ? POINT_MS / 2 : 0);
        }
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        // Android uses its own again once this returns.
        MotionEvent mine = event.isFromSource(InputDevice.SOURCE_CLASS_POINTER) ? scaled(event) : MotionEvent.obtain(event);
        beforeFrame(() -> {
            super.dispatchGenericMotionEvent(mine);
            mine.recycle();
        });
        return true;
    }

    private MotionEvent scaled(MotionEvent event) {
        MotionEvent copy = MotionEvent.obtain(event);
        Matrix matrix = new Matrix();
        matrix.setScale(scale, scale);
        copy.transform(matrix);
        return copy;
    }

    private static SurfaceView surface(View view) {
        if (view instanceof SurfaceView) return (SurfaceView) view;
        if (view instanceof ViewGroup)
            for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
                SurfaceView found = surface(((ViewGroup) view).getChildAt(i));
                if (found != null) return found;
            }
        return null;
    }

    @Override
    public List<String> getCommandLine() {
        // Hiding Android's bars is --use_immersive up to Godot 4.3 and --fullscreen from 4.4.
        List<String> line = new ArrayList<>(Arrays.asList("--use_immersive", "--fullscreen"));
        // From 4.6 on, Godot refuses these two, and mount.gd opens the pack.
        if (BridgeProvider.property(this, "mount") == null)
            line.addAll(Arrays.asList("--main-pack", pack.getPath(), "--script", "res://porthub/boot.gd"));
        return line;
    }
}
