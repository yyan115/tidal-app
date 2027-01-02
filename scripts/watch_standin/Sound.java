package io.github.yyan115.opentune.standin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.audiofx.Visualizer;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Listens to the music that the phone plays. Android hands over what the player gave to the mixer, so a player that only says that it plays is silent here. That is the sound
 * before the volume of the player, so the loudest sign of what the mixer gives to the speaker is measured as well. It is silent for a player that turned itself down.
 *
 * The songs of the checks are two tones at a time: one from 500 to 1,400 Hz that names the song, and one from 2,000 to 4,200 Hz that names the part of the song.
 * So each tenth of a second says which song is heard and where in it.
 */
public class Sound extends Service {
    private static final int RATE = 44_100, BLOCK = RATE / 10, KEPT = 30;
    private static final int QUIET = 300;
    static volatile String state = "deaf";
    private static final Deque<String> heard = new ArrayDeque<>();

    /** What was heard last, as "song:part:loudness:speaker" for each tenth of a second, the newest at the end. The speaker is in hundredths of a decibel, and -9600 is silence. */
    static synchronized String heard() {
        return state + " " + String.join(",", heard);
    }

    static synchronized String listen() {
        heard.clear();
        return state;
    }

    private static synchronized void add(String block) {
        heard.add(block);
        if (heard.size() > KEPT) heard.remove();
    }

    private static int loudness(short[] samples) {
        int most = 0;
        for (short sample : samples) most = Math.max(most, Math.abs(sample));
        return most;
    }

    /** The loudest of the tones that are [step] apart, or 0 when none stands out. */
    private static int tone(short[] samples, int first, int last, int step) {
        int found = 0;
        double most = 0;
        for (int tone = first; tone <= last; tone += step) {
            double turn = 2 * Math.cos(2 * Math.PI * tone / RATE), before = 0, now = 0;
            for (short sample : samples) {
                double next = sample + turn * now - before;
                before = now;
                now = next;
            }
            double power = Math.sqrt(before * before + now * now - turn * before * now) / samples.length * 2;
            if (power > most) { most = power; found = tone; }
        }
        return most < QUIET ? 0 : found;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        NotificationManager notices = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        notices.createNotificationChannel(new NotificationChannel("sound", "Sound", NotificationManager.IMPORTANCE_MIN));
        Notification notice = new Notification.Builder(this, "sound").setSmallIcon(android.R.drawable.ic_btn_speak_now).build();
        startForeground(1, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        MediaProjection projection = ((MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE))
            .getMediaProjection(intent.getIntExtra("result", 0), intent.getParcelableExtra("data"));
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() { state = "stopped"; }
        }, new Handler(Looper.getMainLooper()));
        AudioPlaybackCaptureConfiguration music = new AudioPlaybackCaptureConfiguration.Builder(projection).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build();
        AudioRecord record = new AudioRecord.Builder().setAudioPlaybackCaptureConfig(music).setBufferSizeInBytes(RATE * 2)
            .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .build();
        record.startRecording();
        // The session 0 is the mix of all apps.
        Visualizer speaker = new Visualizer(0);
        speaker.setMeasurementMode(Visualizer.MEASUREMENT_MODE_PEAK_RMS);
        speaker.setEnabled(true);
        listen();
        state = "listening";
        new Thread(() -> {
            short[] samples = new short[BLOCK];
            Visualizer.MeasurementPeakRms measured = new Visualizer.MeasurementPeakRms();
            while (record.read(samples, 0, BLOCK) == BLOCK && speaker.getMeasurementPeakRms(measured) == Visualizer.SUCCESS) {
                add(tone(samples, 500, 1_400, 100) + ":" + tone(samples, 2_000, 4_200, 200) + ":" + loudness(samples) + ":" + measured.mPeak);
            }
            state = "broken";
        }, "ears").start();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
