package dev.porthub.unityrunner;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;

import com.unity3d.player.UnityPlayer;

import dev.porthub.bridge.BridgeProvider;
import dev.porthub.bridge.Starts;
import dev.porthub.touch.TouchOverlay;
import dev.porthub.touch.VirtualXboxPad;

/**
 * PortHub's activity for a game run on Unity's Android player. It hosts Unity's UnityPlayer view and passes it the
 * activity's lifecycle and input. The game's asset bundles and saves live in shared storage (Internal storage/PortHub/...),
 * so the player is only started once storage access is granted. Keeping saves there means they outlive this app: it
 * can be rebuilt, re-signed or reinstalled without losing them, and PortHub can put Steam Cloud saves there.
 * Works with Unity 5's player (no start()/stop()/lowMemory(), built with a ContextWrapper), Unity 2017's, and 2019+
 * players, which dropped start()/stop() and take input through the
 * view's own key and motion handlers, and Unity 2023's, where the player (UnityPlayerForActivityOrService) is no longer
 * a view but holds one (getFrameLayout()); that player is driven through reflection, since the template compiles
 * against the older classes.
 */
public class GameActivity extends Activity {
    private static final int REQUEST_STORAGE = 1;
    private static final String[] STORAGE = { Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE };
    private UnityPlayer player;
    private boolean resumed;
    /** Unity 2019+ player: no start()/stop(), destroy() instead of quit(). */
    private boolean modern;
    /** Unity 5's player: no start()/stop() and no lowMemory(), but still quit() and injectEvent(). */
    private boolean legacy5;
    /** Unity 2023's player (UnityPlayerForActivityOrService), or null; [view] is its frame layout. */
    private Object player23;
    private android.view.View view;
    /** The activity the game's frame-rate setting asks; the game calls setPreferredFrameRate from its own thread. */
    private static GameActivity current;
    private float preferredFrameRate = -1f;
    /** PortHub's on-screen gamepad, only when PortHub built this game's app with it. */
    private TouchOverlay touch;
    private boolean touchSuspended, touchDown;
    private long touchDownTime, padDownTime;
    private float touchX, touchY;
    private int padButtons;
    private final float[] padAxes = new float[6];
    private static final int VIRTUAL_PAD = 0x5048;
    private static final int PAD_SOURCE = InputDevice.SOURCE_JOYSTICK | InputDevice.SOURCE_GAMEPAD;

    @Override protected void onCreate(Bundle state) {
        current = this;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(state);
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (granted()) startPlayer();
        else requestPermissions(STORAGE, REQUEST_STORAGE);
    }

    /**
     * Asks for a display refresh rate suited to a target frame rate in frames per second.
     * 0 (or less) lets the system decide. Called from Unity's main thread; the window and its
     * surface are updated on the UI thread.
     */
    public static void setPreferredFrameRate(float fps) {
        final GameActivity a = current;
        if (a == null || !Float.isFinite(fps) || fps < 0f) return;
        a.runOnUiThread(() -> a.applyPreferredFrameRate(fps));
    }

    private void applyPreferredFrameRate(float fps) {
        preferredFrameRate = fps;
        float hz = preferredRefreshRateFor(fps);
        boolean surfaceSet = false;
        try {
            if (hz > 0f && android.os.Build.VERSION.SDK_INT >= 30) {
                Surface s = findGameSurface(getWindow().getDecorView());
                if (s != null && s.isValid()) try {
                    if (android.os.Build.VERSION.SDK_INT >= 31) {
                        s.setFrameRate(hz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                                Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
                    } else {
                        s.setFrameRate(hz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                    }
                    surfaceSet = true;
                } catch (RuntimeException e) {
                    Log.w("PortHub", "Surface.setFrameRate failed", e);
                }
            }
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.preferredRefreshRate = hz;
            getWindow().setAttributes(lp);
        } catch (RuntimeException e) {
            Log.w("PortHub", "frame rate update failed", e);
        }
        Log.i("PortHub", "frame rate " + hz + (surfaceSet ? " (surface+window)" : " (window)") + " for " + fps + " fps");
    }

    /** Lowest display mode that serves the target (at least 60 Hz), else the panel's maximum. */
    private float preferredRefreshRateFor(float fps) {
        if (fps <= 0f) return 0f;
        float want = Math.max(fps, 60f);
        float best = 0f, max = 0f;
        try {
            Display display = android.os.Build.VERSION.SDK_INT >= 30
                    ? getDisplay() : getWindowManager().getDefaultDisplay();
            if (display != null) {
                Display.Mode[] modes = display.getSupportedModes();
                if (modes != null) for (Display.Mode mode : modes) {
                    float rate = mode.getRefreshRate();
                    if (!Float.isFinite(rate) || rate <= 0f) continue;
                    if (rate > max) max = rate;
                    // Tolerancia de 0,5 Hz: algunos paneles reportan 59,94 Hz para el modo nominal de 60 Hz.
                    if (rate >= want - 0.5f && (best <= 0f || rate < best)) best = rate;
                }
            }
        } catch (RuntimeException e) {
            Log.w("PortHub", "display modes unavailable", e);
        }
        if (best > 0f) return best;
        if (max > 0f) return max;
        return want;
    }

    private static Surface findGameSurface(View view) {
        if (view instanceof SurfaceView) {
            Surface s = ((SurfaceView) view).getHolder().getSurface();
            if (s != null && s.isValid()) return s;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Surface s = findGameSurface(group.getChildAt(i));
                if (s != null) return s;
            }
        }
        return null;
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != REQUEST_STORAGE) return;
        if (granted()) {
            // Start over in a new process rather than starting the player in this one. Android changes how this
            // process sees shared storage after the grant, and Unity then finds bundles it had open "modified" and
            // stops reading them (Risk of Rain 2's first launch: hundreds of "Archive file was modified" errors,
            // missing models). A restart only happens on the first launch.
            startActivity(new Intent(getIntent()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            android.os.Process.killProcess(android.os.Process.myPid());
        } else {
            TextView t = new TextView(this);
            t.setPadding(48, 48, 48, 48);
            t.setTextSize(18);
            t.setText(getString(R.string.storage_needed));
            setContentView(t);
        }
    }

    private boolean granted() {
        for (String p : STORAGE) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    private void startPlayer() {
        if (player != null) return;
        prepareSaves(property("saves"));
        keepLog(property("saves"));
        // Unity's player reads its command-line options (e.g. -force-gles30) from the "unity" extra.
        String args = property("args");
        if (args != null && !args.isEmpty() && getIntent().getStringExtra("unity") == null) getIntent().putExtra("unity", args);
        // "il2cppRoot=/path": the game folder for PortHub's IL2CPP loader, which reads it from files/il2cpp_root.
        String il2cppRoot = property("il2cppRoot");
        if (il2cppRoot != null) try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(getFilesDir(), "il2cpp_root"))) {
            out.write(il2cppRoot.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException ignored) { }
        // "env=NAME=value;NAME=value": set before the player loads Mono, which reads e.g. its GC settings at start.
        String env = property("env");
        if (env != null) for (String kv : env.split(";")) {
            int eq = kv.indexOf('=');
            if (eq > 0) try { android.system.Os.setenv(kv.substring(0, eq).trim(), kv.substring(eq + 1).trim(), true); } catch (Exception ignored) { }
        }
        // The player's settings in PortHub (BridgeProvider keeps them): the patched game reads these when it sets its display.
        // In safe mode it starts as if none were set.
        Starts start = Starts.begin(this);
        boolean safe = start.safe;
        // Solo cuando la receta declara drivers=on, hay un driver elegido y no es modo seguro se usa el proxy
        // Vulkan local. Si la receta vuelve a GLES, un porthub_driver antiguo en filesDir se ignora.
        // Prueba: driverLib=libvulkan_radeon.so carga un driver incluido en el APK desde nativeLibraryDir.
        String driverLib = property("driverLib");
        if ("on".equals(property("drivers")) && !safe && driverLib != null && !driverLib.isEmpty()) preloadVulkanFrom(getApplicationInfo().nativeLibraryDir, driverLib);
        else if ("on".equals(property("drivers")) && !safe && start.driverDir != null) preloadVulkan(start);
        if (!safe) for (String name : BridgeProvider.SETTINGS) {
            int value = BridgeProvider.setting(this, name);
            if (value > 0) try { android.system.Os.setenv("PORTHUB_" + name.toUpperCase(java.util.Locale.ROOT), Integer.toString(value), true); } catch (Exception ignored) { }
        }
        seedPlayerPrefs(property("prefs"));
        if ("on".equals(property("fmod"))) loadFmod();
        // The canonical virtual Xbox pad (dev.porthub.touch.VirtualXboxPad) for the managed pad shims and the
        // Input System bridge; without the library they simply see no virtual pad.
        if ("on".equals(property("touch"))) {
            try { System.loadLibrary("porthub_virtpad"); } catch (Throwable t) { Log.w("PortHub", "virtpad unavailable", t); }
            try { android.system.Os.setenv("PORTHUB_VIRTPAD", "1", true); } catch (Throwable ignored) { }
        }
        player23 = newPlayer2023();
        if (player23 != null) {
            modern = true;
            view = (android.view.View) call23("getFrameLayout", new Class<?>[0]);
        } else {
            try { UnityPlayer.class.getMethod("start"); } catch (NoSuchMethodException e) { modern = true; }
            if (modern) try { UnityPlayer.class.getMethod("destroy"); } catch (NoSuchMethodException e) { modern = false; legacy5 = true; }
            player = newPlayer();
            String data = property("data");
            if (data != null && !data.isEmpty()) for (String archive : data.split("\\|")) addArchive(archive.trim());
            view = (android.view.View) (Object) player;
        }
        setContentView(view);
        view.requestFocus();
        if (touch == null && "on".equals(property("touch"))) {
            touch = new TouchOverlay(this, BridgeProvider.property(this, "host"), new TouchOverlay.Backend() {
                // Phase 1: TouchOverlay already published the canonical Xbox state; read it back from there.
                @Override public void pad(int b, float[] a) { VirtualXboxPad.Snapshot s = VirtualXboxPad.snapshot(); onPad(s.buttons, s.axes); }
                @Override public void touch(float x, float y, boolean down) { onTouch(x, y, down); }
                @Override public void suspend(boolean on) { onSuspend(on); }
                @Override public void exit() { Starts.ok(GameActivity.this); finishAndRemoveTask(); }
            });
        }
    }

    /** Carga el proxy libvulkan.so de la app con RTLD_GLOBAL antes de que exista UnityPlayer. */
    private void preloadVulkan(Starts start) {
        try {
            android.system.Os.setenv("PORTHUB_DRIVER_DIR", start.driverDir + "/", true);
            android.system.Os.setenv("PORTHUB_DRIVER_LIB", start.driverLibrary, true);
            android.system.Os.setenv("PORTHUB_DRIVER_HOOKS", getApplicationInfo().nativeLibraryDir, true);
            android.system.Os.setenv("PORTHUB_DRIVER_USED", Starts.usedFile(this), true);
            android.system.Os.setenv("PORTHUB_DRIVER_STATUS", Starts.statusFile(this), true);
            System.loadLibrary("porthub_vkloader");
            File proxy = new File(getApplicationInfo().nativeLibraryDir, "libvulkan.so");
            boolean ok = nativePreloadVulkan(proxy.getAbsolutePath());
            Log.i("PortHub", "Vulkan proxy preloaded: " + ok);
        } catch (Throwable t) {
            Log.w("PortHub", "Vulkan proxy not preloaded; the game uses Android's driver", t);
        }
    }
    private static native boolean nativePreloadVulkan(String path);

    /** Como preloadVulkan, pero con el driver en el directorio de librerías nativas del APK (pruebas). */
    private void preloadVulkanFrom(String dir, String library) {
        try {
            android.system.Os.setenv("PORTHUB_DRIVER_DIR", dir + "/", true);
            android.system.Os.setenv("PORTHUB_DRIVER_LIB", library, true);
            android.system.Os.setenv("PORTHUB_DRIVER_HOOKS", dir, true);
            android.system.Os.setenv("PORTHUB_DRIVER_USED", Starts.usedFile(this), true);
            android.system.Os.setenv("PORTHUB_DRIVER_STATUS", Starts.statusFile(this), true);
            System.loadLibrary("porthub_vkloader");
            File proxy = new File(dir, "libvulkan.so");
            boolean ok = nativePreloadVulkan(proxy.getAbsolutePath());
            Log.i("PortHub", "Vulkan proxy preloaded for " + library + ": " + ok);
        } catch (Throwable t) {
            Log.w("PortHub", "Vulkan proxy not preloaded for " + library, t);
        }
    }

    /** Unity 2023's player, built with a lifecycle listener that sends the app to the background when Unity unloads. */
    private Object newPlayer2023() {
        Class<?> c;
        try { c = Class.forName("com.unity3d.player.UnityPlayerForActivityOrService"); } catch (ClassNotFoundException e) { return null; }
        try {
            Class<?> events = Class.forName("com.unity3d.player.IUnityPlayerLifecycleEvents");
            Object listener = java.lang.reflect.Proxy.newProxyInstance(getClassLoader(), new Class<?>[] { events },
                new java.lang.reflect.InvocationHandler() {
                    @Override public Object invoke(Object proxy, java.lang.reflect.Method m, Object[] a) {
                        if ("onUnityPlayerUnloaded".equals(m.getName())) moveTaskToBack(true);
                        return null;
                    }
                });
            return c.getConstructor(android.content.Context.class, events).newInstance(this, listener);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw new RuntimeException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    /** Calls a method of Unity 2023's player. */
    private Object call23(String name, Class<?>[] types, Object... args) {
        try {
            return player23.getClass().getMethod(name, types).invoke(player23, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw new RuntimeException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    /** Unity 2023: onTrimMemory(MemoryUsage.<level>). */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private void trim23(String level) {
        try {
            Class e = Class.forName("com.unity3d.player.UnityPlayerForActivityOrService$MemoryUsage");
            call23("onTrimMemory", new Class<?>[] { e }, Enum.valueOf(e, level));
        } catch (ClassNotFoundException ignored) { }
    }

    /**
     * "data=<zip>|<zip>...": Unity 5's player reads assets/bin/Data from these archives instead of from the APK, for
     * games too big for an APK (Ori's data is 9 GB). They are uncompressed zips, each under 4 GB, holding
     * assets/bin/Data/... the way an APK expansion (.obb) file does. The player looks files up in every archive it
     * has been given (the APK first, from its constructor) and takes its data path from the last one. A plain folder
     * does not work: Mono then can't open its assemblies.
     */
    private void addArchive(String path) {
        try {
            java.lang.reflect.Method m = UnityPlayer.class.getDeclaredMethod("nativeFile", String.class);
            m.setAccessible(true);
            m.invoke(player, path);
        } catch (ReflectiveOperationException e) {
            android.util.Log.w("PortHub", "could not give Unity the archive " + path, e);
        }
    }

    /**
     * "fmod=on": the game is a Windows build run through PortHub's IL2CPP loader and uses FMOD. FMOD's arm64 libraries
     * (in this APK, or in files/fmod) are loaded here, from Java, so their JNI_OnLoad finds org.fmod; the loader then
     * hands the game's FMOD calls to them. Without them the loader answers FMOD calls silently.
     */
    private void loadFmod() {
        try {
            File d = new File(getFilesDir(), "fmod");
            File core = new File(d, "libfmod.so"), studio = new File(d, "libfmodstudio.so");
            org.fmod.FMOD.init(this);
            if (core.isFile() && studio.isFile()) { System.load(core.getAbsolutePath()); System.load(studio.getAbsolutePath()); }
            else { System.loadLibrary("fmod"); System.loadLibrary("fmodstudio"); }
        } catch (Throwable t) {
            android.util.Log.w("PortHub", "FMOD not loaded: the game runs without sound", t);
        }
    }

    /** Unity 5's constructor takes a ContextWrapper; later players take a Context. */
    private UnityPlayer newPlayer() {
        try {
            try { return UnityPlayer.class.getConstructor(android.content.Context.class).newInstance(this); }
            catch (NoSuchMethodException e) { return UnityPlayer.class.getConstructor(android.content.ContextWrapper.class).newInstance(this); }
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw new RuntimeException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    /** A value PortHub wrote into assets/porthub.properties ("saves=<path>", "args=<Unity options>"), or null. */
    /**
     * "prefs=KEY=int;KEY=int": PlayerPrefs defaults PortHub picked for this device, written before Unity reads them and
     * only for keys the game hasn't saved yet, so the player's own choices win. Unity keeps Android PlayerPrefs in the
     * shared preferences "<package>.v2.playerprefs", with URL-encoded keys.
     */
    private void seedPlayerPrefs(String prefs) {
        if (prefs == null || prefs.isEmpty()) return;
        android.content.SharedPreferences sp = getSharedPreferences(getPackageName() + ".v2.playerprefs", MODE_PRIVATE);
        android.content.SharedPreferences.Editor ed = sp.edit();
        boolean changed = false;
        for (String kv : prefs.split(";")) {
            int eq = kv.indexOf('=');
            if (eq <= 0) continue;
            String key = android.net.Uri.encode(kv.substring(0, eq).trim());
            if (sp.contains(key)) continue;
            try { ed.putInt(key, Integer.parseInt(kv.substring(eq + 1).trim())); changed = true; } catch (NumberFormatException ignored) { }
        }
        if (changed) ed.commit();
    }

    private String property(String key) {
        try (InputStream in = getAssets().open("porthub.properties");
             BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
            for (String line; (line = r.readLine()) != null; )
                if (line.startsWith(key + "=")) return line.substring(key.length() + 1).trim();
        } catch (Exception ignored) { }
        return null;
    }

    /**
     * Makes sure the saves folder exists, and moves saves made before saves went to shared storage (in this app's own
     * folder) there, unless it already has some.
     */
    private void prepareSaves(String saves) {
        if (saves == null || saves.isEmpty()) return;
        File dest = new File(saves);
        String[] existing = dest.list();
        boolean empty = existing == null || existing.length == 0;
        dest.mkdirs();
        File old = getExternalFilesDir(null);
        if (!empty || old == null) return;
        File[] files = old.listFiles();
        if (files == null) return;
        for (File f : files) copy(f, new File(dest, f.getName()));
    }

    /**
     * Writes this run's log (the game's, the player's, and a crash report if it crashes) to last-run.log next to the
     * saves folder (Internal storage/PortHub/<game>/last-run.log), so a crash can be looked into without a computer.
     * An app's logcat only shows the app's own lines (with what is still in the buffer from the run before, so a
     * crash shows up on the next start too); the file is replaced on each start.
     */
    private void keepLog(String saves) {
        if (saves == null || saves.isEmpty()) return;
        final File log = new File(new File(saves).getParentFile(), "last-run.log");
        Thread t = new Thread(() -> {
            try {
                Process p = new ProcessBuilder("logcat", "-v", "time", "-b", "main", "-b", "system", "-b", "crash")
                    .redirectErrorStream(true).start();
                try (InputStream in = p.getInputStream(); OutputStream out = new FileOutputStream(log)) {
                    byte[] buf = new byte[8192];
                    for (int n; (n = in.read(buf)) > 0; ) { out.write(buf, 0, n); out.flush(); }
                }
            } catch (Exception ignored) { }
        }, "porthub-log");
        t.setDaemon(true);
        t.start();
    }

    private static void copy(File from, File to) {
        if (from.isDirectory()) {
            to.mkdirs();
            File[] kids = from.listFiles();
            if (kids != null) for (File k : kids) copy(k, new File(to, k.getName()));
            return;
        }
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        } catch (Exception ignored) { }
    }

    @Override protected void onDestroy() {
        if (current == this) current = null;
        if (touch != null) touch.destroy();
        if (player23 != null) call23("destroy", new Class<?>[0]);
        else if (player != null) { if (modern) player.destroy(); else player.quit(); }
        super.onDestroy();
    }
    /** A minute on screen: past the logos and the first loading, where a broken build would have crashed. */
    private static final long RAN_AFTER_MS = 60_000;
    private final Runnable ran = () -> Starts.ran(this);
    /** Long enough for the engine, its graphics and the game's first scene; a crash later isn't a failed start. */
    private static final long STARTED_AFTER_MS = 20_000;
    private final Runnable started = () -> Starts.ok(this);

    @Override protected void onPause() {
        if (touch != null) touch.pause();
        super.onPause(); resumed = false;
        getWindow().getDecorView().removeCallbacks(ran);
        getWindow().getDecorView().removeCallbacks(started);
        if (player != null || player23 != null) Starts.ok(this);
        if (player23 != null) call23("pause", new Class<?>[0]); else if (player != null) player.pause();
    }
    @Override protected void onResume() {
        super.onResume(); resumed = true;
        if (touch != null) touch.resume();
        if (preferredFrameRate >= 0f) {
            final float hz = preferredFrameRate;
            getWindow().getDecorView().postDelayed(() -> applyPreferredFrameRate(hz), 500);
        }
        if (player != null || player23 != null) {
            getWindow().getDecorView().postDelayed(ran, RAN_AFTER_MS);
            getWindow().getDecorView().postDelayed(started, STARTED_AFTER_MS);
        }
        if (player23 != null) call23("resume", new Class<?>[0]); else if (player != null) player.resume();
    }
    @Override protected void onStart() { super.onStart(); if (player != null && !modern && !legacy5) player.start(); }
    @Override protected void onStop() { super.onStop(); if (player != null && !modern && !legacy5) player.stop(); }
    @Override public void onLowMemory() {
        super.onLowMemory();
        if (player23 != null) trim23("Critical"); else if (player != null && !legacy5) player.lowMemory();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (player23 != null) {
            if (level == TRIM_MEMORY_RUNNING_MODERATE) trim23("Medium");
            else if (level == TRIM_MEMORY_RUNNING_LOW) trim23("High");
            else if (level == TRIM_MEMORY_RUNNING_CRITICAL) trim23("Critical");
        } else if (level == TRIM_MEMORY_RUNNING_CRITICAL && player != null && !legacy5) player.lowMemory();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (player23 != null) call23("configurationChanged", new Class<?>[] { Configuration.class }, c);
        else if (player != null) player.configurationChanged(c);
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && touch != null) touch.show();
        if (player23 != null) call23("windowFocusChanged", new Class<?>[] { boolean.class }, focus);
        else if (player != null) player.windowFocusChanged(focus);
    }

    private boolean inject(InputEvent e) {
        if (player23 != null) return (Boolean) call23("injectEvent", new Class<?>[] { InputEvent.class }, e);
        return player != null && player.injectEvent(e);
    }

    /** "padFallback=off": drop the keys Android makes from gamepad buttons the player didn't take (Start → Enter). */
    private Boolean noPadFallback;

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if ((e.getFlags() & KeyEvent.FLAG_FALLBACK) != 0 && (e.getSource() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) {
            if (noPadFallback == null) noPadFallback = "off".equals(property("padFallback"));
            if (noPadFallback) return true;
        }
        if (e.getAction() == KeyEvent.ACTION_MULTIPLE) return inject(e);
        return super.dispatchKeyEvent(e);
    }
    // Unity 2023: events go to the player's frame layout
    @Override public boolean onKeyUp(int code, KeyEvent e) { return player23 != null ? view.onKeyUp(code, e) : modern ? player != null && player.onKeyUp(code, e) : inject(e); }
    @Override public boolean onKeyDown(int code, KeyEvent e) { return player23 != null ? view.onKeyDown(code, e) : modern ? player != null && player.onKeyDown(code, e) : inject(e); }
    @Override public boolean onTouchEvent(MotionEvent e) { return player23 != null ? view.onTouchEvent(e) : modern ? player != null && player.onTouchEvent(e) : inject(e); }
    /**
     * "hatDpad=on": pads whose D-pad reports a hat axis (the Retroid's) also send D-pad key presses. Unity's Android
     * gamepad state carries the D-pad as key codes, which is what the IL2CPP loader's gamepad layout reads.
     */
    private Boolean hatDpad;
    private int hatX, hatY;
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (hatDpad == null) hatDpad = "on".equals(property("hatDpad"));
        if (hatDpad && (e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK && e.getAction() == MotionEvent.ACTION_MOVE) {
            int x = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X)), y = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y));
            if (x != hatX) { hatKey(e, hatX, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, x); hatX = x; }
            if (y != hatY) { hatKey(e, hatY, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, y); hatY = y; }
        }
        return super.dispatchGenericMotionEvent(e);
    }
    private void hatKey(MotionEvent e, int old, int neg, int pos, int now) {
        long t = e.getEventTime();
        if (old != 0) dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, old < 0 ? neg : pos, 0, 0, e.getDeviceId(), 0, 0, InputDevice.SOURCE_GAMEPAD));
        if (now != 0) dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, now < 0 ? neg : pos, 0, 0, e.getDeviceId(), 0, 0, InputDevice.SOURCE_GAMEPAD));
    }
    @Override public boolean onGenericMotionEvent(MotionEvent e) { return player23 != null ? view.onGenericMotionEvent(e) : modern ? player != null && player.onGenericMotionEvent(e) : inject(e); }

    // ---------------------------------------------------------------- PortHub's touch gamepad

    /** Bit in PortHub's touch layout -> Android controller key code. */
    private static final int[] PAD_KEYS = {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_BUTTON_START,
        KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
    };

    private void onPad(int b, float[] a) {
        if (touchSuspended) return;
        sendPad(b, a);
    }

    private void sendPad(int b, float[] a) {
        b &= 0x7fff;
        int now = (int) SystemClock.uptimeMillis();
        if (padDownTime == 0) padDownTime = now;
        int changed = b ^ padButtons;
        for (int i = 0; i < PAD_KEYS.length; i++) if ((changed & (1 << i)) != 0) {
            injectPadKey(PAD_KEYS[i], (b & (1 << i)) != 0, now);
        }
        padButtons = b;
        for (int i = 0; i < 6; i++) padAxes[i] = Float.isFinite(a[i]) ? Math.max(i < 4 ? -1f : 0f, Math.min(1f, a[i])) : 0f;
        MotionEvent.PointerProperties[] props = { new MotionEvent.PointerProperties() };
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_UNKNOWN;
        MotionEvent.PointerCoords[] coords = { new MotionEvent.PointerCoords() };
        coords[0].clear();
        coords[0].setAxisValue(MotionEvent.AXIS_X, padAxes[0]);
        coords[0].setAxisValue(MotionEvent.AXIS_Y, padAxes[1]);
        coords[0].setAxisValue(MotionEvent.AXIS_Z, padAxes[2]);
        coords[0].setAxisValue(MotionEvent.AXIS_RZ, padAxes[3]);
        float hatX = (b & (1 << 14)) != 0 ? 1f : (b & (1 << 13)) != 0 ? -1f : 0f;
        float hatY = (b & (1 << 12)) != 0 ? 1f : (b & (1 << 11)) != 0 ? -1f : 0f;
        coords[0].setAxisValue(MotionEvent.AXIS_HAT_X, hatX);
        coords[0].setAxisValue(MotionEvent.AXIS_HAT_Y, hatY);
        coords[0].setAxisValue(MotionEvent.AXIS_LTRIGGER, padAxes[4]);
        coords[0].setAxisValue(MotionEvent.AXIS_RTRIGGER, padAxes[5]);
        coords[0].setAxisValue(MotionEvent.AXIS_GAS, padAxes[5]);
        coords[0].setAxisValue(MotionEvent.AXIS_BRAKE, padAxes[4]);
        MotionEvent e = MotionEvent.obtain(padDownTime, now, MotionEvent.ACTION_MOVE, 1, props, coords,
            0, 0, 1f, 1f, VIRTUAL_PAD, 0, PAD_SOURCE, 0);
        injectGenericMotion(e);
        e.recycle();
        if (b == 0 && padAxes[0] == 0 && padAxes[1] == 0 && padAxes[2] == 0 && padAxes[3] == 0 && padAxes[4] == 0 && padAxes[5] == 0) padDownTime = 0;
    }

    private void injectPadKey(int code, boolean down, long now) {
        if (player == null && player23 == null) return;
        KeyEvent e = new KeyEvent(now, now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, code, 0, 0,
            VIRTUAL_PAD, 0, 0, InputDevice.SOURCE_GAMEPAD);
        if (player23 != null) { if (down) view.onKeyDown(code, e); else view.onKeyUp(code, e); }
        else if (modern) { if (down) player.onKeyDown(code, e); else player.onKeyUp(code, e); }
        else inject(e);
    }

    private void injectGenericMotion(MotionEvent e) {
        if (player23 != null) view.onGenericMotionEvent(e);
        else if (modern) { if (player != null) player.onGenericMotionEvent(e); }
        else inject(e);
    }

    private void onTouch(float x, float y, boolean down) {
        if (touchSuspended || (player == null && player23 == null)) return;
        long now = SystemClock.uptimeMillis();
        if (down) {
            if (!touchDown) {
                touchDown = true;
                touchDownTime = now;
                touchX = x; touchY = y;
                sendTouch(MotionEvent.ACTION_DOWN, x, y, now);
            } else {
                touchX = x; touchY = y;
                sendTouch(MotionEvent.ACTION_MOVE, x, y, now);
            }
        } else if (touchDown) {
            touchDown = false;
            sendTouch(MotionEvent.ACTION_UP, touchX, touchY, now);
        }
    }

    private void sendTouch(int action, float x, float y, long now) {
        MotionEvent e = MotionEvent.obtain(touchDownTime, now, action, x, y, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        if (player23 != null) view.onTouchEvent(e);
        else if (modern) { if (player != null) player.onTouchEvent(e); }
        else inject(e);
        e.recycle();
    }

    private void onSuspend(boolean on) {
        if (on == touchSuspended) return;
        touchSuspended = on;
        if (on) {
            sendPad(0, new float[6]);
            if (touchDown) { touchDown = false; sendTouch(MotionEvent.ACTION_UP, touchX, touchY, SystemClock.uptimeMillis()); }
            padButtons = 0;
            java.util.Arrays.fill(padAxes, 0f);
        }
    }
}
