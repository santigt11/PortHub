package dev.porthub.bridge;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.TextView;

/** Gets storage access (the game's files are in PortHub/<game> on shared storage), then starts the game. */
public abstract class StorageActivity extends Activity {
    private static final String[] STORAGE = {
        "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE" };
    private static final int REQUEST_STORAGE = 1;
    private static final String NEEDED = "This game keeps its files and saves in Internal storage/PortHub. "
        + "Allow storage access in the app's settings, then open it again.";

    /** The activity that plays the game. */
    protected abstract Class<? extends Activity> game();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (granted()) start();
        // Android's dialog from an earlier start is still below when the app was stopped with it open. A new one would stay black.
        else if (!isTaskRoot()) startOver();
        else requestPermissions(STORAGE, REQUEST_STORAGE);
    }

    /** Only says [why] the game can't start. */
    protected final void onCreate(Bundle state, String why) {
        super.onCreate(state);
        say(why);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != REQUEST_STORAGE) return;
        if (granted()) {
            // Start over in a new process: this one's view of shared storage changes after the grant.
            startOver();
            android.os.Process.killProcess(android.os.Process.myPid());
        } else {
            say(NEEDED);
        }
    }

    private void say(String what) {
        TextView t = new TextView(this);
        t.setPadding(48, 48, 48, 48);
        t.setTextSize(18);
        t.setText(what);
        setContentView(t);
    }

    private void startOver() {
        startActivity(new Intent(getIntent()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    private boolean granted() {
        for (String p : STORAGE) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    private void start() {
        startActivity(new Intent(this, game()));
        finish();
        overridePendingTransition(0, 0);
    }
}
