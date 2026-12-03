package org.pbt.fasih;

import android.app.Activity;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.preference.PreferenceManager;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Crash and error reports.
 * - Catches unhandled exceptions on every thread; other code reports caught errors.
 * - Formats the report (type, time, app version, device, Android version, voices, stack trace).
 * - Each new error is saved and shown once: in one of the app's screens a dialog copies the
 *   report to the clipboard and offers to send it ({@link ErrorReportHelper}); from the
 *   background (the engine speaking for another app) a notification opens that dialog. Nothing
 *   is copied to the clipboard while the user is in another app.
 */
public final class CrashReporter {

    private static final String TAG = "CrashReporter";
    private static final String PREF_PENDING_CRASH = "pending_crash_report_payload";
    private static final String PREF_LAST_COPIED_HASH = "last_copied_crash_hash";

    // Ensures we only copy once per crash cascade
    private static final AtomicBoolean HAS_COPIED_CRASH_ONCE = new AtomicBoolean(false);

    /** A report taken from the saved one while a screen was being created; its dialog shows once it is visible. */
    private static volatile String dialogReport;

    /** The app's screen in front of the user, if any. */
    private static volatile java.lang.ref.WeakReference<Activity> resumedActivity;

    private static volatile boolean isInitialized = false;

    private CrashReporter() {}

    /**
     * Initializes global uncaught exception handling and activity lifecycle hooks.
     */
    public static void initialize(Application app) {
        if (isInitialized || app == null) return;
        isInitialized = true;

        final Thread.UncaughtExceptionHandler defaultHandler = Thread.getDefaultUncaughtExceptionHandler();

        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                handleUncaughtException(app, thread, throwable);
            } catch (Throwable t) {
                Log.e(TAG, "Failed in custom uncaught exception handler", t);
            } finally {
                if (defaultHandler != null) {
                    defaultHandler.uncaughtException(thread, throwable);
                }
            }
        });

        // Register Activity Lifecycle Callbacks to flush any pending crash report when app comes to foreground
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                // As early as possible: an app that crashes while opening never reaches onResume.
                flushPendingCrashReport(activity);
            }

            @Override
            public void onActivityStarted(Activity activity) {}

            @Override
            public void onActivityResumed(Activity activity) {
                if (ErrorReportHelper.canShowOn(activity)) {
                    resumedActivity = new java.lang.ref.WeakReference<>(activity);
                    if (dialogReport == null) {
                        flushPendingCrashReport(activity);       // an error saved while this screen was open
                    }
                    String report = dialogReport;
                    if (report != null) {
                        dialogReport = null;
                        ErrorReportHelper.showDialog(activity, report);
                    }
                }
            }

            @Override
            public void onActivityPaused(Activity activity) {
                java.lang.ref.WeakReference<Activity> current = resumedActivity;
                if (current != null && current.get() == activity) {
                    resumedActivity = null;
                }
            }

            @Override
            public void onActivityStopped(Activity activity) {}

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle outState) {}

            @Override
            public void onActivityDestroyed(Activity activity) {}
        });
    }

    /**
     * Internal handler for unexpected crashes / unhandled exceptions.
     */
    private static void handleUncaughtException(Context context, Thread thread, Throwable throwable) {
        String report = formatErrorReport(context, "UNEXPECTED_CRASH", thread != null ? thread.getName() : "Unknown", throwable);
        Log.e(TAG, report, throwable);
        if (!HAS_COPIED_CRASH_ONCE.compareAndSet(false, true)) {
            return;                                              // one report per crash cascade
        }
        // Saved at once (the process is about to die); shown when the app is opened, or from the notification.
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
        if (!CrashReporterHelper.isReported(context, prefs, CrashReporterHelper.reportKey(report))) {
            savePendingCrashReport(context, report);
            ErrorReportHelper.notifyError(context);
        }
    }

    /**
     * General error capture method for critical try-catch blocks across the app.
     * Each new error is reported once.
     */
    public static void captureError(Context context, String source, Throwable throwable) {
        if (context == null || throwable == null) return;
        String report = formatErrorReport(context, "CAUGHT_ERROR: " + source, Thread.currentThread().getName(), throwable);
        Log.e(TAG, report, throwable);
        report(context, report);
    }

    /** Reports an error that is not an exception (a failed start, an engine with no voices). */
    public static void reportProblem(Context context, String source, String details) {
        if (context == null) return;
        String report = formatErrorReport(context, "PROBLEM: " + source, Thread.currentThread().getName(),
                new IllegalStateException(details));
        Log.e(TAG, report);
        report(context, report);
    }

    /**
     * A new error: its dialog at once when one of the app's screens is in front, otherwise saved
     * and announced by a notification. An error already reported is not reported again.
     */
    private static void report(Context context, String report) {
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app);
        if (CrashReporterHelper.isReported(app, prefs, CrashReporterHelper.reportKey(report))) {
            return;
        }
        savePendingCrashReport(app, report);
        new Handler(Looper.getMainLooper()).post(() -> {
            java.lang.ref.WeakReference<Activity> ref = resumedActivity;
            Activity front = ref != null ? ref.get() : null;
            if (ErrorReportHelper.canShowOn(front)) {
                flushPendingCrashReport(front);
                String shown = dialogReport;
                if (shown != null) {
                    dialogReport = null;
                    ErrorReportHelper.showDialog(front, shown);
                }
            } else {
                ErrorReportHelper.notifyError(app);
            }
        });
    }

    /**
     * Copies text to the Android Clipboard, handling MainLooper threading safely.
     */
    public static void copyToClipboardDirect(Context context, String label, String text, boolean showToast) {
        if (context == null || text == null) return;
        Runnable copyRunnable = () -> {
            try {
                ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    ClipData clip = ClipData.newPlainText(label, text);
                    clipboard.setPrimaryClip(clip);
                    if (showToast && context instanceof Activity) {
                        Toast.makeText(context, R.string.msg_error_report_copied, Toast.LENGTH_SHORT).show();
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "Could not write to clipboard directly: " + t.getMessage());
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            copyRunnable.run();
        } else {
            new Handler(Looper.getMainLooper()).post(copyRunnable);
        }
    }

    /**
     * Formats a comprehensive diagnostic report.
     */
    private static String formatErrorReport(Context context, String errorType, String threadName, Throwable throwable) {
        StringBuilder sb = new StringBuilder();
        String timestamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());

        sb.append("========================================\n");
        sb.append("🔴 Fasih - ERROR REPORT\n");
        sb.append("========================================\n");
        sb.append("Type: ").append(errorType).append("\n");
        sb.append("Time: ").append(timestamp).append("\n");
        sb.append("Thread: ").append(threadName).append("\n");
        sb.append("App Version: ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        sb.append("Android Version: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append(voiceLine(context));
        sb.append("----------------------------------------\n");
        sb.append("Exception: ").append(throwable != null ? throwable.getClass().getName() : "null").append("\n");
        sb.append("Message: ").append(throwable != null ? throwable.getMessage() : "null").append("\n");
        sb.append("----------------------------------------\n");
        sb.append("Stack Trace:\n");
        if (throwable != null) {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            throwable.printStackTrace(pw);
            sb.append(sw.toString());
        } else {
            sb.append("No stack trace available.\n");
        }
        sb.append("========================================\n");
        return sb.toString();
    }

    /** "Voice: Jamal (Compact) | Secondary: Bdl", the voices in use when the error happened. */
    static String voiceLine(Context context) {
        if (context == null) {
            return "";
        }
        try {
            return "Voice: " + VoiceSelectorHelper.getDefaultPrimaryVoice(context)
                    + " | Secondary: " + VoiceSelectorHelper.resolveSecondaryVoice(context) + "\n";
        } catch (Throwable t) {
            return "";
        }
    }

    private static void savePendingCrashReport(Context context, String report) {
        if (context == null || report == null) return;
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
            CrashReporterHelper.savePending(context, prefs, report);
        } catch (Throwable ignored) {}
    }

    /**
     * Takes the saved report, if any, when one of the app's screens opens: it is copied to the
     * clipboard (the user is in the app now) and its dialog shows once the screen is visible.
     * Reports from a previous install, or left unseen for a day, are dropped.
     */
    private static void flushPendingCrashReport(Activity activity) {
        if (!ErrorReportHelper.canShowOn(activity)) return;
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity.getApplicationContext());
            String pending = CrashReporterHelper.consumeValidPending(activity, prefs);
            if (pending != null && !pending.isEmpty()) {
                copyToClipboardDirect(activity, "Fasih error report", pending, false);
                dialogReport = pending;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Error flushing pending crash report", t);
        }
    }
}
