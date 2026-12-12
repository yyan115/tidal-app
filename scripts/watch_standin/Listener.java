package io.github.yyan115.opentune.standin;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.service.notification.NotificationListenerService;

import java.util.List;

/**
 * Does what the app of a watch does: with notification access, it takes the first active media session and sends it the buttons. It has no tie to
 * the player, so Android treats it as any other app on a phone. The answer names the player, its state and the title.
 */
public class Listener extends NotificationListenerService {
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String command = intent.getStringExtra("command");
            // Takes the sound, as an app that starts to play does.
            if ("take".equals(command)) { setResultData(take()); return; }
            MediaSessionManager manager = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> sessions = manager.getActiveSessions(new ComponentName(Listener.this, Listener.class));
            if (sessions.isEmpty()) { setResultData("none"); return; }
            MediaController player = sessions.get(0);
            MediaController.TransportControls buttons = player.getTransportControls();
            if ("play".equals(command)) buttons.play();
            else if ("pause".equals(command)) buttons.pause();
            else if ("next".equals(command)) buttons.skipToNext();
            else if ("previous".equals(command)) buttons.skipToPrevious();
            PlaybackState state = player.getPlaybackState();
            MediaMetadata song = player.getMetadata();
            int now = state == null ? PlaybackState.STATE_NONE : state.getState();
            String shown = now == PlaybackState.STATE_PLAYING ? "playing" : now == PlaybackState.STATE_PAUSED ? "paused" : "busy";
            setResultData(player.getPackageName() + "|" + shown + "|" + (song == null ? "" : song.getString(MediaMetadata.METADATA_KEY_TITLE)));
        }
    };
    private boolean registered;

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
