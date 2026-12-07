package org.pbt.fasih;

import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.text.TextUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Runs on-device C++/NDK speaker adaptation (Diagonal CMLLR + Bounded MAP) starting from the
 * bundled Zayd HTS voice, then verifies output integrity with a local golden-sentence synthesis check.
 */
public final class VoiceAdaptRunner {
    private static final String GOLDEN_TEST_SENTENCE =
            "السَّلَامُ عَلَيْكُمْ، هَذَا اخْتِبَارٌ لِصَوْتِي الْجَدِيدِ فِي مُحَرِّكِ فَصِيحْ.";

    public interface Callback {
        void onProgress(int percent, String stage);
    }

    public static final class AdaptSummary {
        public final String voiceId;
        public final int acceptedUtterances;
        public final int rejectedUtterances;
        public final double userF0MedianHz;
        public final double durScale;

        public AdaptSummary(String voiceId, int acceptedUtterances, int rejectedUtterances,
                            double userF0MedianHz, double durScale) {
            this.voiceId = voiceId;
            this.acceptedUtterances = acceptedUtterances;
            this.rejectedUtterances = rejectedUtterances;
            this.userF0MedianHz = userF0MedianHz;
            this.durScale = durScale;
        }
    }

    private VoiceAdaptRunner() {
    }

    /** Sanitizes user voice name into a safe ASCII folder/engine ID. */
    public static String sanitizeVoiceId(String rawName) {
        if (rawName == null) {
            return "MyVoice";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rawName.length(); i++) {
            char c = rawName.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        String cleaned = sb.toString();
        if (cleaned.length() < 2 || !Character.isLetter(cleaned.charAt(0))) {
            return "MyVoice";
        }
        if (cleaned.length() > 24) {
            return cleaned.substring(0, 24);
        }
        return cleaned;
    }

    /** Returns true if thermal headroom is severely constrained on Android 11+. */
    public static boolean isDeviceThermallyStressed(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || context == null) {
            return false;
        }
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                float headroom = pm.getThermalHeadroom(30);
                return !Float.isNaN(headroom) && headroom < 0.15f;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static AdaptSummary runAdaptation(
            Context context,
            String requestedName,
            String gender,
            List<VoiceStudioPrompt> prompts,
            Callback callback) throws Exception {
        Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        if (isDeviceThermallyStressed(appCtx)) {
            throw new IllegalStateException("DEVICE_TOO_HOT");
        }

        if (callback != null) callback.onProgress(2, "preparing_assets");
        AssetExtractor.copyAssets(appCtx);

        File dataDir = VoiceCatalog.getDataDir(appCtx);
        if (dataDir == null) {
            throw new IllegalStateException("Data directory unavailable");
        }
        File baseVoiceDir = new File(dataDir, "voices/Arabic/Zayd");
        File baseVoiceData = new File(baseVoiceDir, "24000/voice.data");
        if (!baseVoiceData.isFile()) {
            throw new IllegalStateException("Bundled Zayd base voice not found at " + baseVoiceData);
        }

        List<String> wavPaths = new ArrayList<>();
        List<VoiceStudioPrompt> recordedPrompts = new ArrayList<>();
        for (VoiceStudioPrompt p : prompts) {
            if (VoiceStudioStorage.hasRecording(appCtx, p.id)) {
                wavPaths.add(VoiceStudioStorage.getWavFile(appCtx, p.id).getAbsolutePath());
                recordedPrompts.add(p);
            }
        }
        if (recordedPrompts.size() < 5) {
            throw new IllegalStateException("At least 5 recorded sentences are required");
        }

        String safeId = resolveNonCatalogVoiceId(appCtx, requestedName);
        String safeGender = "female".equalsIgnoreCase(gender) ? "female" : "male";
        File outVoiceDir = new File(dataDir, "voices/Arabic/" + safeId);
        // Stage in a hidden sibling directory outside voices/ so pre-existing custom voices
        // remain intact if build or golden verification fails.
        File stagingDir = new File(dataDir, ".adapt_staging/" + safeId);
        deleteRecursive(stagingDir);

        String[] packedLabels = new String[recordedPrompts.size()];
        TTSEngine engine = null;
        try {
            if (callback != null) callback.onProgress(5, "extracting_labels");
            List<String> resPaths = VoiceCatalog.buildDynamicResourcePaths(appCtx);
            engine = new TTSEngine("", Config.getDir(appCtx).getAbsolutePath(), resPaths, "", CoreLogger.instance);

            for (int i = 0; i < recordedPrompts.size(); i++) {
                String text = recordedPrompts.get(i).text;
                String prepped = FasihPrepHelper.pausalEnding(FasihPrepHelper.markWasl(text));
                String[] labs = engine.extractLabels(prepped, "Zayd");
                if (labs == null || labs.length == 0) {
                    throw new IllegalStateException("Label extraction returned empty for prompt " + recordedPrompts.get(i).id);
                }
                StringBuilder joined = new StringBuilder();
                for (int j = 0; j < labs.length; j++) {
                    if (j > 0) joined.append('\n');
                    joined.append(labs[j]);
                }
                packedLabels[i] = joined.toString();
            }

            String[] wavArr = wavPaths.toArray(new String[0]);
            String rawResult = engine.adaptVoice(
                    baseVoiceDir.getAbsolutePath(),
                    stagingDir.getAbsolutePath(),
                    safeId,
                    safeGender,
                    wavArr,
                    packedLabels,
                    (pct, stage) -> {
                        if (callback != null) {
                            int scaled = 10 + Math.round(pct * 0.80f);
                            callback.onProgress(scaled, stage);
                        }
                    });

            engine.shutdown();
            engine = null;

            if (callback != null) callback.onProgress(93, "verifying_voice");
            verifyAdaptedVoice(appCtx, stagingDir, outVoiceDir, safeId);
            promoteStagingDir(stagingDir, outVoiceDir);

            FasihCache.invalidate();
            VoiceDownloadService.notifyEngineReload(appCtx);
            if (callback != null) callback.onProgress(100, "done");

            return parseSummary(safeId, rawResult);
        } finally {
            deleteRecursive(stagingDir);
            if (engine != null) {
                try {
                    engine.shutdown();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String resolveNonCatalogVoiceId(Context appCtx, String requestedName) {
        String candidate = sanitizeVoiceId(requestedName);
        if (isReservedVoiceId(appCtx, candidate)) {
            candidate = sanitizeVoiceId(candidate + "_Custom");
        }
        if (isReservedVoiceId(appCtx, candidate)) {
            candidate = "MyVoice";
        }
        return candidate;
    }

    private static boolean isReservedVoiceId(Context appCtx, String id) {
        if ("Zayd".equalsIgnoreCase(id)) {
            return true;
        }
        try {
            for (VoiceCatalogData.VoiceSpec spec : VoiceCatalog.getCachedArabicVoices(appCtx)) {
                if (spec != null && spec.id != null && spec.id.equalsIgnoreCase(id)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void promoteStagingDir(File stagingDir, File outVoiceDir) {
        File parent = outVoiceDir.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        File backupDir = null;
        if (outVoiceDir.exists()) {
            backupDir = new File(parent, "." + outVoiceDir.getName() + ".bak");
            deleteRecursive(backupDir);
            if (!outVoiceDir.renameTo(backupDir)) {
                throw new IllegalStateException("Failed backing up existing voice folder");
            }
        }
        if (!stagingDir.renameTo(outVoiceDir)) {
            if (backupDir != null && backupDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                backupDir.renameTo(outVoiceDir);
            }
            throw new IllegalStateException("Failed promoting adapted voice into " + outVoiceDir);
        }
        if (backupDir != null) {
            deleteRecursive(backupDir);
        }
    }

    /** Synthesizes one golden Arabic sentence in memory to guarantee non-silent, non-corrupt output. */
    private static void verifyAdaptedVoice(
            Context appCtx, File stagingDir, File finalOutDir, String voiceId) throws Exception {
        FasihCache.invalidate();
        List<String> paths = new ArrayList<>();
        String finalAbs = finalOutDir.getAbsolutePath();
        for (String p : VoiceCatalog.buildDynamicResourcePaths(appCtx)) {
            if (!finalAbs.equals(p)) {
                paths.add(p);
            }
        }
        String stageAbs = stagingDir.getAbsolutePath();
        if (!paths.contains(stageAbs)) {
            paths.add(stageAbs);
        }
        TTSEngine verifyEngine = null;
        try {
            verifyEngine = new TTSEngine("", Config.getDir(appCtx).getAbsolutePath(), paths, "", CoreLogger.instance);
            SynthesisParameters params = new SynthesisParameters();
            params.setVoiceProfile(voiceId);

            final int[] stats = new int[]{0, 0}; // [sampleCount, peakAbs]
            String prepped = FasihPrepHelper.pausalEnding(FasihPrepHelper.markWasl(GOLDEN_TEST_SENTENCE));
            verifyEngine.speak(prepped, params, new TTSClient() {
                @Override
                public boolean playSpeech(short[] samples) {
                    if (samples != null) {
                        stats[0] += samples.length;
                        for (short s : samples) {
                            int abs = Math.abs((int) s);
                            if (abs > stats[1]) {
                                stats[1] = abs;
                            }
                        }
                    }
                    return true;
                }

                @Override
                public boolean setSampleRate(int sampleRate) {
                    return true;
                }
            });

            if (stats[0] < 4800 || stats[1] < 100) {
                throw new IllegalStateException("Golden sentence smoke check failed (silent or too short)");
            }
        } finally {
            if (verifyEngine != null) {
                try {
                    verifyEngine.shutdown();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static AdaptSummary parseSummary(String voiceId, String raw) {
        int accepted = 0;
        int rejected = 0;
        double f0Hz = 0.0;
        double durScale = 1.0;
        if (!TextUtils.isEmpty(raw)) {
            String[] parts = raw.split("\\|");
            try {
                if (parts.length > 0) accepted = Integer.parseInt(parts[0]);
                if (parts.length > 1) rejected = Integer.parseInt(parts[1]);
                if (parts.length > 2) f0Hz = Double.parseDouble(parts[2]);
                if (parts.length > 3) durScale = Double.parseDouble(parts[3]);
            } catch (NumberFormatException ignored) {
            }
        }
        return new AdaptSummary(voiceId, accepted, rejected, f0Hz, durScale);
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
