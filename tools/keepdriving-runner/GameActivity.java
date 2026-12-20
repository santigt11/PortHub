package dev.porthub.kdprobe;

import android.app.NativeActivity;
import android.os.Bundle;
import android.system.Os;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

public final class GameActivity extends NativeActivity {
    static {
        System.loadLibrary("kdvkloader");
    }
    private static native boolean preloadVulkan(String path);
    private static android.content.res.AssetManager assets;

    private static void extract(String asset, File dest) throws java.io.IOException {
        dest.getParentFile().mkdirs();
        try (InputStream in = assets.open(asset)) {
            Files.copy(in, dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Override protected void onCreate(Bundle state) {
        assets = getAssets();
        File dir = getFilesDir();
        File dxvk = new File(dir, "dxvk");
        File driver = new File(dir, "driver");
        // Driver selection (generic):
        // 1. If PortHub/launcher already set PORTHUB_DRIVER_DIR + PORTHUB_DRIVER_LIB
        //    in the environment, honor that selection (any AdrenoTools package:
        //    RADV Xclipse, Turnip, etc.) and don't touch it.
        // 2. Otherwise use a bundled assets/driver package (meta.json +
        //    libraryName) only when it matches this GPU; else fall back to the
        //    Android system Vulkan driver (libvulkan.so shim handles that when
        //    the PORTHUB_DRIVER_* vars are empty).
        String extDir = null, extLib = null, extHooks = null;
        try {
            extDir = Os.getenv("PORTHUB_DRIVER_DIR");
            extLib = Os.getenv("PORTHUB_DRIVER_LIB");
            extHooks = Os.getenv("PORTHUB_DRIVER_HOOKS");
        } catch (Exception ignored) { }
        boolean useCustomDriver = false;
        String driverLib = "";
        String driverHooks = "";
        if (extDir != null && !extDir.isEmpty() && extLib != null && !extLib.isEmpty()) {
            useCustomDriver = true;
            driverLib = extLib;
            driverHooks = (extHooks != null && !extHooks.isEmpty()) ? extHooks : getApplicationInfo().nativeLibraryDir;
        } else {
            String gpuModel = "";
            try {
                File gm = new File("/sys/kernel/gpu/gpu_model");
                if (gm.canRead()) gpuModel = new String(Files.readAllBytes(gm.toPath())).trim();
            } catch (Exception ignored) { }
            String pkgName = "", libName = "vulkan.radeon.so";
            boolean havePkg = false;
            try {
                extract("driver/meta.json", new File(driver, "meta.json"));
                String meta = new String(Files.readAllBytes(new File(driver, "meta.json").toPath())).trim();
                org.json.JSONObject jo = new org.json.JSONObject(meta);
                pkgName = jo.optString("name", "").toLowerCase();
                libName = jo.optString("libraryName", "vulkan.radeon.so");
                if (!libName.isEmpty()) {
                    extract("driver/" + libName, new File(driver, libName));
                    havePkg = true;
                }
            } catch (Exception ex) {
                android.util.Log.i("KdVk", "no bundled custom Vulkan driver; using system driver");
            }
            if (havePkg) {
                String gm = gpuModel.toLowerCase();
                boolean matches = false;
                if (pkgName.contains("xclipse")) matches = gm.contains("xclipse");
                else if (pkgName.contains("turnip") || pkgName.contains("adreno") || pkgName.contains("freedreno"))
                    matches = gm.contains("adreno") || gm.isEmpty();
                else matches = gm.isEmpty(); // unknown package + unknown GPU: try it; known different GPU: skip
                if (matches) {
                    useCustomDriver = true;
                    driverLib = libName;
                    driverHooks = getApplicationInfo().nativeLibraryDir;
                }
            }
        }
        try {
            for (String name : new String[] {"dxgi.dll", "d3d11.dll"})
                extract("dxvk/" + name, new File(dxvk, name));
            extract("stub-x64", new File(dir, "stub-x64"));
            new File(dir, "stub-x64").setExecutable(true, true);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("Cannot prepare runtime files", ex);
        }
        File external = getExternalFilesDir(null);
        if (external != null) new File(external, "game").mkdirs();

        // libvulkan.so (our AdrenoTools forwarding shim) reads these.
        try {
            Os.setenv("PORTHUB_DRIVER_STATUS", new File(dir, "driver-status.txt").getAbsolutePath(), false);
            if (useCustomDriver) {
                if (extDir != null && !extDir.isEmpty() && extLib != null && !extLib.isEmpty()) {
                    // keep the externally supplied dir/lib untouched
                } else {
                    Os.setenv("PORTHUB_DRIVER_DIR", driver.getAbsolutePath(), false);
                    Os.setenv("PORTHUB_DRIVER_LIB", driverLib, false);
                }
                Os.setenv("PORTHUB_DRIVER_HOOKS", driverHooks, false);
            } else {
                Os.setenv("PORTHUB_DRIVER_DIR", "", false);
                Os.setenv("PORTHUB_DRIVER_LIB", "", false);
                Os.setenv("PORTHUB_DRIVER_HOOKS", "", false);
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot set Vulkan environment", ex);
        }
        // Tell the native side a gamepad is attached even before its first event,
        // so GameMaker's XInput polling sees it from the start.
        try {
            boolean pad = false;
            for (int id : android.view.InputDevice.getDeviceIds()) {
                android.view.InputDevice d = android.view.InputDevice.getDevice(id);
                if (d != null && (d.getSources() & android.view.InputDevice.SOURCE_GAMEPAD)
                        == android.view.InputDevice.SOURCE_GAMEPAD) pad = true;
            }
            if (pad) Os.setenv("KD_GAMEPAD_PRESENT", "1", false);
        } catch (Exception ignored) { }
        // Load our libvulkan.so first so libkdprobe.so's DT_NEEDED resolves
        // to the shim instead of Android's already loaded system libvulkan.
        boolean ok = preloadVulkan(getApplicationInfo().nativeLibraryDir + "/libvulkan.so");
        android.util.Log.i("KdVk", "preloadVulkan=" + ok);
        super.onCreate(state);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        android.view.View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
            | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }
}
