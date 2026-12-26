package dev.porthub.bridge;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Keeps track of how the game starts, and what it starts with. A file is written just before the engine starts and
 * removed once the game has drawn for a while or the player leaves it. If it's still there when the game isn't open, the
 * last start ended in a crash. A graphics driver that was in use then isn't used again until PortHub sets one anew, so
 * the game also recovers when it's started from the home screen.
 */
public final class Starts {
    static final String STARTING = "porthub_starting", SAFE = "porthub_safe", RAN = "porthub_ran",
        DRIVER = "porthub_driver", DRIVER_FAILED = "porthub_driver_failed", DRIVER_USED = "porthub_driver_used",
        DRIVER_STATUS = "porthub_driver_status";
    /** A safe start PortHub asked for and that never came isn't kept for some later day. */
    private static final long SAFE_FOR_MS = 120_000;

    /** This start leaves out the player's settings and driver. */
    public final boolean safe;
    /** The folder and file name of the graphics driver to load, or null for Android's own. */
    public final String driverDir, driverLibrary;

    private Starts(boolean safe, String dir, String library) { this.safe = safe; driverDir = dir; driverLibrary = library; }

    /** Call once, right before the engine starts. */
    public static Starts begin(Context c) {
        // Before the game reads its saves.
        try { SaveStore saves = saves(c); if (saves != null) saves.recover(); } catch (java.io.IOException | RuntimeException e) { android.util.Log.e("PortHub", "saves", e); }
        File asked = file(c, SAFE);
        long age = System.currentTimeMillis() - asked.lastModified();
        boolean safe = asked.exists() && age >= 0 && age < SAFE_FOR_MS;
        asked.delete();
        String[] driver = driver(c);
        if (driver != null && driver[0].equals(line(c, STARTING, 0)) && !endedWithoutCrash(c, file(c, STARTING).lastModified()))
            write(c, DRIVER_FAILED, driver[0]);
        // Un driver que el proxy no pudo cargar y del que avisó en el fichero de estado tampoco se reintenta solo:
        // el juego sigue con el Vulkan de Android hasta que el jugador pulse "Try this driver again".
        boolean failed = driver != null && (driver[0].equals(line(c, DRIVER_FAILED, 0))
            || fallbackFailed(c, driver[0], status(c)));
        boolean use = driver != null && !safe && !failed;
        file(c, DRIVER_USED).delete();
        write(c, STARTING, use ? driver[0] : "-");
        StringBuilder with = new StringBuilder(safe ? "safe mode" : "");
        if (!safe) for (String s : BridgeProvider.SETTINGS) {
            int v = BridgeProvider.setting(c, s);
            if (v > 0) with.append(with.length() == 0 ? "" : ", ").append(s).append('=').append(v);
        }
        if (use) with.append(with.length() == 0 ? "" : ", ").append("driver ").append(driver[0], 0, 12);
        Runs.begin(c, with.toString());
        return use ? new Starts(false, folder(c, driver[0]).getPath(), driver[1]) : new Starts(safe, null, null);
    }

    /**
     * Whether the app's main process ended since [since] in a way that wasn't a crash: Android reclaimed it (low memory)
     * or the player swiped the task away. Such an end must not disable a graphics driver that may work fine.
     */
    static boolean endedWithoutCrash(Context c, long since) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            List<ApplicationExitInfo> exits = am.getHistoricalProcessExitReasons(c.getPackageName(), 0, 8);
            boolean found = false;
            for (ApplicationExitInfo e : exits) {
                if (e.getTimestamp() < since || !c.getPackageName().equals(e.getProcessName())) continue;
                found = true;
                int reason = e.getReason();
                if (reason != ApplicationExitInfo.REASON_LOW_MEMORY && reason != ApplicationExitInfo.REASON_USER_REQUESTED) return false;
            }
            return found;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** The game got going, or the player left it. */
    public static void ok(Context c) { file(c, STARTING).delete(); }

    /** It stayed on screen for a minute: the start got going, so a later forced stop is not a crash. */
    public static void ran(Context c) { write(c, RAN, "1"); ok(c); }

    /** Where the engine's own code can do the same as [ok], and say which driver it got. */
    public static String startingFile(Context c) { return file(c, STARTING).getPath(); }
    public static String usedFile(Context c) { return file(c, DRIVER_USED).getPath(); }
    /** Where the Vulkan proxy writes how the requested driver ended (loaded, or why it fell back). */
    public static String statusFile(Context c) { return file(c, DRIVER_STATUS).getPath(); }

    /** Why [driver] wasn't used at the last start, or "" if it was (or nothing is known). */
    static String driverError(Context c, String[] driver) {
        if (driver == null) return "";
        Map<String, String> st = status(c);
        if (!fallbackFailed(c, driver[0], st)) return "";
        return st.getOrDefault("error", "");
    }

    private static boolean fallbackFailed(Context c, String id, Map<String, String> st) {
        String error = st.get("error"), dir = st.get("dir");
        return error != null && !error.isEmpty() && dir != null && folder(c, id).equals(new File(dir));
    }

    private static Map<String, String> status(Context c) {
        Map<String, String> m = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new FileReader(file(c, DRIVER_STATUS)))) {
            for (String s; (s = r.readLine()) != null; ) {
                int eq = s.indexOf('=');
                if (eq > 0) m.put(s.substring(0, eq).trim(), s.substring(eq + 1).trim());
            }
        } catch (java.io.IOException ignored) { }
        return m;
    }

    /** Id and library of the driver PortHub set, if its file is here. */
    static String[] driver(Context c) {
        String id = line(c, DRIVER, 0), library = line(c, DRIVER, 1);
        return id.isEmpty() || !new File(folder(c, id), library).isFile() ? null : new String[] { id, library };
    }

    static File folder(Context c, String id) { return new File(new File(c.getFilesDir(), "porthub_drivers"), id); }
    /** The save folder PortHub may sync ("syncSaves" in porthub.properties), or null. */
    static SaveStore saves(Context c) throws java.io.IOException {
        String root = BridgeProvider.property(c, "syncSaves");
        return root == null || root.isEmpty() ? null : new SaveStore(new File(root), new File(c.getFilesDir(), "porthub_saves"));
    }
    static File file(Context c, String name) { return new File(c.getFilesDir(), name); }

    static String line(Context c, String name, int n) {
        try (BufferedReader r = new BufferedReader(new FileReader(file(c, name)))) {
            for (String s; (s = r.readLine()) != null; ) if (n-- == 0) return s.trim();
        } catch (java.io.IOException ignored) { }
        return "";
    }

    static void write(Context c, String name, String text) {
        try (FileOutputStream out = new FileOutputStream(file(c, name))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (java.io.IOException ignored) { }
    }
}
