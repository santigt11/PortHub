package dev.porthub.macosrunner;

import android.app.Activity;

import dev.porthub.bridge.StorageActivity;

public class LaunchActivity extends StorageActivity {
    @Override protected Class<? extends Activity> game() { return GameActivity.class; }
}
