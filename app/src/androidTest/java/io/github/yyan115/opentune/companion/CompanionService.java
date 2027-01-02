package io.github.yyan115.opentune.companion;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.service.notification.NotificationListenerService;
import android.view.KeyEvent;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Stands in for the other apps that control the player: the companion app of a watch, such as Gadgetbridge, and the app of a car. Both have
 * notification access. A watch sends its buttons to the first active media session. A car connects to the media browser of the app and asks it to
 * play. The service holds the notification access and does nothing else. {@link Commands} does the work in a process of its own, because Android
 * checks the access that it recorded and not whether it bound the service, and because the stand-in did not answer for a minute and longer on
 * some runs of Android 13 when it waited for the binding in the process of the activities of the tests. The package of the tests gives the
 * stand-in its own user, so it reaches the app from outside, as those apps do. It is written in Java, because the test package carries no copy
 * of the Kotlin library.
 */
public class CompanionService extends NotificationListenerService {
    public static final String ACTION = "io.github.yyan115.opentune.companion.COMMAND";
    private static final String PLAYER_SERVICE = "io.github.yyan115.opentune.playback.PlaybackService";

    /** Carries out the commands of the tests. The manifest gives it a process of its own, which Android starts for the first command. */
    public static class Commands extends BroadcastReceiver {
        private static MediaBrowser car;

        @Override
        public void onReceive(Context context, Intent intent) {
            String command = intent.getStringExtra("command");
            if ("car-leave".equals(command)) {
                // The car leaves. A player service that another app is connected to does not end when it is stopped.
                if (car != null) car.disconnect();
                car = null;
                setResultData("left");
                return;
            }
            if ("headset".equals(command)) {
                // The button of a headset, which Android gives to the app that was heard last.
                AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
                audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
                audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
                setResultData("pressed");
                return;
            }
            if (command.startsWith("car-")) {
                visit(context, command, intent.getStringExtra("text"), intent.getStringExtra("app"), goAsync());
                return;
            }
            MediaSessionManager manager = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> controllers = manager.getActiveSessions(new ComponentName(context, CompanionService.class));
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

        /**
         * What a car does: connect to the media browser, read the folders and play. "car-pick" plays the recently played track with the given title,
         * "car-say" asks for the text the way a voice request does, and "car-play" presses play and picks nothing. The answer holds the folders and
         * what happened.
         */
        private static void visit(Context context, String command, String text, String app, BroadcastReceiver.PendingResult answer) {
            if (car != null) car.disconnect();
            car = new MediaBrowser(context.getApplicationContext(), new ComponentName(app, PLAYER_SERVICE), new MediaBrowser.ConnectionCallback() {
                @Override
                public void onConnected() {
                    MediaController.TransportControls controls = new MediaController(context.getApplicationContext(), car.getSessionToken()).getTransportControls();
                    if ("car-play".equals(command)) {
                        controls.play();
                        finish(answer, "asked");
                        return;
                    }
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
    }
}
