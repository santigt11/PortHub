package dev.porthub.macosrunner;

import android.app.NativeActivity;
import android.system.Os;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

import dev.porthub.bridge.BridgeProvider;
import dev.porthub.bridge.Starts;
import dev.porthub.touch.TouchOverlay;

/** The game: libporthub_macos.so's NativeActivity, full screen with the system bars hidden. */
public class GameActivity extends NativeActivity {
    /** A minute on screen: past the logos and the first loading, where a broken setup would have crashed. */
    private static final long RAN_AFTER_MS = 60_000;
    private final Runnable ran = () -> Starts.ran(this);
    private TouchOverlay touch;

    // host.c
    private static native void nativePad(int buttons, float lx, float ly, float rx, float ry, float l2, float r2);
    private static native void nativeTouch(float x, float y, boolean down);
    private static native void nativeSuspend(boolean on);

    @Override protected void onCreate(Bundle state) {
        prepareStart();
        // NativeActivity's own loader does not expose the library's JNI methods to Java: register it before onCreate.
        System.loadLibrary("porthub_macos");
        super.onCreate(state);
        touch = new TouchOverlay(this, BridgeProvider.property(this, "host"), new TouchOverlay.Backend() {
            @Override public void pad(int b, float[] a) { nativePad(b, a[0], a[1], a[2], a[3], a[4], a[5]); }
            @Override public void touch(float x, float y, boolean down) { nativeTouch(x, y, down); }
            @Override public void suspend(boolean on) { nativeSuspend(on); }
            // The library ends the process when the activity goes.
            @Override public void exit() { Starts.ok(GameActivity.this); finishAndRemoveTask(); }
        });
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (android.os.Build.VERSION.SDK_INT >= 28)
            getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        hideBars();
    }

    /** Tells the library, which loads Vulkan later, which driver to use and where to note how the start went. */
    private void prepareStart() {
        Starts start = Starts.begin(this);
        try {
            Os.setenv("PORTHUB_STARTING", Starts.startingFile(this), true);
            Os.setenv("PORTHUB_DRIVER_USED", Starts.usedFile(this), true);
            if (start.driverDir != null) {
                Os.setenv("PORTHUB_DRIVER_DIR", start.driverDir + "/", true);
                Os.setenv("PORTHUB_DRIVER_LIB", start.driverLibrary, true);
                Os.setenv("PORTHUB_DRIVER_HOOKS", getApplicationInfo().nativeLibraryDir, true);
            }
        } catch (android.system.ErrnoException ignored) { }
    }

    @Override protected void onResume() {
        super.onResume();
        touch.resume();
        getWindow().getDecorView().postDelayed(ran, RAN_AFTER_MS);
    }

    @Override protected void onDestroy() { touch.destroy(); super.onDestroy(); }

    @Override protected void onPause() {
        touch.pause();
        getWindow().getDecorView().removeCallbacks(ran);
        Starts.ok(this);
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) { hideBars(); touch.show(); }
    }

    @SuppressWarnings("deprecation")
    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }
}
