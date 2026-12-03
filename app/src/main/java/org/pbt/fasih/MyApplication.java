package org.pbt.fasih;

import androidx.multidex.MultiDexApplication;
import android.content.Context;
import android.util.Log;
import com.google.android.material.color.DynamicColors;

public final class MyApplication extends MultiDexApplication {
    private static final String TAG = "ArabicTTS.MyApplication";

    public static void copyToClipboard(Context context, String label, String text) {
        CrashReporter.copyToClipboardDirect(context, label, text, false);
    }

    @Override
    public void onCreate() {
        super.onCreate();

        // Initialize comprehensive error and crash detection subsystem
        CrashReporter.initialize(this);
        FasihCache.setApp(this);
        Repository.initialize(this);
        FasihDiagnostics.recordPreviousNativeExit(this);

        DynamicColors.applyToActivitiesIfAvailable(this);
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES);
        
        // Run heavy asset extraction, repository initialization, and dictionary loading
        // in a dedicated background thread so process creation on the main UI thread
        // is instantaneous (<10ms), preventing any freeze in Android Settings or TalkBack.
        new Thread(() -> {
            // ONNX Runtime must be loaded before the RHVoice library; TTSEngine also makes sure of it.
            if (!NativeLibraries.ensureOnnxRuntime()) {
                CrashReporter.captureError(this, "PreloadOnnxRuntime", NativeLibraries.onnxRuntimeError());
            }
            try {
                AssetExtractor.copyAssets(this);
                Repository.preload(this);
                DictionaryManager.loadDefault(this);
                DictionaryManager.initEmojiAsync(this);
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "Background preloading completed successfully");
                }
            } catch (Throwable t) {
                Log.e(TAG, "Background initialization error", t);
            }
        }, "MyApplication-BgInit").start();
    }
}
