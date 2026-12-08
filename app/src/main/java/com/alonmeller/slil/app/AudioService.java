package com.alonmeller.slil.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import com.alonmeller.slil.R;
import com.alonmeller.slil.core.engine.Engine;
import com.alonmeller.slil.ui.Strings;

/**
 * Keeps the audio loop alive while the app is in the background or the screen
 * is off, which is what lets a long take keep recording. The activity binds to
 * it; the engine and the audio loop live here.
 */
@SuppressWarnings("deprecation")       // stopForeground(boolean) is the path for Android 8 to 6.0
public final class AudioService extends Service {
    public static final String ACTION_STOP = "com.alonmeller.slil.STOP";
    private static final String CHANNEL = "slil-transport";
    private static final int NOTE_ID = 1;

    public final class Local extends Binder {
        public AudioService service() { return AudioService.this; }
    }

    private final IBinder binder = new Local();
    private final Handler main = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wake;
    private boolean foreground;
    private int shownState = -1;
    private Runnable onStopRequest;

    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Runnable r = onStopRequest;
            if (r != null) main.post(r);
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        release();
        super.onDestroy();
    }

    /** The activity tells the service what to do when the user taps Stop on the notification. */
    public void setStopHandler(Runnable r) { onStopRequest = r; }

    /** Keeps the service (and so the audio loop) running while the tape rolls. */
    public void updateState(Engine engine) {
        int state = engine.state();
        boolean rolling = state != Engine.STOPPED;
        if (rolling) {
            if (!foreground) startForegroundNow(state);
            else if (state != shownState) notifyNow(state);
            acquireWake();
        } else if (foreground) {
            stopForegroundNow();
            releaseWake();
        }
        shownState = state;
    }

    private void acquireWake() {
        if (wake != null && wake.isHeld()) return;
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null) return;
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "slil:transport");
        wake.setReferenceCounted(false);
        wake.acquire(6 * 60 * 60 * 1000L);
    }

    private void releaseWake() {
        PowerManager.WakeLock w = wake;
        wake = null;
        if (w != null && w.isHeld()) w.release();
    }

    private void release() {
        releaseWake();
        if (foreground) stopForegroundNow();
    }

    private void channel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, Strings.get("notif_channel"), NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
    }

    private Notification build(int state) {
        channel();
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent tap = PendingIntent.getActivity(this, 0, open, flags);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, AudioService.class).setAction(ACTION_STOP), flags);
        boolean rec = state == Engine.RECORDING || state == Engine.PREROLL;
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(Strings.get(rec ? "notif_recording" : "notif_playing"))
                .setContentText(getString(R.string.app_name))
                .setContentIntent(tap)
                .setOngoing(true)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat),
                        Strings.get("notif_stop"), stop).build());
        return b.build();
    }

    private void startForegroundNow(int state) {
        try {
            Notification n = build(state);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTE_ID, n);
            }
            foreground = true;
        } catch (RuntimeException e) {
            // Some phones refuse a microphone foreground service from the background;
            // playback and recording still work while the app is open.
            foreground = false;
        }
    }

    private void notifyNow(int state) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try { nm.notify(NOTE_ID, build(state)); } catch (RuntimeException ignored) { }
        }
    }

    private void stopForegroundNow() {
        foreground = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(Service.STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
    }
}
