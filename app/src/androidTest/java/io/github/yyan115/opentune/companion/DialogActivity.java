package io.github.yyan115.opentune.companion;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

/**
 * A dialog of another app over the app under test. Android dims what lies under it, as it does under the notice that an app does not answer. The
 * dialog goes after the time in the extra "ms" of the start that came last, so a test shows it for long and ends it with a second start.
 */
public class DialogActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable gone = this::finish;

    /** The start of the dialog of the app testApp, which goes after ms. A dialog that shows takes the new time. */
    public static Intent start(String testApp, int ms) {
        return new Intent().setClassName(testApp, DialogActivity.class.getName()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("ms", ms);
    }

    /** Shows the dialog while during runs, for ms at most, and ends it after that, also when during fails. */
    public static void over(Context context, String testApp, int ms, Runnable during) {
        context.startActivity(start(testApp, ms));
        try {
            during.run();
        } finally {
            context.startActivity(start(testApp, 0));
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        text.setText("Dialog of another app");
        setContentView(text);
        goAfter(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // A dialog that is on its way out cannot stay, so the start opens another one.
        if (isFinishing()) startActivity(intent);
        else goAfter(intent);
    }

    private void goAfter(Intent intent) {
        handler.removeCallbacks(gone);
        handler.postDelayed(gone, intent.getIntExtra("ms", 0));
    }
}
