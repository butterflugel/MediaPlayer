package com.butterflugel.mediaplayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.IBinder;
import java.util.function.Consumer;

public class PlaybackService extends Service {
    static Consumer<String> control;
    private MediaSession session;

    static void update(Context c, String title, boolean playing, long position, long duration, float speed) {
        Intent i = new Intent(c, PlaybackService.class).putExtra("title", title).putExtra("playing", playing)
                .putExtra("position", position).putExtra("duration", duration).putExtra("speed", speed);
        try {
            c.startForegroundService(i);
        } catch (Exception ignored) {}
    }

    public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("playback", "Playback", NotificationManager.IMPORTANCE_LOW));
        session = new MediaSession(this, "MediaPlayer");
        session.setCallback(new MediaSession.Callback() {
            public void onPlay() { send("play"); }
            public void onPause() { send("pause"); }
            public void onSkipToNext() { send("next"); }
            public void onSkipToPrevious() { send("prev"); }
            public void onSeekTo(long to) { send("seek:" + to); }
        });
        session.setActive(true);
    }

    private void send(String action) {
        if (control != null) control.accept(action);
    }

    private Notification.Action action(int icon, String label, String name) {
        PendingIntent p = PendingIntent.getService(this, name.hashCode(),
                new Intent(this, PlaybackService.class).setAction(name), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(icon, label, p).build();
    }

    public int onStartCommand(Intent i, int flags, int id) {
        if (i == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (i.getAction() != null) {
            send(i.getAction());
            return START_NOT_STICKY;
        }
        String title = i.getStringExtra("title");
        boolean playing = i.getBooleanExtra("playing", false);
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, i.getLongExtra("duration", 0)).build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        i.getLongExtra("position", 0), playing ? i.getFloatExtra("speed", 1f) : 0f)
                .build());
        PendingIntent open = PendingIntent.getActivity(this, 0, getPackageManager().getLaunchIntentForPackage(getPackageName()),
                PendingIntent.FLAG_IMMUTABLE);
        startForeground(1, new Notification.Builder(this, "playback")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(action(android.R.drawable.ic_media_previous, "Previous", "prev"))
                .addAction(playing ? action(android.R.drawable.ic_media_pause, "Pause", "pause")
                        : action(android.R.drawable.ic_media_play, "Play", "play"))
                .addAction(action(android.R.drawable.ic_media_next, "Next", "next"))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
                .build());
        return START_NOT_STICKY;
    }

    public void onTaskRemoved(Intent root) {
        send("pause");
        stopSelf();
    }

    public void onDestroy() {
        session.release();
        super.onDestroy();
    }

    public IBinder onBind(Intent i) {
        return null;
    }
}
