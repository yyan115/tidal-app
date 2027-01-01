package io.github.yyan115.opentune.standin;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;

/** Asks Android for the sound of other apps, as an app that records the screen does, and starts to listen (see Sound). */
public class Ears extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state == null) startActivityForResult(((MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE)).createScreenCaptureIntent(), 1);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result == RESULT_OK) {
            startForegroundService(new Intent(this, Sound.class).putExtra("result", result).putExtra("data", data).putExtra("app", getIntent().getStringExtra("app")));
        } else {
            Sound.state = "refused";
        }
        finish();
    }
}
