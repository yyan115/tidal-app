package io.github.yyan115.opentune.standin;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.MediaMetadata;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.service.notification.NotificationListenerService;

import java.util.List;

/**
 * Does what the app of a watch does: with notification access, it takes the first active media session and sends it the buttons. It has no tie to
 * the player, so Android treats it as any other app on a phone. The answer names the player, its state and the title.
 *
 * It also does what a car does, which needs no active session: it connects to the media browser of the player and presses play.
 */
public class Listener extends NotificationListenerService {
    private static final String PLAYER_SERVICE = "io.github.yyan115.opentune.playback.PlaybackService";
    private MediaBrowser car;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String command = intent.getStringExtra("command");
            // Takes the sound, as an app that starts to play does.
            if ("take".equals(command)) { setResultData(take()); return; }
            if ("widget".equals(command)) { setResultData(HomeScreen.playButton()); return; }
            if ("drive".equals(command)) { drive(intent.getStringExtra("app"), goAsync()); return; }
            if ("park".equals(command)) { park(); setResultData("parked"); return; }
            if ("key".equals(command)) { setResultData(key()); return; }
            if ("listen".equals(command)) { setResultData(Sound.listen()); return; }
            if ("heard".equals(command)) { setResultData(Sound.heard()); return; }
            MediaSessionManager manager = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> sessions = manager.getActiveSessions(new ComponentName(Listener.this, Listener.class));
            if (sessions.isEmpty()) { setResultData("none"); return; }
            // A watch takes the first session. Another app of the phone can hold it before the player does, so the player is looked for first.
            MediaController player = sessions.get(0);
            for (MediaController session : sessions) if (session.getPackageName().equals(intent.getStringExtra("app"))) player = session;
            MediaController.TransportControls buttons = player.getTransportControls();
            if ("play".equals(command)) buttons.play();
            else if ("pause".equals(command)) buttons.pause();
            else if ("next".equals(command)) buttons.skipToNext();
            else if ("previous".equals(command)) buttons.skipToPrevious();
            // A Bluetooth device can ask for another speed, also when the player does not offer one.
            else if ("faster".equals(command)) buttons.setPlaybackSpeed(2f);
            PlaybackState state = player.getPlaybackState();
            if ("speed".equals(command)) { setResultData(state == null ? "none" : String.valueOf(state.getPlaybackSpeed())); return; }
            MediaMetadata song = player.getMetadata();
            int now = state == null ? PlaybackState.STATE_NONE : state.getState();
            String shown = now == PlaybackState.STATE_PLAYING ? "playing" : now == PlaybackState.STATE_PAUSED ? "paused" : "busy";
            setResultData(player.getPackageName() + "|" + shown + "|" + (song == null ? "" : song.getString(MediaMetadata.METADATA_KEY_TITLE)));
        }
    };
    private boolean registered;

    /** Connects to the player as a car does and presses play once. */
    private void drive(String app, BroadcastReceiver.PendingResult answer) {
        park();
        car = new MediaBrowser(this, new ComponentName(app, PLAYER_SERVICE), new MediaBrowser.ConnectionCallback() {
            @Override
            public void onConnected() {
                new MediaController(Listener.this, car.getSessionToken()).getTransportControls().play();
                finish("pressed");
            }

            @Override
            public void onConnectionFailed() { finish("refused"); }

            private void finish(String result) {
                answer.setResultData(result);
                answer.finish();
            }
        }, null);
        car.connect();
    }

    /** The car leaves. A player service that another app is connected to does not end when it is stopped. */
    private void park() {
        if (car != null) car.disconnect();
        car = null;
    }

    /** Presses play as a media key, which Android gives to the player that played last. */
    private String key() {
        android.media.AudioManager audio = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
        audio.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PLAY));
        audio.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MEDIA_PLAY));
        return "pressed";
    }

    private String take() {
        android.media.AudioManager audio = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
        android.media.AudioFocusRequest request = new android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()).build();
        return audio.requestAudioFocus(request) == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED ? "taken" : "refused";
    }

    @Override
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    public void onListenerConnected() {
        if (registered) return;
        IntentFilter filter = new IntentFilter("io.github.yyan115.opentune.standin.COMMAND");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        else registerReceiver(receiver, filter);
        registered = true;
    }
}
