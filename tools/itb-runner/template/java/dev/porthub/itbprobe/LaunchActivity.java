package dev.porthub.itbprobe;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.TextView;

/** Gets storage access (the game's files and saves are in Internal storage/PortHub/Into the Breach), then starts {@link GameActivity}. */
public class LaunchActivity extends Activity {
    private static final String[] STORAGE = {
        "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE" };
    private static final int REQUEST_STORAGE = 1;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (granted()) start();
        else requestPermissions(STORAGE, REQUEST_STORAGE);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != REQUEST_STORAGE) return;
        if (granted()) {
            // Start over in a new process: this one's view of shared storage changes after the grant.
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

    private void start() {
        startActivity(new Intent(this, GameActivity.class));
        finish();
        overridePendingTransition(0, 0);
    }
}
