package io.github.yyan115.opentune.watch;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.service.notification.NotificationListenerService;

import java.util.List;

/**
 * Stands in for a companion app of a watch, such as Gadgetbridge: another app with notification access that sends the buttons of the watch to the
 * first active media session. It runs in the package of the tests, so it reaches the player of the app from outside, as such an app does. It is
 * written in Java, because the test package carries no copy of the Kotlin library.
 */
public class WatchListenerService extends NotificationListenerService {
    public static final String ACTION = "io.github.yyan115.opentune.watch.COMMAND";

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String command = intent.getStringExtra("command");
            MediaSessionManager manager = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> controllers = manager.getActiveSessions(new ComponentName(WatchListenerService.this, WatchListenerService.class));
            if (controllers.isEmpty()) { setResultData("none"); return; }
            MediaController controller = controllers.get(0);
            MediaController.TransportControls controls = controller.getTransportControls();
            if ("play".equals(command)) controls.play();
            else if ("pause".equals(command)) controls.pause();
            else if ("next".equals(command)) controls.skipToNext();
            else if ("previous".equals(command)) controls.skipToPrevious();
            else if ("toggle".equals(command)) {
                PlaybackState state = controller.getPlaybackState();
                if (state != null && state.getState() == PlaybackState.STATE_PLAYING) controls.pause(); else controls.play();
            }
            setResultData(controller.getPackageName());
        }
    };

    private boolean registered;

    // Android 12 and earlier have no flag for this, and the receiver is open to the tests of the app there as well.
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override
    public void onListenerConnected() {
        if (registered) return;
        IntentFilter filter = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        else registerReceiver(receiver, filter);
        registered = true;
    }

    @Override
    public void onDestroy() {
        if (registered) unregisterReceiver(receiver);
        super.onDestroy();
    }
}
