package dev.porthub.bridge;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * How the game's last runs went, for a problem report: when it was started and with what, a Java crash, and Android's own
 * record of why it closed. Nothing is sent anywhere: PortHub asks for it (BridgeProvider's "diagnostics"), takes out what's
 * private, and shows the player what's left. Nothing here may stop the game, so every failure is ignored.
 */
final class Runs {
    private static final String RUNS = "porthub_runs", CRASH = "porthub_crash";
    private static final int MOST_RUNS = 5, MOST_EXITS = 16, MOST_CRASH = 12_000, MOST_LOG = 64_000;
    private static final int MOST_TRACE = 16 << 20;

    private Runs() { }

    /** Notes this start, and a Java crash if it ends in one. [with]: what the player's settings made it start with. */
    static void begin(Context c, String with) {
        try {
            StringBuilder all = new StringBuilder().append(System.currentTimeMillis()).append(' ').append(android.os.Process.myPid())
                .append(' ').append(with.replace('\n', ' ')).append('\n');
            for (int i = 0; i < MOST_RUNS - 1; i++) {
                String old = Starts.line(c, RUNS, i);
                if (!old.isEmpty()) all.append(old).append('\n');
            }
            Starts.write(c, RUNS, all.toString());
        } catch (RuntimeException ignored) { }
        Context app = c.getApplicationContext();
        Thread.UncaughtExceptionHandler next = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                StringWriter trace = new StringWriter();
                error.printStackTrace(new PrintWriter(trace, true));
                String text = trace.toString();
                Starts.write(app, CRASH, System.currentTimeMillis() + " " + android.os.Process.myPid() + "\nThread: " + thread.getName() + "\n"
                    + text.substring(0, Math.min(text.length(), MOST_CRASH)));
            } catch (Throwable ignored) { }
            if (next != null) next.uncaughtException(thread, error);
        });
    }

    /** Everything above, newest first. */
    static void answer(Context c, Bundle out) {
        List<String> runs = new ArrayList<>();
        for (int i = 0; i < MOST_RUNS; i++) { String run = Starts.line(c, RUNS, i); if (!run.isEmpty()) runs.add(run); }
        out.putStringArray("runs", runs.toArray(new String[0]));
        out.putString("crash", text(Starts.file(c, CRASH), MOST_CRASH * 3));
        if (Build.VERSION.SDK_INT >= 30) exits(c, out);
        // Before Android 12 the native part of a crash is only in Android's log.
        if (Build.VERSION.SDK_INT < 31) out.putString("crashLog", crashLog());
    }

    @android.annotation.TargetApi(30)
    private static void exits(Context c, Bundle out) {
        List<ApplicationExitInfo> found;
        try {
            found = ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getHistoricalProcessExitReasons(c.getPackageName(), 0, 0);
        } catch (RuntimeException e) { return; }
        // Not this provider's own process, which Android ends all the time.
        List<ApplicationExitInfo> game = new ArrayList<>();
        for (ApplicationExitInfo e : found) if (c.getPackageName().equals(e.getProcessName()) && game.size() < MOST_EXITS) game.add(e);
        int n = game.size();
        long[] times = new long[n], memory = new long[n];
        int[] pids = new int[n], reasons = new int[n], statuses = new int[n];
        String[] notes = new String[n];
        for (int i = 0; i < n; i++) {
            ApplicationExitInfo e = game.get(i);
            times[i] = e.getTimestamp(); memory[i] = e.getPss(); pids[i] = e.getPid(); reasons[i] = e.getReason(); statuses[i] = e.getStatus();
            String d = e.getDescription();
            notes[i] = d == null ? "" : d.substring(0, Math.min(d.length(), 500));
        }
        out.putLongArray("exitTimes", times);
        out.putLongArray("exitMemory", memory);
        out.putIntArray("exitPids", pids);
        out.putIntArray("exitReasons", reasons);
        out.putIntArray("exitStatuses", statuses);
        out.putStringArray("exitNotes", notes);
        for (int i = 0; i < n; i++) {
            if (reasons[i] != ApplicationExitInfo.REASON_CRASH_NATIVE && reasons[i] != ApplicationExitInfo.REASON_ANR) continue;
            ParcelFileDescriptor trace = trace(c, game.get(i));
            if (trace == null) continue;
            out.putParcelable("trace", trace);
            out.putInt("traceOf", i);
            return;
        }
    }

    /** Android's file about a crash, too big to send in the answer itself. The copy is gone once PortHub closes it. */
    @android.annotation.TargetApi(30)
    private static ParcelFileDescriptor trace(Context c, ApplicationExitInfo exit) {
        File copy = null;
        try (InputStream in = exit.getTraceInputStream()) {
            if (in == null) return null;
            copy = File.createTempFile("trace", null, c.getCacheDir());
            try (FileOutputStream out = new FileOutputStream(copy)) {
                byte[] buf = new byte[1 << 16];
                int left = MOST_TRACE;
                for (int n; left > 0 && (n = in.read(buf, 0, Math.min(buf.length, left))) > 0; left -= n) out.write(buf, 0, n);
            }
            return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        } finally {
            if (copy != null) copy.delete();
        }
    }

    /** The end of Android's crash log. An app only sees its own lines. */
    private static String crashLog() {
        Process p = null;
        try {
            p = new ProcessBuilder("logcat", "-d", "-v", "time", "-b", "crash", "-t", "400").redirectErrorStream(true).start();
            StringBuilder all = new StringBuilder();
            try (java.io.Reader r = new java.io.InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8)) {
                char[] buf = new char[8192];
                for (int n; (n = r.read(buf)) > 0; ) all.append(buf, 0, n);
            }
            return all.substring(Math.max(0, all.length() - MOST_LOG));
        } catch (java.io.IOException | RuntimeException e) {
            return "";
        } finally {
            if (p != null) p.destroy();
        }
    }

    private static String text(File f, int most) {
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[most];
            int n = 0;
            for (int r; n < most && (r = in.read(buf, n, most - n)) > 0; ) n += r;
            return new String(buf, 0, n, StandardCharsets.UTF_8);
        } catch (java.io.IOException e) { return ""; }
    }
}
