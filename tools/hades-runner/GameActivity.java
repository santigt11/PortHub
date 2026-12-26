package dev.porthub.hadesprobe;

import android.app.NativeActivity;
import android.os.Bundle;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.AttachedSurfaceControl;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

import dev.porthub.bridge.BridgeProvider;
import dev.porthub.bridge.Starts;
import dev.porthub.touch.TouchOverlay;

public final class GameActivity extends NativeActivity {
    private static final long RAN_AFTER_MS = 60_000;
    private final Runnable ran = () -> Starts.ran(this);
    private TouchOverlay touch;

    // input.c
    private static native void nativePad(int buttons, float lx, float ly, float rx, float ry, float l2, float r2);
    private static native void nativeTouch(float x, float y, boolean down);
    private static native void nativeSuspend(boolean on);
    private static native void nativeBack();
    // Static: Activity recreation must keep presenting the same buffer queue
    // the native runner already owns (see renderSurface()).
    private static SurfaceControl layer;
    private static Surface surface;

    /** The Android window stays fullscreen; the game renders into renderWidth x renderHeight and is scaled to fit. */
    public Surface renderSurface(int width, int height, int renderWidth, int renderHeight) {
        if (android.os.Build.VERSION.SDK_INT < 31) return null;
        AttachedSurfaceControl root = getWindow().getDecorView().getRootSurfaceControl();
        if (root == null) return null;
        if (layer == null) {
            layer = new SurfaceControl.Builder().setName("Hades Vulkan")
                    .setBufferSize(renderWidth, renderHeight).build();
            surface = new Surface(layer);
        }
        try (SurfaceControl.Transaction tx = root.buildReparentTransaction(layer)) {
            if (tx == null) return null;
            tx.setLayer(layer, 1).setVisibility(layer, true)
                    .setBufferSize(layer, renderWidth, renderHeight)
                    .setPosition(layer, 0, 0)
                    .setScale(layer, width / (float) renderWidth, height / (float) renderHeight)
                    .apply();
        }
        return surface;
    }
    @Override protected void onCreate(Bundle state) {
        DriverStart.prepare(this);
        // The native engine remains alive across Activity recreation and Home.
        synchronized (SaveProvider.class) { SaveProvider.gameStarted = true; }
        File dir = getFilesDir();
        try (InputStream stub = getAssets().open("stub-x64")) {
            File runtime = new File(dir, "stub-x64");
            Files.copy(stub, runtime.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (!runtime.setExecutable(true, true)) throw new java.io.IOException("Cannot mark stub executable");
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("Cannot prepare the x64 runtime", ex);
        }
        File fmod = new File(dir, "fmod");
        if (new File(fmod, "libfmodstudio.so").isFile()) {
            org.fmod.FMOD.init(this);
            System.load(new File(fmod, "libfmod.so").getAbsolutePath());
            System.load(new File(fmod, "libfmodstudio.so").getAbsolutePath());
        }
        // NativeActivity's own loader does not expose the JNI methods to Java: register it before onCreate.
        System.loadLibrary("hadesprobe");
        super.onCreate(state);
        if ("on".equals(BridgeProvider.property(this, "touch"))) {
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

    /** Android Back/gesture is the game's cancel button: it must not finish the activity or kill the game. */
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        nativeBack();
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
