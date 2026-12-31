package io.github.yyan115.opentune.companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;

/**
 * Takes its time with a broadcast, as a receiver of another app can. The manifest gives it a process of its own. Android 13 and earlier hand the
 * background broadcasts of all apps to their receivers one after another, so every such broadcast waits until this receiver has returned.
 */
public class SlowReceiver extends BroadcastReceiver {
    public static final String ACTION = "io.github.yyan115.opentune.companion.SLOW";

    /** Who hears that the receiver has begun and that it is about to return. */
    public static final String TOLD = "told";

    public static final int BEGUN = 1;
    public static final int RETURNING = 2;

    @Override
    @SuppressWarnings("deprecation")
    public void onReceive(Context context, Intent intent) {
        Messenger told = intent.getParcelableExtra(TOLD);
        tell(told, BEGUN);
        SystemClock.sleep(intent.getLongExtra("ms", 0));
        tell(told, RETURNING);
    }

    private static void tell(Messenger told, int what) {
        if (told == null) {
            return;
        }
        Message message = Message.obtain();
        message.what = what;
        try {
            told.send(message);
        } catch (RemoteException gone) {
            throw new IllegalStateException("The test is gone", gone);
        }
    }
}
