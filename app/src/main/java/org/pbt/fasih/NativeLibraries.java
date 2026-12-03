package org.pbt.fasih;

import android.util.Log;

/**
 * Loads ONNX Runtime once, before the RHVoice library, so the two never resolve each other's
 * symbols. Safe to call from any thread; the first caller does the work.
 */
final class NativeLibraries {
    private static final String TAG = "Fasih.NativeLibraries";
    private static boolean onnxRuntimeLoaded;
    private static Throwable onnxRuntimeError;

    private NativeLibraries() {
    }

    /** Loads ONNX Runtime if it is not loaded yet; returns false when it could not be loaded. */
    static synchronized boolean ensureOnnxRuntime() {
        if (onnxRuntimeLoaded) {
            return true;
        }
        if (onnxRuntimeError != null) {
            return false;
        }
        try {
            System.loadLibrary("onnxruntime");
            System.loadLibrary("onnxruntime4j_jni");
            onnxRuntimeLoaded = true;
        } catch (Throwable t) {
            onnxRuntimeError = t;
            Log.e(TAG, "Failed to load onnxruntime", t);
        }
        return onnxRuntimeLoaded;
    }

    /** The load failure, if loading was tried and failed. */
    static synchronized Throwable onnxRuntimeError() {
        return onnxRuntimeError;
    }
}
