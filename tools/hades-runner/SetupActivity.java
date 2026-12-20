package dev.porthub.hadesprobe;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.content.res.ColorStateList;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.Executors;

public final class SetupActivity extends Activity {
    private static final java.util.concurrent.Executor IO = Executors.newSingleThreadExecutor();
    private TextView message;
    private ProgressBar bar;
    private long lastUpdate;
    private static native boolean driverReady();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackgroundColor(0xff111016);
        int inset = getResources().getDisplayMetrics().widthPixels / 7;
        panel.setPadding(inset, 0, inset, 0);
        TextView title = new TextView(this);
        title.setText("Hades");
        title.setTextSize(28);
        title.setTextColor(0xfffaf7ff);
        title.setGravity(Gravity.CENTER);
        panel.addView(title);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(ColorStateList.valueOf(0xffc199ff));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xff40364f));
        bar.setMax(1000);
        bar.setIndeterminate(true);
        float density = getResources().getDisplayMetrics().density;
        LinearLayout.LayoutParams track = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, (int)(10 * density));
        track.setMargins(0, (int)(20 * density), 0, (int)(14 * density));
        panel.addView(bar, track);
        message = new TextView(this);
        message.setGravity(Gravity.CENTER);
        message.setTextColor(0xffdfd3f7);
        message.setTextSize(16);
        message.setText("Starting Hades…");
        panel.addView(message);
        setContentView(panel);
        IO.execute(() -> {
            try {
                DriverStart.prepare(this);
                System.loadLibrary("hadesprobe");
                if (!driverReady()) {
                    fail("Hades could not start the Vulkan 1.1 graphics driver. Check for a system update. This device may be unsupported.");
                    return;
                }
                prepare();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    startActivity(new Intent(this, GameActivity.class));
                    finish();
                });
            } catch (UnsatisfiedLinkError e) {
                android.util.Log.e("Hades", "Runner unavailable", e);
                fail("This device could not load the ARM64 Hades runner.");
            } catch (SecurityException e) {
                fail("Open Hades from PortHub to finish importing the game files.");
            } catch (Exception e) {
                android.util.Log.e("Hades", "Setup failed", e);
                fail("Could not prepare Hades. Check available storage and choose Update from Steam in PortHub.");
            }
        });
    }

    private void fail(String reason) {
        runOnUiThread(() -> {
            bar.setVisibility(android.view.View.GONE);
            message.setText(reason);
        });
    }

    private void prepare() throws Exception {
        File dir = getFilesDir().getCanonicalFile();
        File fmod = new File(dir, "fmod");
        long build = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
        android.content.SharedPreferences prefs = getSharedPreferences("setup", MODE_PRIVATE);
        if (prefs.getLong("installed", -1) == build && new File(dir, "Hades.exe").isFile()) return;
        Files.createDirectories(fmod.toPath());
        for (String lib : new String[]{"libfmod.so", "libfmodstudio.so"}) {
            try (InputStream in = getAssets().open("install/" + lib)) {
                File file = new File(fmod, lib);
                Files.copy(in, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                if (!file.setReadOnly()) throw new IOException("Cannot protect audio library");
            }
        }
        // Only trust the provider named in the locally signed APK.
        final Uri root;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(getAssets().open("install/authority")))) {
            root = Uri.parse(reader.readLine());
        }
        GameFiles.importAll(dir, getAssets().open("install/files.bin"), name -> {
            Uri.Builder uri = root.buildUpon();
            for (String part : name.split("/")) uri.appendPath(part);
            InputStream in = getContentResolver().openInputStream(uri.build());
            if (in == null) throw new IOException("Download unavailable");
            return in;
        }, (done, count, bytes, total) -> {
            long now = android.os.SystemClock.elapsedRealtime();
            if (done != count && now - lastUpdate < 120) return;
            lastUpdate = now;
            int value = done == count ? 1000 : (int)(1000.0 * bytes / Math.max(1L, total));
            runOnUiThread(() -> {
                bar.setIndeterminate(false);
                bar.setProgress(value);
                message.setText("Preparing game files   ·   " + value / 10 + "%\n" + done + " of " + count + " files checked");
            });
        });
        if (!prefs.edit().putLong("installed", build).commit()) throw new IOException("Cannot save setup status");
    }
}
