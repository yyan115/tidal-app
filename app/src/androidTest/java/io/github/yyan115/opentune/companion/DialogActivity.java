package io.github.yyan115.opentune.companion;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

/**
 * A dialog of another app over the app under test. Android dims what lies under it, as it does under the notice that an app does not answer. The
 * dialog goes by itself after the time in the extra "ms".
 */
public class DialogActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        text.setText("Dialog of another app");
        setContentView(text);
        new Handler(Looper.getMainLooper()).postDelayed(this::finish, getIntent().getIntExtra("ms", 0));
    }
}
