package io.github.yyan115.opentune.companion;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.service.notification.NotificationListenerService;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Stands in for the other apps that control the player: the companion app of a watch, such as Gadgetbridge, and the app of a car. Both have
 * notification access. A watch sends its buttons to the first active media session. A car connects to the media browser of the app and asks it to
 * play. The service runs in the package of the tests, so it reaches the app from outside, as those apps do. It is written in Java, because the test
 * package carries no copy of the Kotlin library.
 */
public class CompanionService extends NotificationListenerService {
    public static final String ACTION = "io.github.yyan115.opentune.companion.COMMAND";
    private static final String PLAYER_SERVICE = "io.github.yyan115.opentune.playback.PlaybackService";

    private MediaBrowser car;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String command = intent.getStringExtra("command");
            if (command.startsWith("car-")) {
                visit(command, intent.getStringExtra("text"), intent.getStringExtra("app"), goAsync());
                return;
            }
            MediaSessionManager manager = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> controllers = manager.getActiveSessions(new ComponentName(CompanionService.this, CompanionService.class));
            if (controllers.isEmpty()) { setResultData("none"); return; }
            MediaController controller = controllers.get(0);
            if ("state".equals(command)) {
                PlaybackState shown = controller.getPlaybackState();
                int now = shown == null ? PlaybackState.STATE_NONE : shown.getState();
                setResultData(now == PlaybackState.STATE_PLAYING ? "playing" : now == PlaybackState.STATE_PAUSED ? "paused" : "busy");
                return;
            }
            if ("queue".equals(command)) { setResultData(queueOf(controller)); return; }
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

    /** The titles of the queue, and after a bar the names of the extra values that its entries carry. */
    private static String queueOf(MediaController controller) {
        List<MediaSession.QueueItem> queue = controller.getQueue();
        if (queue == null) return "none";
        StringBuilder titles = new StringBuilder();
        Set<String> extras = new TreeSet<>();
        for (MediaSession.QueueItem entry : queue) {
            titles.append(entry.getDescription().getTitle()).append(';');
            if (entry.getDescription().getExtras() != null) extras.addAll(entry.getDescription().getExtras().keySet());
        }
        return titles + "|" + String.join(";", extras);
    }

    private boolean registered;

    /**
     * What a car does: connect to the media browser, read the folders and play. "car-pick" plays the recently played track with the given title,
     * and "car-say" asks for the text the way a voice request does. The answer holds the folders and what happened.
     */
    private void visit(String command, String text, String app, BroadcastReceiver.PendingResult answer) {
        if (car != null) car.disconnect();
        car = new MediaBrowser(getApplicationContext(), new ComponentName(app, PLAYER_SERVICE), new MediaBrowser.ConnectionCallback() {
            @Override
            public void onConnected() {
                MediaController.TransportControls controls = new MediaController(CompanionService.this, car.getSessionToken()).getTransportControls();
                if ("car-say".equals(command)) {
                    controls.playFromSearch(text, null);
                    finish(answer, "asked");
                    return;
                }
                car.subscribe(car.getRoot(), new MediaBrowser.SubscriptionCallback() {
                    @Override
                    public void onChildrenLoaded(String parent, List<MediaBrowser.MediaItem> folders) {
                        car.unsubscribe(parent);
                        StringBuilder names = new StringBuilder();
                        for (MediaBrowser.MediaItem folder : folders) names.append(folder.getDescription().getTitle()).append(';');
                        car.subscribe("recent", new MediaBrowser.SubscriptionCallback() {
                            @Override
                            public void onChildrenLoaded(String recent, List<MediaBrowser.MediaItem> tracks) {
                                car.unsubscribe(recent);
                                for (MediaBrowser.MediaItem track : tracks) {
                                    if (text.contentEquals(track.getDescription().getTitle())) {
                                        controls.playFromMediaId(track.getMediaId(), null);
                                        finish(answer, names + "played");
                                        return;
                                    }
                                }
                                finish(answer, names + "missing");
                            }
                        });
                    }
                });
            }

            @Override
            public void onConnectionFailed() {
                finish(answer, "refused");
            }
        }, null);
        car.connect();
    }

    private static void finish(BroadcastReceiver.PendingResult answer, String result) {
        answer.setResultData(result);
        answer.finish();
    }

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
        if (car != null) car.disconnect();
        super.onDestroy();
    }
}
