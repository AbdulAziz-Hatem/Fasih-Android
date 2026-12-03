package org.pbt.fasih;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.text.TextUtils;
import android.util.Log;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

public final class VoiceDownloadService extends Service {
    private static final String TAG = "Fasih.DownloadSvc";
    public static final String ACTION_START = "org.pbt.fasih.action.VOICE_DL_START";
    public static final String ACTION_PROMOTE = "org.pbt.fasih.action.VOICE_DL_PROMOTE";
    public static final String ACTION_CANCEL = "org.pbt.fasih.action.VOICE_DL_CANCEL";
    public static final String EXTRA_VOICE_ID = "extra_voice_id";

    private static final String CHANNEL_ID = "fasih_voice_downloads";
    private static final int MAX_CONCURRENT = 3;
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(MAX_CONCURRENT);
    private static final ConcurrentHashMap<String, TaskInfo> TASKS = new ConcurrentHashMap<>();
    private static final CopyOnWriteArraySet<Listener> LISTENERS = new CopyOnWriteArraySet<>();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile VoiceDownloadService sInstance = null;
    private static volatile int sForegroundNotifId = 0;
    private static volatile PowerManager.WakeLock sWakeLock = null;
    private static final Object WAKELOCK_SYNC = new Object();

    public interface Listener {
        void onDownloadStateChanged(TaskInfo task);
    }

    public static final class CancelReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (context == null || intent == null) {
                return;
            }
            String voiceId = intent.getStringExtra(EXTRA_VOICE_ID);
            if (!TextUtils.isEmpty(voiceId)) {
                cancelDownload(context, voiceId);
            }
        }
    }

    public static final class TaskInfo {
        public final String key;
        public final String voiceId;
        public final String langId;
        public final String displayName;
        public final boolean isUpdate;
        public final VoiceCatalogData.LanguageSpec langSpec;
        public final VoiceCatalogData.VoiceSpec voiceSpec;
        public final int notifId;
        public final AtomicBoolean cancelAtomic = new AtomicBoolean(false);
        public final AtomicBoolean submitted = new AtomicBoolean(false);
        public volatile int progress = 0;
        public volatile long downloadedBytes = 0L;
        public volatile long totalBytes = 0L;
        /** Download done; the voice is being unpacked and put in place. */
        public volatile boolean installing = false;
        /** Why the task failed (VoiceManagerHelper.FAIL_*), when it did. */
        public volatile int failureReason = 0;
        public volatile long requiredBytes = 0L;
        public volatile boolean queued = true;
        public volatile boolean backgrounded = false;
        public volatile boolean finished = false;
        public volatile boolean success = false;
        public volatile boolean cancelledFlag = false;
        public volatile Future<?> future = null;
        long lastNotifMs = 0L;
        int lastNotifPct = -1;
        long lastNotifyUiMs = 0L;
        int lastNotifyUiPct = -1;

        TaskInfo(Context ctx, VoiceCatalogData.LanguageSpec langSpec, VoiceCatalogData.VoiceSpec voiceSpec, boolean isUpdate) {
            this.langSpec = langSpec;
            this.voiceSpec = voiceSpec;
            this.langId = langSpec.id;
            this.voiceId = voiceSpec.id;
            this.key = normalizeKey(voiceSpec.id);
            String loc = null;
            if (ctx != null) {
                loc = VoiceCatalog.isArabicLocale(ctx)
                        ? (!TextUtils.isEmpty(voiceSpec.nameAr) ? voiceSpec.nameAr : voiceSpec.nameEn)
                        : voiceSpec.nameEn;
            }
            this.displayName = !TextUtils.isEmpty(loc) ? loc : (!TextUtils.isEmpty(voiceSpec.nameEn) ? voiceSpec.nameEn : voiceSpec.id);
            this.isUpdate = isUpdate;
            this.notifId = 10000 + Math.abs(this.key.hashCode() % 50000);
        }
    }

    public static void addListener(Listener l) {
        if (l != null) {
            LISTENERS.add(l);
        }
    }

    public static void removeListener(Listener l) {
        if (l != null) {
            LISTENERS.remove(l);
        }
    }

    private static String normalizeKey(String voiceId) {
        return voiceId == null ? "" : voiceId.trim().toLowerCase(Locale.ROOT);
    }

    public static TaskInfo getActiveTask(String voiceId) {
        if (TextUtils.isEmpty(voiceId)) {
            return null;
        }
        TaskInfo t = TASKS.get(normalizeKey(voiceId));
        if (t != null && !t.finished && !t.cancelledFlag) {
            return t;
        }
        return null;
    }

    public static TaskInfo startOrAttach(Context ctx, VoiceCatalogData.LanguageSpec langSpec, VoiceCatalogData.VoiceSpec voiceSpec, boolean isUpdate) {
        if (ctx == null || langSpec == null || voiceSpec == null) {
            return null;
        }
        String key = normalizeKey(voiceSpec.id);
        TaskInfo task;
        synchronized (TASKS) {
            TaskInfo existing = TASKS.get(key);
            if (existing != null && !existing.finished && !existing.cancelledFlag) {
                return existing;
            }
            task = new TaskInfo(ctx, langSpec, voiceSpec, isUpdate);
            TASKS.put(key, task);
        }
        Context app = ctx.getApplicationContext();
        Intent i = new Intent(app, VoiceDownloadService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_VOICE_ID, task.voiceId);
        try {
            app.startService(i);
        } catch (Throwable t) {
            task.backgrounded = true;
            startForegroundServiceCompat(app, i);
        }
        notifyListeners(task);
        return task;
    }

    public static void promoteToBackground(Context ctx, String voiceId) {
        if (ctx == null || TextUtils.isEmpty(voiceId)) {
            return;
        }
        TaskInfo task = getActiveTask(voiceId);
        if (task == null) {
            return;
        }
        task.backgrounded = true;
        Context app = ctx.getApplicationContext();
        Intent i = new Intent(app, VoiceDownloadService.class);
        i.setAction(ACTION_PROMOTE);
        i.putExtra(EXTRA_VOICE_ID, task.voiceId);
        startForegroundServiceCompat(app, i);
        notifyListeners(task);
    }

    public static void cancelDownload(Context ctx, String voiceId) {
        if (ctx == null || TextUtils.isEmpty(voiceId)) {
            return;
        }
        String key = normalizeKey(voiceId);
        TaskInfo task = TASKS.remove(key);
        Context app = ctx.getApplicationContext();
        int notifId = 10000 + Math.abs(key.hashCode() % 50000);
        if (task != null) {
            task.cancelAtomic.set(true);
            task.cancelledFlag = true;
            task.finished = true;
            notifId = task.notifId;
            if (task.future != null) {
                try {
                    task.future.cancel(true);
                } catch (Throwable ignored) {
                }
            }
            DownloadResilienceHelper.abortActiveConnection(task.cancelAtomic);
        }
        VoiceDownloadService svc = sInstance;
        if (svc != null) {
            svc.reconcileForegroundAfterRemoval(notifId);
        }
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(notifId);
        }
        if (task != null) {
            notifyListeners(task);
        }
    }

    private static void startForegroundServiceCompat(Context ctx, Intent i) {
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        ensureChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureChannel();
        if (intent == null) {
            reconcileForegroundAfterRemoval(0);
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        String voiceId = intent.getStringExtra(EXTRA_VOICE_ID);
        if (ACTION_CANCEL.equals(action)) {
            cancelDownload(this, voiceId);
            return START_NOT_STICKY;
        }
        if (ACTION_PROMOTE.equals(action)) {
            TaskInfo task = getActiveTask(voiceId);
            if (task != null) {
                task.backgrounded = true;
                ensureTaskStarted(task);
                startForegroundCompat(task.notifId, buildProgressNotification(task));
                refreshAllBackgroundNotifications();
            } else {
                TaskInfo anyBg = findAnyBackgroundTask();
                if (anyBg != null) {
                    startForegroundCompat(anyBg.notifId, buildProgressNotification(anyBg));
                } else {
                    startForegroundCompat(9999, buildSimplePlaceholderNotification());
                    stopForegroundCompat(true);
                    if (TASKS.isEmpty()) {
                        releaseWakeLock();
                        stopSelf();
                    }
                }
            }
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            TaskInfo task = getActiveTask(voiceId);
            if (task != null) {
                ensureTaskStarted(task);
                if (task.backgrounded) {
                    startForegroundCompat(task.notifId, buildProgressNotification(task));
                }
            } else if (TASKS.isEmpty()) {
                releaseWakeLock();
                stopSelf();
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) {
            sInstance = null;
        }
        sForegroundNotifId = 0;
        // Downloads that are still running keep their wake lock.
        if (TASKS.isEmpty()) {
            releaseWakeLock();
        }
        super.onDestroy();
    }

    private void ensureTaskStarted(final TaskInfo task) {
        if (task == null || !task.submitted.compareAndSet(false, true)) {
            return;
        }
        acquireWakeLock();
        final Context app = getApplicationContext();
        task.future = EXECUTOR.submit(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    if (task.cancelAtomic.get() || task.cancelledFlag) {
                        return;
                    }
                    task.queued = false;
                    notifyListeners(task);
                    updateTaskNotification(app, task, true);
                    ok = VoiceManagerHelper.installOrUpdateVoice(
                        app,
                        task.langSpec,
                        task.voiceSpec,
                        task.isUpdate,
                        task.cancelAtomic,
                        new VoiceManagerHelper.ProgressCallback() {
                            @Override
                            public void onProgress(int pct) {
                                if (task.cancelAtomic.get() || task.cancelledFlag || task.finished) {
                                    return;
                                }
                                task.progress = Math.max(0, Math.min(100, pct));
                                long now = System.currentTimeMillis();
                                if (task.progress != task.lastNotifyUiPct
                                        && (task.progress == 0 || task.progress >= 99
                                        || Math.abs(task.progress - task.lastNotifyUiPct) >= 1
                                        || now - task.lastNotifyUiMs >= 250L)) {
                                    task.lastNotifyUiPct = task.progress;
                                    task.lastNotifyUiMs = now;
                                    notifyListeners(task);
                                }
                                updateTaskNotification(app, task, false);
                            }

                            @Override
                            public void onBytes(long downloaded, long total) {
                                task.downloadedBytes = downloaded;
                                task.totalBytes = total;
                            }

                            @Override
                            public void onInstalling() {
                                if (task.cancelAtomic.get() || task.cancelledFlag || task.finished) {
                                    return;
                                }
                                task.installing = true;
                                notifyListeners(task);
                                updateTaskNotification(app, task, true);
                            }
                        }
                    );
                    if (!ok) {
                        task.failureReason = VoiceManagerHelper.lastFailure();
                        task.requiredBytes = VoiceManagerHelper.lastRequiredBytes();
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "Background install failed for " + task.voiceId, t);
                    ok = false;
                } finally {
                    finishTask(app, task, ok);
                }
            }
        });
    }

    private void finishTask(Context app, TaskInfo task, boolean ok) {
        if (task.cancelledFlag || task.cancelAtomic.get()) {
            TASKS.remove(task.key);
            reconcileForegroundAfterRemoval(task.notifId);
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(task.notifId);
            }
            return;
        }
        task.success = ok;
        if (ok) {
            task.progress = 100;
        }
        task.finished = true;
        TASKS.remove(task.key);

        reconcileForegroundAfterRemoval(task.notifId);
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(task.notifId);
            if (task.backgrounded) {
                nm.notify(task.notifId + 100000, buildCompletionNotification(app, task, ok));
            }
        }
        notifyListeners(task);
    }

    private void reconcileForegroundAfterRemoval(int removedNotifId) {
        TaskInfo next = findAnyBackgroundTask();
        if (next != null) {
            if (sForegroundNotifId == 0 || sForegroundNotifId == removedNotifId) {
                startForegroundCompat(next.notifId, buildProgressNotification(next));
            }
            refreshAllBackgroundNotifications();
            return;
        }
        if (sForegroundNotifId != 0) {
            sForegroundNotifId = 0;
            stopForegroundCompat(true);
        }
        if (TASKS.isEmpty()) {
            releaseWakeLock();
            stopSelf();
        }
    }

    private static TaskInfo findAnyBackgroundTask() {
        for (TaskInfo t : TASKS.values()) {
            if (t.backgrounded && !t.finished && !t.cancelledFlag) {
                return t;
            }
        }
        return null;
    }

    private void refreshAllBackgroundNotifications() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        for (TaskInfo t : TASKS.values()) {
            if (t.backgrounded && !t.finished && !t.cancelledFlag) {
                nm.notify(t.notifId, buildProgressNotification(t));
            }
        }
    }

    private static void updateTaskNotification(Context app, TaskInfo task, boolean force) {
        if (!task.backgrounded || task.finished || task.cancelledFlag) {
            return;
        }
        long now = System.currentTimeMillis();
        int pct = task.progress;
        if (!force && pct == task.lastNotifPct) {
            return;
        }
        if (!force && pct > 0 && pct < 99 && Math.abs(pct - task.lastNotifPct) < 2 && (now - task.lastNotifMs) < 500L) {
            return;
        }
        task.lastNotifPct = pct;
        task.lastNotifMs = now;
        VoiceDownloadService svc = sInstance;
        if (svc == null) {
            return;
        }
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(task.notifId, svc.buildProgressNotification(task));
        }
    }

    private Notification buildProgressNotification(TaskInfo task) {
        String title;
        String text = null;
        if (task.queued) {
            title = getString(task.isUpdate ? R.string.notif_waiting_update_voice : R.string.notif_waiting_download_voice, task.displayName);
        } else if (task.installing) {
            title = getString(task.isUpdate ? R.string.notif_installing_update : R.string.notif_installing_voice, task.displayName);
        } else if (task.isUpdate) {
            title = getString(R.string.notif_updating_voice_progress, task.displayName, task.progress);
        } else {
            title = getString(R.string.notif_downloading_voice_progress, task.displayName, task.progress);
        }
        if (!task.queued && !task.installing && task.downloadedBytes > 0L) {
            text = formatDownloadedBytes(this, task);
        }
        Intent openIntent = new Intent(this, VoiceDownloadActivity.class);
        openIntent.setData(Uri.parse("fasih://open/" + task.key));
        openIntent.putExtra(VoiceDownloadActivity.EXTRA_LANG_ID, task.langId);
        openIntent.putExtra(VoiceDownloadActivity.EXTRA_VOICE_ID, task.voiceId);
        openIntent.putExtra(VoiceDownloadActivity.EXTRA_IS_UPDATE, task.isUpdate);
        openIntent.putExtra(VoiceDownloadActivity.EXTRA_ATTACH_ONLY, true);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, task.notifId, openIntent, immutableFlags());

        Intent cancelIntent = new Intent(this, CancelReceiver.class);
        cancelIntent.setAction(ACTION_CANCEL);
        cancelIntent.setData(Uri.parse("fasih://cancel/" + task.key));
        cancelIntent.putExtra(EXTRA_VOICE_ID, task.voiceId);
        PendingIntent cancelPi = PendingIntent.getBroadcast(this, task.notifId, cancelIntent, immutableFlags());

        String cancelLabel = getString(task.isUpdate ? R.string.cancel_update_btn : R.string.cancel_download_btn);

        Notification.Builder nb = newBuilder(this)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle(title)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentText(text)
                .setProgress(100, task.progress, task.queued || task.installing)
                .setContentIntent(contentPi)
                .addAction(R.drawable.ic_m3_chip_close, cancelLabel, cancelPi);
        if (Build.VERSION.SDK_INT >= 31) {
            nb.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return nb.build();
    }

    private Notification buildCompletionNotification(Context app, TaskInfo task, boolean ok) {
        int strRes;
        if (ok) {
            strRes = task.isUpdate ? R.string.notif_update_complete_voice : R.string.notif_download_complete_voice;
        } else {
            strRes = task.isUpdate ? R.string.notif_update_failed_voice : R.string.notif_download_failed_voice;
        }
        String title = app.getString(strRes, task.displayName);
        String reason = ok ? null : failureMessage(app, task);
        Intent listIntent = new Intent(app, VoicesListActivity.class);
        listIntent.putExtra(VoicesListActivity.EXTRA_LANG_ID, task.langId);
        listIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(app, task.notifId + 100000, listIntent, immutableFlags());
        return newBuilder(app)
                .setSmallIcon(ok ? R.drawable.ic_check_circle : R.drawable.ic_download)
                .setContentTitle(title)
                .setContentText(reason)
                .setAutoCancel(true)
                .setOngoing(false)
                .setContentIntent(contentPi)
                .build();
    }

    private Notification buildSimplePlaceholderNotification() {
        return newBuilder(this)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle(getString(R.string.voice_downloading_generic))
                .setOngoing(false)
                .build();
    }

    @SuppressWarnings("deprecation")
    private static Notification.Builder newBuilder(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26) {
            return new Notification.Builder(ctx, CHANNEL_ID);
        }
        return new Notification.Builder(ctx);
    }

    private static int immutableFlags() {
        int f = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            f |= PendingIntent.FLAG_IMMUTABLE;
        }
        return f;
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.notif_channel_voice_downloads),
                        NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void startForegroundCompat(int id, Notification notif) {
        sForegroundNotifId = id;
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(id, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(id, notif);
        }
    }

    @SuppressWarnings("deprecation")
    private void stopForegroundCompat(boolean remove) {
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(remove ? Service.STOP_FOREGROUND_REMOVE : Service.STOP_FOREGROUND_DETACH);
        } else {
            stopForeground(remove);
        }
    }

    private void acquireWakeLock() {
        synchronized (WAKELOCK_SYNC) {
            try {
                if (sWakeLock == null) {
                    PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        sWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Fasih:VoiceDownload");
                        sWakeLock.setReferenceCounted(false);
                    }
                }
                if (sWakeLock != null && !sWakeLock.isHeld()) {
                    sWakeLock.acquire(30 * 60 * 1000L);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void releaseWakeLock() {
        synchronized (WAKELOCK_SYNC) {
            try {
                if (sWakeLock != null && sWakeLock.isHeld()) {
                    sWakeLock.release();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void notifyListeners(final TaskInfo task) {
        if (task == null || LISTENERS.isEmpty()) {
            return;
        }
        MAIN_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : LISTENERS) {
                    try {
                        l.onDownloadStateChanged(task);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    /** "45%، تم تحميل 14.5 من 32.2 ميغابايت", or only the downloaded amount when the size is unknown. */
    public static String formatDownloadedBytes(Context context, TaskInfo task) {
        String done = formatMegabytes(task.downloadedBytes);
        if (task.totalBytes > 0L) {
            return context.getString(R.string.dl_progress_bytes, task.progress, done, formatMegabytes(task.totalBytes));
        }
        return context.getString(R.string.dl_progress_bytes_unknown, done);
    }

    private static String formatMegabytes(long bytes) {
        return String.format(java.util.Locale.getDefault(), "%.1f", bytes / (1024.0 * 1024.0));
    }

    /** User-facing reason of a failed install. */
    public static String failureMessage(Context context, TaskInfo task) {
        switch (task.failureReason) {
            case VoiceManagerHelper.FAIL_NO_SPACE:
                long mb = Math.max(1L, (task.requiredBytes + 1024L * 1024L - 1L) / (1024L * 1024L));
                return context.getString(R.string.voice_install_no_space, String.valueOf(mb));
            case VoiceManagerHelper.FAIL_INSTALL:
                return context.getString(R.string.voice_install_failed);
            default:
                return context.getString(R.string.voice_download_failed);
        }
    }
}
