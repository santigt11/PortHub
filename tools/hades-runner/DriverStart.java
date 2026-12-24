package dev.porthub.hadesprobe;

import android.content.Context;
import android.system.Os;

import dev.porthub.bridge.Starts;

/**
 * Sets up the graphics driver and start tracking once per app process, before the native runner loads Vulkan.
 * Both SetupActivity and GameActivity call it: SetupActivity tests the driver first, and GameActivity reuses the
 * same state in the app's main process.
 */
final class DriverStart {
    private static boolean prepared;

    private DriverStart() { }

    static synchronized void prepare(Context c) {
        if (prepared) return;
        prepared = true;
        Starts start = Starts.begin(c);
        try {
            // Un driver Vulkan personalizado puede usar TMPDIR para su caché de shaders en disco;
            // apuntarlo a la caché privada de la app (si no, cae a /data/data/<pkg>/cache).
            Os.setenv("TMPDIR", c.getCacheDir().getAbsolutePath(), true);
            Os.setenv("PORTHUB_STARTING", Starts.startingFile(c), true);
            Os.setenv("PORTHUB_DRIVER_USED", Starts.usedFile(c), true);
            Os.setenv("PORTHUB_DRIVER_STATUS", Starts.statusFile(c), true);
            // Hades instalado con paquetes BC3: ocultar BC7 aunque el driver lo anuncie (algunos lo emulan).
            if ("on".equals(dev.porthub.bridge.BridgeProvider.property(c, "bc3"))) {
                Os.setenv("PORTHUB_HADES_BC3", "1", true);
            }
            if (start.driverDir != null) {
                Os.setenv("PORTHUB_DRIVER_DIR", start.driverDir + "/", true);
                Os.setenv("PORTHUB_DRIVER_LIB", start.driverLibrary, true);
                Os.setenv("PORTHUB_DRIVER_HOOKS", c.getApplicationInfo().nativeLibraryDir, true);
            } else {
                Os.setenv("PORTHUB_DRIVER_DIR", "", true);
                Os.setenv("PORTHUB_DRIVER_LIB", "", true);
                Os.setenv("PORTHUB_DRIVER_HOOKS", "", true);
            }
        } catch (Exception ignored) { }
    }
}
