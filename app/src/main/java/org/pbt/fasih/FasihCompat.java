package org.pbt.fasih;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;

import java.util.Map;

/** Small helpers for APIs that do not exist on every Android version the app supports (API 21+). */
public final class FasihCompat {
    private FasihCompat() {
    }

    /** Map.getOrDefault only exists from Android 7.0 (API 24). */
    public static Object getOrDefault(Map map, Object key, Object fallback) {
        if (map == null) {
            return fallback;
        }
        Object v = map.get(key);
        if (v != null || map.containsKey(key)) {
            return v;
        }
        return fallback;
    }

    /**
     * Same answer as before on Android 6.0+, but ConnectivityManager.getActiveNetwork() only
     * exists from API 23, so on Android 5.x the old code always reported "no internet".
     */
    public static boolean isNetworkAvailable(Context context) {
        if (context == null) {
            return false;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return true;
            }
            if (Build.VERSION.SDK_INT >= 23) {
                return Api23.hasInternet(cm);
            }
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Throwable t) {
            return false;
        }
    }

    private static final class Api23 {
        static boolean hasInternet(ConnectivityManager cm) {
            Network n = cm.getActiveNetwork();
            if (n == null) {
                return false;
            }
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        }
    }
}
