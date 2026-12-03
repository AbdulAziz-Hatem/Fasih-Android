package org.pbt.fasih;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/** Shows a toast from any thread, using the application context. */
public final class UiToastHelper {
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private UiToastHelper() {
    }

    public static void show(Context context, final int messageRes, final int duration) {
        if (context == null) {
            return;
        }
        final Context appContext = context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showNow(appContext, messageRes, duration);
        } else {
            MAIN_HANDLER.post(() -> showNow(appContext, messageRes, duration));
        }
    }

    public static void showNow(Context context, int messageRes, int duration) {
        try {
            Toast.makeText(context, messageRes, duration).show();
        } catch (Throwable ignored) {
        }
    }
}
