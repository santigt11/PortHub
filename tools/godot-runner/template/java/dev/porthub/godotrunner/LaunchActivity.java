package dev.porthub.godotrunner;

import android.app.Activity;
import android.os.Bundle;

import dev.porthub.bridge.SteamAnswer;
import dev.porthub.bridge.StorageActivity;

public class LaunchActivity extends StorageActivity {
    @Override protected Class<? extends Activity> game() { return GameActivity.class; }

    /** A game that needs Steam closes right away without it, so this says what to do instead. */
    @Override protected void onCreate(Bundle state) {
        if (SteamAnswer.needed(this) == 0 || SteamAnswer.confirmed(this) != 0) {
            super.onCreate(state);
            return;
        }
        super.onCreate(state, SteamAnswer.why(this));
    }
}
