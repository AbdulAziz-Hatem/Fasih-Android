package org.pbt.fasih;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foreground service running on-device C++ voice adaptation safely even if the screen turns off.
 * Uses Android 14/15+ mediaProcessing foreground type when available.
 */
public final class VoiceAdaptService extends Service {
    public static final String ACTION_START_ADAPT = "org.pbt.fasih.action.VOICE_ADAPT_START";
    public static final String ACTION_ADAPT_PROGRESS = "org.pbt.fasih.action.VOICE_ADAPT_PROGRESS";
    public static final String ACTION_ADAPT_DONE = "org.pbt.fasih.action.VOICE_ADAPT_DONE";
    public static final String ACTION_ADAPT_ERROR = "org.pbt.fasih.action.VOICE_ADAPT_ERROR";

    public static final String EXTRA_VOICE_NAME = "voice_name";
    public static final String EXTRA_GENDER = "gender";
    public static final String EXTRA_PROGRESS = "progress";
    public static final String EXTRA_STAGE = "stage";
    public static final String EXTRA_VOICE_ID = "voice_id";
    public static final String EXTRA_ACCEPTED = "accepted";
    public static final String EXTRA_REJECTED = "rejected";
    public static final String EXTRA_F0_HZ = "f0_hz";
    public static final String EXTRA_ERROR = "error";

    private static final String CHANNEL_ID = "fasih_voice_adapt";
    private static final int NOTIF_ID = 9421;

    private static volatile boolean sRunning = false;
    private static volatile int sLastProgress = 0;
    private static volatile String sLastStage = "";
    private static volatile String sLastVoiceId = null;
    private static volatile int sLastAccepted = 0;
    private static volatile double sLastF0Hz = 0.0;
    private static volatile String sLastError = null;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private PowerManager.WakeLock wakeLock;

    public static boolean isAdaptRunning() {
        return sRunning;
    }

    public static int getLastProgress() {
        return sLastProgress;
    }

    public static String getLastStage() {
        return sLastStage;
    }

    public static String getLastVoiceId() {
        return sLastVoiceId;
    }

    public static int getLastAccepted() {
        return sLastAccepted;
    }

    public static double getLastF0Hz() {
        return sLastF0Hz;
    }

    public static String getLastError() {
        return sLastError;
    }

    public static void clearLastStatus() {
        if (!sRunning) {
            sLastProgress = 0;
            sLastStage = "";
            sLastVoiceId = null;
            sLastAccepted = 0;
            sLastF0Hz = 0.0;
            sLastError = null;
        }
    }

    public static void startAdapt(Context context, String voiceName, String gender) {
        Intent i = new Intent(context, VoiceAdaptService.class);
        i.setAction(ACTION_START_ADAPT);
        i.putExtra(EXTRA_VOICE_NAME, voiceName);
        i.putExtra(EXTRA_GENDER, gender);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(i);
        } else {
            context.startService(i);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !ACTION_START_ADAPT.equals(intent.getAction())) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (running.getAndSet(true)) {
            return START_NOT_STICKY;
        }
        sRunning = true;
        sLastProgress = 0;
        sLastStage = "preparing_assets";
        sLastVoiceId = null;
        sLastAccepted = 0;
        sLastF0Hz = 0.0;
        sLastError = null;

        final String voiceName = intent.getStringExtra(EXTRA_VOICE_NAME);
        final String gender = intent.getStringExtra(EXTRA_GENDER);

        ensureChannel();
        Notification notif = buildNotification(getString(R.string.vs_notif_building), 0, true);
        startForegroundCompat(notif);
        acquireWakeLock();

        executor.execute(() -> {
            try {
                List<VoiceStudioPrompt> prompts = VoiceStudioPrompt.loadAll(this);
                VoiceAdaptRunner.AdaptSummary summary = VoiceAdaptRunner.runAdaptation(
                        this, voiceName, gender, prompts, (pct, stage) -> {
                            sLastProgress = pct;
                            sLastStage = stage != null ? stage : "";
                            updateNotification(getString(R.string.vs_notif_building_pct, pct), pct, false);
                            Intent pIntent = new Intent(ACTION_ADAPT_PROGRESS);
                            pIntent.putExtra(EXTRA_PROGRESS, pct);
                            pIntent.putExtra(EXTRA_STAGE, stage);
                            LocalBroadcastManager.getInstance(this).sendBroadcast(pIntent);
                        });
                sLastProgress = 100;
                sLastStage = "done";
                sLastVoiceId = summary.voiceId;
                sLastAccepted = summary.acceptedUtterances;
                sLastF0Hz = summary.userF0MedianHz;
                Intent doneIntent = new Intent(ACTION_ADAPT_DONE);
                doneIntent.putExtra(EXTRA_VOICE_ID, summary.voiceId);
                doneIntent.putExtra(EXTRA_ACCEPTED, summary.acceptedUtterances);
                doneIntent.putExtra(EXTRA_REJECTED, summary.rejectedUtterances);
                doneIntent.putExtra(EXTRA_F0_HZ, summary.userF0MedianHz);
                LocalBroadcastManager.getInstance(this).sendBroadcast(doneIntent);
            } catch (Throwable t) {
                String msg = t.getMessage() != null ? t.getMessage() : "Adaptation failed";
                sLastError = msg;
                Intent errIntent = new Intent(ACTION_ADAPT_ERROR);
                errIntent.putExtra(EXTRA_ERROR, msg);
                LocalBroadcastManager.getInstance(this).sendBroadcast(errIntent);
            } finally {
                running.set(false);
                sRunning = false;
                releaseWakeLock();
                stopForegroundCompat();
                stopSelf(startId);
            }
        });

        return START_NOT_STICKY;
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        running.set(false);
        sRunning = false;
        sLastError = "Foreground service timed out";
        releaseWakeLock();
        stopForegroundCompat();
        stopSelf(startId);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        executor.shutdownNow();
        releaseWakeLock();
        super.onDestroy();
    }

    private void startForegroundCompat(Notification notif) {
        if (Build.VERSION.SDK_INT >= 35) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    @SuppressWarnings("deprecation")
    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(Service.STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.vs_notif_channel_adapt),
                        NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void updateNotification(String text, int progress, boolean indeterminate) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(text, progress, indeterminate));
        }
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification(String text, int progress, boolean indeterminate) {
        Intent openIntent = new Intent(this, VoiceStudioActivity.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, flags);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setContentTitle(getString(R.string.voice_studio_title))
                .setContentText(text)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(pi)
                .setOngoing(true)
                .setProgress(100, progress, indeterminate);
        return b.build();
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Fasih:VoiceAdapt");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(10 * 60 * 1000L);
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
    }
}
