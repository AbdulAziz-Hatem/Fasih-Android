package org.pbt.fasih;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

public final class CrashReporterHelper {
    private static final long FALLBACK_VERSION_CODE = 1L;
    /** A report is bound to the exact installed build; this only drops reports left unseen for a day. */
    private static final long MAX_PENDING_AGE_MS = 24L * 60L * 60L * 1000L;
    private static final String PREF_LAST_COPIED_HASH = "last_copied_crash_hash";
    private static final String PREF_LAST_COPIED_VERSION_CODE = "last_copied_crash_version_code";
    private static final String PREF_PENDING_CRASH = "pending_crash_report_payload";
    private static final String PREF_PENDING_VERSION_CODE = "pending_crash_version_code";
    private static final String PREF_PENDING_UPDATE_TIME = "pending_crash_update_time";
    private static final String PREF_PENDING_TIMESTAMP_MS = "pending_crash_timestamp_ms";
    private static final String TAG = "CrashReporter";

    private CrashReporterHelper() {
    }

    public static String consumeValidPending(Context context, SharedPreferences prefs) {
        if (prefs == null) {
            return null;
        }
        String payload = prefs.getString(PREF_PENDING_CRASH, null);
        long savedVersion = prefs.getLong(PREF_PENDING_VERSION_CODE, -1L);
        long savedUpdateTime = prefs.getLong(PREF_PENDING_UPDATE_TIME, -1L);
        long savedTimestamp = prefs.getLong(PREF_PENDING_TIMESTAMP_MS, -1L);

        boolean hadAny = (payload != null)
                || prefs.contains(PREF_PENDING_VERSION_CODE)
                || prefs.contains(PREF_PENDING_UPDATE_TIME)
                || prefs.contains(PREF_PENDING_TIMESTAMP_MS);
        if (hadAny) {
            prefs.edit()
                    .remove(PREF_PENDING_CRASH)
                    .remove(PREF_PENDING_VERSION_CODE)
                    .remove(PREF_PENDING_UPDATE_TIME)
                    .remove(PREF_PENDING_TIMESTAMP_MS)
                    .commit();
        }
        if (payload == null || payload.isEmpty()) {
            return null;
        }

        long currentVersion = getCurrentVersionCode(context);
        long currentUpdateTime = getLastUpdateTime(context);
        long now = System.currentTimeMillis();

        if (savedVersion <= 0L || savedVersion != currentVersion) {
            Log.i(TAG, "Discarding stale pending crash report from versionCode=" + savedVersion);
            return null;
        }
        if (savedUpdateTime <= 0L || currentUpdateTime <= 0L || savedUpdateTime != currentUpdateTime) {
            Log.i(TAG, "Discarding stale pending crash report from previous install updateTime=" + savedUpdateTime);
            return null;
        }
        if (savedTimestamp <= 0L || (now - savedTimestamp) < 0L || (now - savedTimestamp) > MAX_PENDING_AGE_MS) {
            Log.i(TAG, "Discarding aged pending crash report ageMs=" + (now - savedTimestamp));
            return null;
        }
        if (!markErrorIfNew(context, prefs, reportKey(payload))) {
            return null;
        }
        return payload;
    }

    /** What identifies an error: its report without the time, so the same error is shown once. */
    public static int reportKey(String report) {
        if (report == null) {
            return 0;
        }
        StringBuilder sb = new StringBuilder(report.length());
        for (String line : report.split("\n")) {
            if (!line.startsWith("Time: ") && !line.startsWith("Thread: ")) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString().hashCode();
    }

    /** True when this error was already shown to the user in this version of the app. */
    public static boolean isReported(Context context, SharedPreferences prefs, int key) {
        if (prefs == null) {
            return false;
        }
        return key == prefs.getInt(PREF_LAST_COPIED_HASH, 0)
                && getCurrentVersionCode(context) == prefs.getLong(PREF_LAST_COPIED_VERSION_CODE, -1L);
    }

    public static long getCurrentVersionCode(Context context) {
        if (context == null) {
            return FALLBACK_VERSION_CODE;
        }
        try {
            PackageManager pm = context.getPackageManager();
            if (pm != null) {
                PackageInfo pi = pm.getPackageInfo(context.getPackageName(), 0);
                if (pi != null) {
                    if (Build.VERSION.SDK_INT >= 28) {
                        return pi.getLongVersionCode();
                    }
                    return (long) pi.versionCode;
                }
            }
        } catch (Throwable ignored) {
        }
        return FALLBACK_VERSION_CODE;
    }

    private static long getLastUpdateTime(Context context) {
        if (context == null) {
            return -1L;
        }
        try {
            PackageManager pm = context.getPackageManager();
            if (pm != null) {
                PackageInfo pi = pm.getPackageInfo(context.getPackageName(), 0);
                if (pi != null) {
                    return pi.lastUpdateTime;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    public static boolean markErrorIfNew(Context context, SharedPreferences prefs, int errorHash) {
        if (prefs == null) {
            return true;
        }
        long currentVersion = getCurrentVersionCode(context);
        int lastHash = prefs.getInt(PREF_LAST_COPIED_HASH, 0);
        long lastVer = prefs.getLong(PREF_LAST_COPIED_VERSION_CODE, -1L);
        if (errorHash == lastHash && currentVersion == lastVer) {
            return false;
        }
        prefs.edit()
                .putInt(PREF_LAST_COPIED_HASH, errorHash)
                .putLong(PREF_LAST_COPIED_VERSION_CODE, currentVersion)
                .apply();
        return true;
    }

    public static void savePending(Context context, SharedPreferences prefs, String payload) {
        if (prefs == null || payload == null || payload.isEmpty()) {
            return;
        }
        long currentVersion = getCurrentVersionCode(context);
        long currentUpdateTime = getLastUpdateTime(context);
        long now = System.currentTimeMillis();
        prefs.edit()
                .putString(PREF_PENDING_CRASH, payload)
                .putLong(PREF_PENDING_VERSION_CODE, currentVersion)
                .putLong(PREF_PENDING_UPDATE_TIME, currentUpdateTime)
                .putLong(PREF_PENDING_TIMESTAMP_MS, now)
                .commit();
    }
}
