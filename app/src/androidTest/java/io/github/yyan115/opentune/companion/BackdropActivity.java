package io.github.yyan115.opentune.companion;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

/**
 * An empty screen of another app that lies behind the app under test. When the screen of a test closes, Android shows what lies behind it. Without this one that is
 * the home screen, which draws itself and asks for its suggestions after every test and still works on them while the next test starts.
 */
public class BackdropActivity extends Activity {
    /** Shows the backdrop. The screens that start after it lie over it until a test goes to the home screen. The package is the one of the test app. */
    public static void show(Context context, String testApp) {
        context.startActivity(new Intent().setClassName(testApp, BackdropActivity.class.getName())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }
}
