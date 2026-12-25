package dev.porthub.itbprobe;

import android.app.NativeActivity;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Bundle;
import android.system.Os;
import android.util.Log;
import android.view.InputDevice;
import android.view.View;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

import dev.porthub.bridge.BridgeProvider;
import dev.porthub.bridge.Starts;
import dev.porthub.touch.SoftKeyboard;
import dev.porthub.touch.TouchOverlay;

/** The game: libporthub_itb.so's NativeActivity, full screen with the system bars hidden. */
public final class GameActivity extends NativeActivity {
    /** A minute on screen: past the loading screens, where a broken setup would have crashed. */
    private static final long RAN_AFTER_MS = 60_000;
    private final Runnable ran = () -> Starts.ran(this);
    private TouchOverlay touch;
    private SoftKeyboard keyboard;

    // itb_sdl.c
    private static native void nativePad(int buttons, float lx, float ly, float rx, float ry, float l2, float r2);
    private static native void nativeTouch(float x, float y, boolean down);
    private static native void nativeSuspend(boolean on);
    private static native void nativeText(String text);
    private static native void nativeKey(int keyCode, boolean down);

    /** Called from the game's thread when one of its text fields opens (SDL_SetTextInputRect). */
    public void keyboardShow() {
        runOnUiThread(() -> { if (keyboard != null) keyboard.show(); });
    }

    /** Called when the text field closes or the game stops asking for text input. */
    public void keyboardHide() {
        runOnUiThread(() -> { if (keyboard != null) keyboard.hide(); });
    }

    private static void setenv(String name, String value) {
        try { Os.setenv(name, value, true); } catch (Exception ignored) { }
    }

    private void extract(String asset, File dest) throws IOException {
        dest.getParentFile().mkdirs();
        try (InputStream in = getAssets().open(asset)) {
            Files.copy(in, dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String readStamp(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8).trim(); }
        catch (Exception e) { return ""; }
    }

    private static long installedAt(android.content.Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime; }
        catch (Exception e) { return 0L; }
    }

    private static boolean upToDate(File stamp, long version, File... files) {
        if (!stamp.isFile() || !Long.toString(version).equals(readStamp(stamp))) return false;
        for (File f : files) if (!f.isFile() || f.length() == 0) return false;
        return true;
    }

    private static void writeStamp(File stamp, long version) {
        try {
            stamp.getParentFile().mkdirs();
            Files.write(stamp.toPath(), Long.toString(version).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    private static void fail(String message) {
        throw new IllegalStateException(message);
    }

    @Override protected void onCreate(Bundle state) {
        File dir = getFilesDir();
        String lib = getApplicationInfo().nativeLibraryDir;

        // x86_64 guest libraries are assets: Android's linker must not load them as ARM64 libraries.
        File x64 = new File(dir, "x64libs");
        File stamp = new File(dir, ".itb-assets-version");
        long version = installedAt(this);
        File libstdcxx = new File(x64, "libstdc++.so.6");
        File libgcc = new File(x64, "libgcc_s.so.1");
        try {
            if (!upToDate(stamp, version, libstdcxx, libgcc)) {
                extract("x64libs/libstdc++.so.6", libstdcxx);
                extract("x64libs/libgcc_s.so.1", libgcc);
                writeStamp(stamp, version);
            }
        } catch (IOException ex) {
            fail("Cannot extract the x64 libraries: " + ex.getMessage());
        }
        setenv("ITB_LIBS_DIR", x64.getAbsolutePath());

        String game = BridgeProvider.property(this, "game");
        String saves = BridgeProvider.property(this, "saves");
        String xdg = BridgeProvider.property(this, "xdg");
        if (xdg == null || xdg.isEmpty()) {
            if (saves != null && !saves.isEmpty()) xdg = new File(saves).getParent();
        }
        String log = BridgeProvider.property(this, "log");
        if (log == null || log.isEmpty()) log = new File(dir, "logs/itb.log").getAbsolutePath();
        String exe = BridgeProvider.property(this, "exe");
        if (game == null || game.isEmpty()) fail("porthub.properties has no game");
        if (saves == null || saves.isEmpty()) fail("porthub.properties has no saves");
        if (xdg == null || xdg.isEmpty()) fail("porthub.properties has no xdg");
        if (exe == null || exe.isEmpty()) fail("porthub.properties has no exe");

        File gameDir = new File(game);
        gameDir.mkdirs();
        String arg0 = exe;
        File localExe;
        try {
            localExe = internalExe(dir, gameDir, exe);
        } catch (IOException e) {
            fail("Cannot copy the game executable: " + e.getMessage());
            return;
        }
        exe = localExe.getAbsolutePath();
        setenv("BOX64_ARG0", arg0);

        new File(game).mkdirs();
        new File(saves).mkdirs();
        new File(xdg).mkdirs();
        new File(log).getParentFile().mkdirs();
        File home = new File(dir, "home");
        home.mkdirs();

        setenv("ITB_GAME_DIR", game);
        setenv("ITB_SAVE_DIR", saves);
        setenv("XDG_DATA_HOME", xdg);
        setenv("ITB_LOG_FILE", log);
        setenv("ITB_INTERNAL_DIR", dir.getAbsolutePath());
        setenv("ITB_HOME", home.getAbsolutePath());
        setenv("HOME", home.getAbsolutePath());
        setenv("ITB_EXE", exe);
        setenv("ITB_SELF", lib + "/libporthub_itb.so");
        setenv("ITB_SDL2", lib + "/libporthub_itb.so");
        setenv("ITB_LIBGL", lib + "/libgl4es.so");
        setenv("ITB_FMOD", lib + "/libfmod.so");
        setenv("ITB_FMODSTUDIO", lib + "/libfmodstudio.so");

        try {
            float hz = getWindowManager().getDefaultDisplay().getMode().getRefreshRate();
            if (hz > 1) setenv("ITB_REFRESH_HZ", Float.toString(hz));
        } catch (Exception ignored) { }
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) setenv("ITB_DEBUG", "1");

        int pads = 0;
        String padName = null;
        try {
            for (int id : InputDevice.getDeviceIds()) {
                InputDevice d = InputDevice.getDevice(id);
                if (d == null) continue;
                int sources = d.getSources();
                if ((sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                        || (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
                    pads++;
                    if (padName == null) padName = d.getName();
                }
            }
        } catch (Exception e) {
            Log.e("itb", "pad scan failed", e);
        }
        if (pads > 0) {
            setenv("ITB_GAMEPAD_PRESENT", "1");
            setenv("ITB_PAD_COUNT", Integer.toString(Math.min(pads, 4)));
            if (padName != null) setenv("ITB_PAD_NAME", padName);
        }

        try { org.fmod.FMOD.init(this); } catch (Throwable t) { Log.e("itb", "FMOD.init failed", t); }
        for (String name : new String[] {"libfmod.so", "libfmodstudio.so"}) {
            File f = new File(lib, name);
            if (f.isFile()) try { System.load(f.getAbsolutePath()); } catch (Throwable t) { Log.e("itb", "load " + name + " failed", t); }
        }

        prepareStart();
        // NativeActivity's own loader does not expose the library's JNI methods to Java: register it before onCreate.
        System.loadLibrary("porthub_itb");
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28)
            getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        boolean touchOn = "on".equals(BridgeProvider.property(this, "touch"));
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        if (touchOn) {
            // The game sees one controller from the start, before the first touch arrives.
            nativePad(0, 0f, 0f, 0f, 0f, 0f, 0f);
            touch = new TouchOverlay(this, BridgeProvider.property(this, "host"), new TouchOverlay.Backend() {
                @Override public void pad(int b, float[] a) { nativePad(b, a[0], a[1], a[2], a[3], a[4], a[5]); }
                @Override public void touch(float x, float y, boolean down) { nativeTouch(x, y, down); }
                @Override public void suspend(boolean on) { nativeSuspend(on); }
                @Override public void exit() {
                    Starts.ok(GameActivity.this);
                    finishAndRemoveTask();
                    android.os.Process.killProcess(android.os.Process.myPid());
                }
            });
        }
        keyboard = new SoftKeyboard(this, new SoftKeyboard.Listener() {
            @Override public void text(String text) { nativeText(text); }
            @Override public void key(int keyCode, boolean down) { nativeKey(keyCode, down); }
            // While the keyboard is up the touch pad must not sit over it or swallow its touches.
            @Override public void typing(boolean on) { if (touch != null) touch.typing(on); }
        });
    }

    /** Box64 requires an executable file; shared-storage FUSE files never have the execute bit, so run an internal copy. */
    private static File internalExe(File dir, File gameDir, String exe) throws IOException {
        File source = new File(exe);
        if (!source.isAbsolute()) source = new File(gameDir, exe);
        File target = new File(new File(dir, "game"), source.getName());
        File stamp = new File(dir, ".itb-exe");
        String key = source.length() + ":" + source.lastModified();
        if (!target.isFile() || target.length() != source.length() || !key.equals(readStamp(stamp))) {
            target.getParentFile().mkdirs();
            File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
            try (InputStream in = Files.newInputStream(source.toPath());
                 java.io.OutputStream out = Files.newOutputStream(tmp.toPath())) {
                byte[] buf = new byte[256 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            if (!tmp.renameTo(target)) {
                target.delete();
                if (!tmp.renameTo(target)) throw new IOException("Cannot install " + target);
            }
            try { Files.write(stamp.toPath(), key.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
            catch (Exception ignored) { }
        }
        try { Os.chmod(target.getAbsolutePath(), 0700); }
        catch (Exception e) { target.setExecutable(true, true); }
        return target;
    }

    /** Tells the native runner how this start is tracked (safe mode, status files). ITB has no Vulkan driver selection. */
    private void prepareStart() {
        Starts start = Starts.begin(this);
        try {
            Os.setenv("PORTHUB_STARTING", Starts.startingFile(this), true);
            Os.setenv("PORTHUB_DRIVER_USED", Starts.usedFile(this), true);
            Os.setenv("PORTHUB_DRIVER_STATUS", Starts.statusFile(this), true);
            Os.setenv("PORTHUB_DRIVER_DIR", "", true);
            Os.setenv("PORTHUB_DRIVER_LIB", "", true);
            Os.setenv("PORTHUB_DRIVER_HOOKS", "", true);
        } catch (Exception ignored) { }
    }

    @Override protected void onResume() {
        super.onResume();
        if (touch != null) touch.resume();
        getWindow().getDecorView().postDelayed(ran, RAN_AFTER_MS);
    }

    @Override protected void onPause() {
        if (touch != null) touch.pause();
        if (keyboard != null) keyboard.hide();
        getWindow().getDecorView().removeCallbacks(ran);
        Starts.ok(this);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (touch != null) touch.destroy();
        if (keyboard != null) keyboard.destroy();
        getWindow().getDecorView().removeCallbacks(ran);
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && touch != null) touch.show();
    }
}
