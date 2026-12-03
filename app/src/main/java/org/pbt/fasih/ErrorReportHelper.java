package org.pbt.fasih;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * Tells the user about an error and helps them send its report to the team.
 *
 * <p>In one of the app's screens, a dialog says that the report was copied to the clipboard and
 * offers to send it by e-mail or to the support account on Telegram, both with the report filled
 * in. When the error happens while the user is in another app (the engine speaking for a screen
 * reader), a notification says so and opens the same dialog: nothing is copied to the clipboard
 * behind the user's back, and the dialog shows once per error.</p>
 */
public final class ErrorReportHelper {
    private static final String TAG = "ErrorReportHelper";

    static final String SUPPORT_EMAIL = "planetblindtec@gmail.com";
    static final String SUPPORT_TELEGRAM = "https://t.me/PlanetBlindTech";

    private static final String CHANNEL_ID = "fasih_errors";
    private static final int NOTIFICATION_ID = 7301;
    /** A Telegram message holds 4096 characters; a little is kept free for safety. */
    private static final int TELEGRAM_LIMIT = 4000;

    private static volatile boolean dialogShowing;

    private ErrorReportHelper() {
    }

    static boolean isDialogShowing() {
        return dialogShowing;
    }

    /** Shows the error notification; tapping it opens the error dialog. */
    static void notifyError(Context context) {
        if (context == null) {
            return;
        }
        try {
            Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != PackageManager.PERMISSION_GRANTED) {
                return;                                          // shown when the app is opened instead
            }
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            Notification.Builder builder;
            if (Build.VERSION.SDK_INT >= 26) {
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                            app.getString(R.string.notif_channel_errors), NotificationManager.IMPORTANCE_DEFAULT));
                }
                builder = new Notification.Builder(app, CHANNEL_ID);
            } else {
                builder = legacyBuilder(app);
            }
            Intent open = new Intent(app, ErrorReportActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent tap = PendingIntent.getActivity(app, NOTIFICATION_ID, open, flags);
            Notification notification = builder
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(app.getString(R.string.error_dialog_title))
                    .setContentText(app.getString(R.string.error_notification_text))
                    .setContentIntent(tap)
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIFICATION_ID, notification);
        } catch (Throwable t) {
            Log.w(TAG, "Could not show the error notification", t);
        }
    }

    @SuppressWarnings("deprecation")
    private static Notification.Builder legacyBuilder(Context context) {
        return new Notification.Builder(context);
    }

    static void cancelNotification(Context context) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(NOTIFICATION_ID);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Whether the error dialog can be shown over {@code activity} (one of the app's own screens). */
    static boolean canShowOn(Activity activity) {
        return activity instanceof AppCompatActivity && !activity.isFinishing()
                && (Build.VERSION.SDK_INT < 17 || !activity.isDestroyed());
    }

    /**
     * The error dialog for {@code report}, which the caller has already copied to the clipboard:
     * "send by e-mail", "support on Telegram", "OK".
     */
    static void showDialog(final Activity activity, final String report) {
        if (!canShowOn(activity) || report == null) {
            finishIfHost(activity);
            return;
        }
        try {
            cancelNotification(activity);
            int pad = dp(activity, 24);
            LinearLayout box = new LinearLayout(activity);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(pad, dp(activity, 8), pad, 0);

            TextView message = new TextView(activity);
            message.setText(R.string.error_dialog_message);
            message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            box.addView(message, matchWidth(activity, 16));

            MaterialButton email = new MaterialButton(activity);
            email.setText(R.string.error_send_email);
            box.addView(email, matchWidth(activity, 8));

            MaterialButton telegram = new MaterialButton(activity);
            telegram.setText(R.string.error_telegram_support);
            box.addView(telegram, matchWidth(activity, 8));

            MaterialButton ok = new MaterialButton(activity);
            ok.setText(R.string.ok);
            box.addView(ok, matchWidth(activity, 8));

            final AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.error_dialog_title)
                    .setView(box)
                    .create();
            email.setOnClickListener(v -> {
                dialog.dismiss();
                sendEmail(activity, report);
            });
            telegram.setOnClickListener(v -> {
                dialog.dismiss();
                openTelegram(activity, report);
            });
            ok.setOnClickListener(v -> dialog.dismiss());
            dialog.setOnDismissListener(d -> {
                dialogShowing = false;
                finishIfHost(activity);
            });
            dialogShowing = true;
            dialog.show();
        } catch (Throwable t) {
            Log.w(TAG, "Could not show the error dialog", t);
            dialogShowing = false;
            finishIfHost(activity);
        }
    }

    private static void finishIfHost(Activity activity) {
        if (activity instanceof ErrorReportActivity && !activity.isFinishing()) {
            activity.finish();
        }
    }

    /** The message sent to the team: a line for the user, then the whole report. */
    private static String messageBody(Context context, String report) {
        return context.getString(R.string.error_report_intro) + "\n\n\n" + report;
    }

    private static void sendEmail(Activity activity, String report) {
        String subject = activity.getString(R.string.error_email_subject, BuildConfig.VERSION_NAME);
        String body = messageBody(activity, report);
        Intent intent = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + SUPPORT_EMAIL
                + "?subject=" + Uri.encode(subject) + "&body=" + Uri.encode(body)));
        intent.putExtra(Intent.EXTRA_EMAIL, new String[]{SUPPORT_EMAIL});
        intent.putExtra(Intent.EXTRA_SUBJECT, subject);
        intent.putExtra(Intent.EXTRA_TEXT, body);
        try {
            activity.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity, R.string.error_no_email_app, Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Log.w(TAG, "Could not open the e-mail app", t);
        }
    }

    private static void openTelegram(Activity activity, String report) {
        String draft = messageBody(activity, report);
        if (draft.length() > TELEGRAM_LIMIT) {
            // The whole report stays in the clipboard; the rest is pasted as a second message.
            String rest = "\n\n" + activity.getString(R.string.error_report_continued);
            draft = draft.substring(0, Math.max(0, TELEGRAM_LIMIT - rest.length())) + rest;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW,
                Uri.parse(SUPPORT_TELEGRAM + "?text=" + Uri.encode(draft)));
        try {
            activity.startActivity(intent);
        } catch (Throwable t) {
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SUPPORT_TELEGRAM)));
            } catch (Throwable ignored) {
            }
        }
    }

    private static LinearLayout.LayoutParams matchWidth(Context context, int topMarginDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(context, topMarginDp);
        return params;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
