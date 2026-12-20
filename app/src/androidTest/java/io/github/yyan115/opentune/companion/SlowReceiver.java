package io.github.yyan115.opentune.companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/**
 * Takes its time with a broadcast, as a receiver of another app can. The manifest gives it a process of its own. Android 13 and earlier hand the
 * background broadcasts of all apps to their receivers one after another, so every such broadcast waits until this receiver has returned.
 */
public class SlowReceiver extends BroadcastReceiver {
    public static final String ACTION = "io.github.yyan115.opentune.companion.SLOW";

    @Override
    public void onReceive(Context context, Intent intent) {
        SystemClock.sleep(intent.getLongExtra("ms", 0));
    }
}
