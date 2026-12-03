package org.pbt.fasih;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

public final class CatalogAutoRefreshHelper {
    private static final long MIN_INTERVAL_MS = 1200L;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile long sLastFetchMs = 0L;

    private CatalogAutoRefreshHelper() {
    }

    public static void refreshOnResume(Context context, Runnable onUpdated) {
        if (context == null || !VoiceCatalog.isNetworkAvailable(context)) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (sLastFetchMs != 0L && (now - sLastFetchMs) < MIN_INTERVAL_MS) {
            return;
        }
        sLastFetchMs = now;
        UnitsPackageHelper.refreshUnifiedCatalogAsync(context, wrapOnMainThread(onUpdated));
    }

    public static void refreshImmediate(Context context, Runnable onUpdated) {
        if (context == null || !VoiceCatalog.isNetworkAvailable(context)) {
            return;
        }
        sLastFetchMs = SystemClock.elapsedRealtime();
        UnitsPackageHelper.refreshUnifiedCatalogAsync(context, wrapOnMainThread(onUpdated));
    }

    private static Runnable wrapOnMainThread(final Runnable onUpdated) {
        if (onUpdated == null) {
            return null;
        }
        return new Runnable() {
            @Override
            public void run() {
                MAIN_HANDLER.post(onUpdated);
            }
        };
    }
}
