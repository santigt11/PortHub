package dev.porthub.kdprobe;

import android.app.NativeActivity;
import android.content.res.AssetManager;
import android.os.Bundle;
import android.system.Os;
import android.view.View;
import android.view.WindowManager;
import android.util.Log;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

import dev.porthub.bridge.BridgeProvider;
import dev.porthub.bridge.Starts;
import dev.porthub.touch.TouchOverlay;

/** The game: libkdprobe.so's NativeActivity, full screen with the system bars hidden. */
public final class GameActivity extends NativeActivity {
    static {
        System.loadLibrary("kdvkloader");
    }
    private static native boolean preloadVulkan(String path);
    // input.c
    private static native void nativePad(int buttons, float lx, float ly, float rx, float ry, float l2, float r2);
    private static native void nativeTouch(float x, float y, boolean down);
    private static native void nativeSuspend(boolean on);
    private static android.content.res.AssetManager assets;
    private TouchOverlay touch;

    /** A minute on screen: past the loading screens, where a broken setup would have crashed. */
    private static final long RAN_AFTER_MS = 60_000;
    private final Runnable ran = () -> Starts.ran(this);

    private static void extract(String asset, File dest) throws java.io.IOException {
        dest.getParentFile().mkdirs();
        try (InputStream in = assets.open(asset)) {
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

    private static void setenv(String name, String value) {
        try { Os.setenv(name, value, true); } catch (Exception ignored) { }
    }

    @Override protected void onCreate(Bundle state) {
        assets = getAssets();
        File dir = getFilesDir();
        File dxvk = new File(dir, "dxvk");
        File stamp = new File(dir, ".kd-assets-version");
        long version = installedAt(this);
        File dxgi = new File(dxvk, "dxgi.dll");
        File d3d11 = new File(dxvk, "d3d11.dll");
        File stub = new File(dir, "stub-x64");
        try {
            if (!upToDate(stamp, version, dxgi, d3d11, stub)) {
                extract("dxvk/dxgi.dll", dxgi);
                extract("dxvk/d3d11.dll", d3d11);
                extract("stub-x64", stub);
                stub.setExecutable(true, true);
                writeStamp(stamp, version);
            } else {
                stub.setExecutable(true, true);
            }
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("Cannot prepare runtime files", ex);
        }
        // Paths written by PortHub into assets/porthub.properties (Internal storage/PortHub/Keep Driving/...).
        String game = BridgeProvider.property(this, "game");
        if (game != null && !game.isEmpty()) setenv("KD_GAME_DIR", game);
        String saves = BridgeProvider.property(this, "saves");
        if (saves != null && !saves.isEmpty()) {
            new File(saves).mkdirs();
            setenv("KD_SAVE_DIR", saves);
        }
        // Keep the runner's own log in the app's external files directory, as the standalone probe does.
        try { File ext = getExternalFilesDir(null); if (ext != null) ext.mkdirs(); } catch (Exception ignored) { }
        prepareStart();
        // Tell the native side a gamepad is attached even before its first event,
        // so GameMaker's XInput polling sees it from the start.
        try {
            boolean pad = false;
            for (int id : android.view.InputDevice.getDeviceIds()) {
                android.view.InputDevice d = android.view.InputDevice.getDevice(id);
                if (d != null && (d.getSources() & android.view.InputDevice.SOURCE_GAMEPAD)
                        == android.view.InputDevice.SOURCE_GAMEPAD) pad = true;
            }
            if (pad) Os.setenv("KD_GAMEPAD_PRESENT", "1", true);
        } catch (Exception ignored) { }
        // Load our libvulkan.so first so libkdprobe.so's DT_NEEDED resolves
        // to the shim instead of Android's already loaded system libvulkan.
        boolean ok = preloadVulkan(getApplicationInfo().nativeLibraryDir + "/libvulkan.so");
        Log.i("KdVk", "preloadVulkan=" + ok);
        super.onCreate(state);
        // NativeActivity has loaded it already, but for itself: this lets Java find nativePad/nativeTouch/nativeSuspend.
        System.loadLibrary("kdprobe");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (android.os.Build.VERSION.SDK_INT >= 28)
            getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        if ("on".equals(BridgeProvider.property(this, "touch"))) {
            // XInput sees the controller from the start, before the first touch arrives.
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
    }

    /** Tells the library which driver PortHub chose, or falls back to Android's own, before it loads Vulkan. */
    private void prepareStart() {
        Starts start = Starts.begin(this);
        try {
            Os.setenv("PORTHUB_STARTING", Starts.startingFile(this), true);
            Os.setenv("PORTHUB_DRIVER_USED", Starts.usedFile(this), true);
            Os.setenv("PORTHUB_DRIVER_STATUS", Starts.statusFile(this), true);
            if (start.driverDir != null) {
                Os.setenv("PORTHUB_DRIVER_DIR", start.driverDir + "/", true);
                Os.setenv("PORTHUB_DRIVER_LIB", start.driverLibrary, true);
                Os.setenv("PORTHUB_DRIVER_HOOKS", getApplicationInfo().nativeLibraryDir, true);
            } else {
                Os.setenv("PORTHUB_DRIVER_DIR", "", true);
                Os.setenv("PORTHUB_DRIVER_LIB", "", true);
                Os.setenv("PORTHUB_DRIVER_HOOKS", "", true);
            }
        } catch (Exception ignored) { }
    }

    @Override protected void onResume() {
        super.onResume();
        if (touch != null) touch.resume();
        getWindow().getDecorView().postDelayed(ran, RAN_AFTER_MS);
    }

    @Override protected void onPause() {
        if (touch != null) touch.pause();
        getWindow().getDecorView().removeCallbacks(ran);
        Starts.ok(this);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (touch != null) touch.destroy();
        getWindow().getDecorView().removeCallbacks(ran);
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && touch != null) touch.show();
    }
}
