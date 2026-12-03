package org.pbt.fasih;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.InputStream;
import java.util.List;
import java.util.Locale;

/** Crash-report helpers kept apart from FasihCache so that class never references API 28+/30+ types. */
public final class FasihDiagnostics {
    private FasihDiagnostics() {
    }

    // ------------------------------------------------------- crash reporting

    public static String appVersionLabel(Context context) {
        Context ctx = context != null ? context : FasihCache.app();
        try {
            if (ctx != null) {
                PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
                return pi.versionName + " (" + code + ")";
            }
        } catch (Throwable ignored) {
        }
        return "1.0 (1)";
    }

    /**
     * Android 11+ keeps the reason of the previous process exit. Native crashes and ANRs never
     * reach the Java uncaught-exception handler, so without this they leave no report at all.
     * A native crash or ANR of the installed build that was not reported yet becomes a pending
     * report, which the crash reporter copies when the next activity is created.
     */
    public static void recordPreviousNativeExit(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 30) {
            return;
        }
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                return;
            }
            List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(context.getPackageName(), 0, 5);
            if (list == null || list.isEmpty()) {
                return;
            }
            // Only exits of the build installed now: a crash of an older version, fixed by an update,
            // must never be reported again.
            long installedAt = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).lastUpdateTime;
            SharedPreferences prefs = context.getSharedPreferences("fasih_exit_info", Context.MODE_PRIVATE);
            long lastSeen = Math.max(prefs.getLong("last_seen_ts", 0L), installedAt);
            ApplicationExitInfo report = null;
            for (ApplicationExitInfo info : list) {
                if (info == null || info.getTimestamp() <= lastSeen) {
                    continue;
                }
                int reason = info.getReason();
                if ((reason == ApplicationExitInfo.REASON_CRASH_NATIVE || reason == ApplicationExitInfo.REASON_ANR)
                        && (report == null || info.getTimestamp() > report.getTimestamp())) {
                    report = info;
                }
            }
            if (report == null) {
                return;
            }
            prefs.edit().putLong("last_seen_ts", report.getTimestamp()).apply();
            StringBuilder sb = new StringBuilder();
            sb.append("========================================\n");
            sb.append("Fasih - ERROR REPORT\n");
            sb.append("========================================\n");
            sb.append("Type: ").append(report.getReason() == ApplicationExitInfo.REASON_ANR ? "ANR" : "NATIVE_CRASH").append('\n');
            sb.append("Time: ").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new java.util.Date(report.getTimestamp()))).append('\n');
            sb.append("Process: ").append(report.getProcessName()).append('\n');
            sb.append("App Version: ").append(appVersionLabel(context)).append('\n');
            sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
            sb.append("Android Version: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
            sb.append(CrashReporter.voiceLine(context));
            sb.append("ABI: ").append(Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "").append('\n');
            sb.append("Description: ").append(report.getDescription()).append('\n');
            sb.append("----------------------------------------\n");
            InputStream in = null;
            try {
                in = report.getTraceInputStream();
                if (in != null) {
                    byte[] buf = new byte[8192];
                    int total = 0;
                    StringBuilder trace = new StringBuilder();
                    int n;
                    while ((n = in.read(buf)) > 0 && total < 24000) {
                        // Native tombstones are protobuf; keep only the printable text parts.
                        for (int i = 0; i < n; i++) {
                            int c = buf[i] & 0xff;
                            if (c == '\n' || c == '\t' || (c >= 32 && c < 127)) {
                                trace.append((char) c);
                            } else if (trace.length() > 0 && trace.charAt(trace.length() - 1) != ' ') {
                                trace.append(' ');
                            }
                        }
                        total += n;
                    }
                    sb.append(trace).append('\n');
                }
            } catch (Throwable ignored) {
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
            sb.append("========================================\n");
            CrashReporterHelper.savePending(context, android.preference.PreferenceManager.getDefaultSharedPreferences(context), sb.toString());
            ErrorReportHelper.notifyError(context);
        } catch (Throwable ignored) {
        }
    }
}
