package dev.porthub.bridge;

import android.Manifest;
import android.app.ActivityManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import dev.porthub.touch.TouchSettings;
import dev.porthub.touch.TouchStore;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Tells PortHub how this game is doing (see PortBridge in the app for the protocol). It runs in a process of its own, so
 * asking never loads the game. It only answers the app named in porthub.properties ("host", "hostCert": the PortHub that
 * built this app), and the only files it opens for them are the saves in the folder that PortHub named there ("syncSaves"),
 * while the game is closed. All it keeps from them besides are the numbers in SETTINGS and, if this game can use them, touch
 * layouts and a graphics driver the player chose. Shared by the Unity and macOS runners' templates.
 */
public final class BridgeProvider extends ContentProvider {
    private static final int PROTOCOL = 1;
    /** Numbers PortHub may set: the height the game renders at and its frame rate limit. 0, or out of range: the game decides. */
    public static final String[] SETTINGS = { "height", "fps" };
    private static final int[] LOWEST = { 360, 20 }, HIGHEST = { 4320, 240 };

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        checkCaller();
        Bundle out = new Bundle();
        if ("capabilities".equals(method)) {
            out.putInt("protocol", PROTOCOL);
            List<String> methods = new ArrayList<>(java.util.Arrays.asList("status", "running", "configure", "safe", "diagnostics"));
            if ("on".equals(property("drivers"))) methods.add("driver");
            if ("on".equals(property("touch"))) methods.add("touch");
            if (canReachSaves(getContext())) methods.add("saves");
            if (SteamAnswer.needed(getContext()) != 0) methods.add("steam");
            out.putStringArray("methods", methods.toArray(new String[0]));
            // The ones this game was patched for.
            String known = property("settings");
            out.putStringArray("settings", known == null || known.isEmpty() ? new String[0] : known.split(","));
        } else if ("status".equals(method)) {
            Context c = getContext();
            out.putBoolean("running", running(c));
            out.putBoolean("storage", storage(c));
            out.putBoolean("ran", Starts.file(c, Starts.RAN).exists());
            // When the last start that ended in a crash began. Not while it's open: it may still be starting.
            if (!running(c)) out.putLong("failedAt", Starts.file(c, Starts.STARTING).lastModified());
            String[] driver = Starts.driver(c);
            out.putString("driver", driver == null ? "" : driver[0]);
            out.putBoolean("driverFailed", driver != null && (driver[0].equals(Starts.line(c, Starts.DRIVER_FAILED, 0))
                || driver[0].equals(Starts.line(c, Starts.STARTING, 0)) && !running(c)
                    && !Starts.endedWithoutCrash(c, Starts.file(c, Starts.STARTING).lastModified())));
            // What the game said it drew with the last time. Empty: it didn't.
            out.putString("driverUsed", Starts.line(c, Starts.DRIVER_USED, 0));
            // El driver elegido no se pudo cargar y el proxy cayó al de Android: motivo, si lo hubo.
            out.putString("driverError", Starts.driverError(c, driver));
        } else if ("diagnostics".equals(method)) {
            Runs.answer(getContext(), out);
        } else if ("safe".equals(method)) {
            // The next start, if it comes soon, leaves out the settings and the driver.
            Starts.write(getContext(), Starts.SAFE, "1");
            out.putBoolean("safe", true);
        } else if ("steam".equals(method)) {
            SteamAnswer.keep(getContext(), extras == null ? 0 : extras.getInt("app"), extras != null && extras.getBoolean("owned"));
            out.putBoolean("kept", true);
        } else if ("driver".equals(method) && "on".equals(property("drivers"))) {
            out.putString("driver", keepDriver(getContext(), extras));
        } else if ("touch".equals(method) && "on".equals(property("touch"))) {
            // Layouts are only numbers and names: TouchSettings takes nothing else.
            String json = extras == null ? null : extras.getString("settings");
            if (json != null && !TouchStore.save(getContext(), TouchSettings.fromJson(json))) throw new IllegalStateException("Can't keep the layouts");
            TouchSettings kept = TouchStore.load(getContext());
            out.putString("settings", kept == null ? "" : kept.toJson());
        } else if ("configure".equals(method)) {
            // All of them are replaced at once. They count from the game's next start.
            for (int i = 0; i < SETTINGS.length; i++) {
                int v = extras == null ? 0 : extras.getInt(SETTINGS[i], 0);
                Starts.write(getContext(), "porthub_" + SETTINGS[i], Integer.toString(v >= LOWEST[i] && v <= HIGHEST[i] ? v : 0));
                out.putInt(SETTINGS[i], setting(getContext(), SETTINGS[i]));
            }
        } else if ("saves".equals(method) || "exportSaves".equals(method) || "importSaves".equals(method)) {
            try { saves(getContext(), method, extras, out); }
            // The one kind that reaches PortHub with its message.
            catch (java.io.IOException e) { throw new IllegalStateException(e.getMessage() == null ? "The saves can't be reached" : e.getMessage()); }
        } else throw new IllegalArgumentException("Unknown method");
        return out;
    }

    /** Android checks that the package name belongs to the caller; the certificate rules out another app with that name. */
    private void checkCaller() {
        String host = property("host"), cert = property("hostCert");
        if (host == null || cert == null || !host.equals(getCallingPackage())) throw new SecurityException("Not this game's PortHub");
        long token = Binder.clearCallingIdentity();
        try {
            PackageManager pm = getContext().getPackageManager();
            Signature[] signers;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo info = pm.getPackageInfo(host, PackageManager.GET_SIGNING_CERTIFICATES);
                signers = info.signingInfo.getApkContentsSigners();
            } else signers = pm.getPackageInfo(host, PackageManager.GET_SIGNATURES).signatures;
            for (Signature s : signers) {
                if (cert.equals(hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray())))) return;
            }
        } catch (Exception ignored) {
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        throw new SecurityException("Not this game's PortHub");
    }

    /** Android lists an app's own processes to it. The game's has the app's plain name; this one ends in ":bridge". */
    private static boolean running(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> all = am.getRunningAppProcesses();
        if (all != null) for (ActivityManager.RunningAppProcessInfo p : all) if (c.getPackageName().equals(p.processName)) return open(p.importance, activities(am));
        return false;
    }

    /** Some devices (Qualcomm's) start an empty process for apps that are used often. A game that's open has an activity, or its process isn't cached. */
    static boolean open(int importance, int activities) {
        return importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED || activities != 0;
    }

    /** How many activities the app has open; -1 when Android doesn't say. */
    private static int activities(ActivityManager am) {
        if (Build.VERSION.SDK_INT < 23) return -1;
        try {
            int n = 0;
            for (ActivityManager.AppTask t : am.getAppTasks()) n += t.getTaskInfo().numActivities;
            return n;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** A setting as last kept, or 0. */
    public static int setting(Context c, String name) {
        try { return Integer.parseInt(Starts.line(c, "porthub_" + name, 0)); } catch (NumberFormatException e) { return 0; }
    }

    private static boolean storage(Context c) {
        return c.checkPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE, android.os.Process.myPid(), android.os.Process.myUid())
            == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean canReachSaves(Context c) {
        String root = property(c, "syncSaves");
        // Its own storage needs no permission.
        return root != null && !root.isEmpty() && (storage(c) || root.startsWith(c.getDataDir().getPath() + "/"));
    }

    /**
     * "saves": every file's name, size and time, and which folder it is (the SHA-256 of its path). "exportSaves" writes "names" to
     * "files". "importSaves" puts "files" in place as "names": see SaveStore.replace for the rest. All refuse while the game is open.
     */
    private static void saves(Context c, String method, Bundle extras, Bundle out) throws java.io.IOException {
        ArrayList<ParcelFileDescriptor> files = extras == null ? null : extras.getParcelableArrayList("files");
        try {
            SaveStore store = Starts.saves(c);
            if (store == null) throw new java.io.IOException("This game has no saves to sync");
            closed(c);
            if ("saves".equals(method)) {
                java.util.Map<String, File> found = store.list();
                if (found == null) return; // PortHub gets no names, and reads the folder itself if it can
                String[] names = found.keySet().toArray(new String[0]);
                long[] sizes = new long[names.length], times = new long[names.length];
                for (int i = 0; i < names.length; i++) { File f = found.get(names[i]); sizes[i] = f.length(); times[i] = f.lastModified(); }
                out.putStringArray("names", names);
                out.putLongArray("sizes", sizes);
                out.putLongArray("times", times);
                try { out.putString("folder", hex(MessageDigest.getInstance("SHA-256").digest(property(c, "syncSaves").getBytes(StandardCharsets.UTF_8)))); }
                catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
                return;
            }
            String[] names = extras == null ? null : extras.getStringArray("names");
            if (names == null || files == null || names.length != files.size() || names.length > SaveStore.MOST_FILES) throw new java.io.IOException("Not a set of saves");
            if ("exportSaves".equals(method)) {
                List<java.io.OutputStream> to = new ArrayList<>();
                for (ParcelFileDescriptor f : files) to.add(new FileOutputStream(f.getFileDescriptor()));
                store.read(names, to);
            } else {
                String[] hashes = extras.getStringArray("hashes"), was = extras.getStringArray("was");
                long[] times = extras.getLongArray("times");
                if (hashes == null || was == null || times == null) throw new java.io.IOException("Not a set of saves");
                List<InputStream> from = new ArrayList<>();
                for (ParcelFileDescriptor f : files) from.add(new java.io.FileInputStream(f.getFileDescriptor()));
                store.replace(names, from, hashes, times, was, () -> closed(c));
            }
            out.putInt("count", names.length);
        } finally {
            if (files != null) for (ParcelFileDescriptor f : files) try { f.close(); } catch (java.io.IOException ignored) { }
        }
    }

    private static void closed(Context c) throws java.io.IOException {
        if (running(c)) throw new java.io.IOException("Quit the game first");
    }

    private static final int MOST_FILES = 32;
    private static final long MOST_BYTES = 256L << 20;

    /**
     * Replaces the game's graphics driver with the one in [extras]: "id", "library", and its files as "names", "hashes"
     * (SHA-256) and "files" (open for reading). Without an id the game goes back to Android's driver. Returns the id kept.
     */
    private static synchronized String keepDriver(Context c, Bundle extras) {
        String id = extras == null ? null : extras.getString("id");
        File all = Starts.folder(c, "x").getParentFile();
        if (id == null || id.isEmpty()) {
            Starts.file(c, Starts.DRIVER).delete();
            delete(all);
        } else {
            String library = extras.getString("library", "");
            String[] names = extras.getStringArray("names"), hashes = extras.getStringArray("hashes");
            ArrayList<ParcelFileDescriptor> files = extras.getParcelableArrayList("files");
            if (!id.matches("[0-9a-f]{64}") || names == null || hashes == null || files == null || names.length == 0 || names.length > MOST_FILES
                || names.length != hashes.length || names.length != files.size() || !java.util.Arrays.asList(names).contains(library))
                throw new IllegalArgumentException("Not a driver");
            File to = Starts.folder(c, id), part = new File(all, "part");
            delete(part);
            part.mkdirs();
            try {
                long left = MOST_BYTES;
                for (int i = 0; i < names.length; i++) {
                    if (!names[i].matches("[A-Za-z0-9_][A-Za-z0-9._+@-]{0,100}\\.so")) throw new IllegalArgumentException("Not a driver file");
                    File f = new File(part, names[i]);
                    MessageDigest sha = MessageDigest.getInstance("SHA-256");
                    try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(files.get(i)); FileOutputStream out = new FileOutputStream(f)) {
                        byte[] buf = new byte[1 << 16];
                        for (int n; (n = in.read(buf)) > 0; ) {
                            if ((left -= n) < 0) throw new IllegalArgumentException("Too big for a driver");
                            sha.update(buf, 0, n);
                            out.write(buf, 0, n);
                        }
                    }
                    if (!hashes[i].equals(hex(sha.digest()))) throw new IllegalArgumentException("The driver arrived damaged");
                    f.setReadOnly();
                }
                Starts.file(c, Starts.DRIVER).delete();
                delete(to);
                if (!part.renameTo(to)) throw new IllegalStateException("Can't keep the driver");
            } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException("Can't keep the driver", e);
            } finally {
                delete(part);
            }
            Starts.write(c, Starts.DRIVER, id + "\n" + library);
            File[] old = all.listFiles();
            if (old != null) for (File f : old) if (!f.equals(to)) delete(f);
        }
        // The player's new choice gets a fresh start.
        Starts.file(c, Starts.DRIVER_FAILED).delete();
        Starts.file(c, Starts.DRIVER_STATUS).delete();
        Starts.file(c, Starts.STARTING).delete();
        String[] kept = Starts.driver(c);
        return kept == null ? "" : kept[0];
    }

    private static void delete(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) delete(k);
        f.delete();
    }

    private static String hex(byte[] bytes) {
        StringBuilder hex = new StringBuilder();
        for (byte b : bytes) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    private String property(String key) { return property(getContext(), key); }

    /** A line of the porthub.properties PortHub put into this app, or null. */
    public static String property(Context c, String key) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("porthub.properties"), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; )
                if (line.startsWith(key + "=")) return line.substring(key.length() + 1).trim();
        } catch (java.io.IOException ignored) { }
        return null;
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
}
