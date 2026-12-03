package org.pbt.fasih;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.util.Log;
import android.view.View;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

public final class FasihQualityHelper {
    private static final long DEBOUNCE_MS = 1500;
    public static final String DEFAULT_BREATHINESS = "b0";
    public static final int DEFAULT_CLARITY = 50;
    public static final boolean DEFAULT_MODULATION = true;
    public static final boolean DEFAULT_REPAIR = false;
    public static final String EXTRA_SECONDARY_MODE = "secondary_mode";
    public static final String EXTRA_SHOW_REPAIR = "show_repair";
    private static final String FASIH_RAW_BASE = "https://raw.githubusercontent.com/riadassoum/Fasih/main/";
    /** Size estimate used for the progress bar when the tree API gives no sizes. */
    private static final long FALLBACK_TOTAL_BYTES = 49399411L;
    public static final String FASIH_REPO_VOICE_PREFIX = "https://github.com/riadassoum/Fasih/tree/main/voices/";
    private static final String FASIH_TREE_API = "https://api.github.com/repos/riadassoum/Fasih/git/trees/main?recursive=1";
    private static final long MIN_MEANINGFUL_REPAIR_BYTES = 64;
    public static final String PREF_BREATHINESS = "fasih_breathiness";
    public static final String PREF_CLARITY = "fasih_clarity";
    public static final String PREF_MODULATION = "fasih_modulation_postfilter";
    public static final String PREF_REPAIR = "consonant_repair";
    public static final String PREF_SEC_BREATHINESS = "sec_fasih_breathiness";
    public static final String PREF_SEC_CLARITY = "sec_fasih_clarity";
    public static final String PREF_SEC_MODULATION = "sec_fasih_modulation_postfilter";
    private static final String TAG = "FasihQualityHelper";
    private static final String[] FRENCH_LANG_FILES = {"downcase.fst", "g2p.fst", "gpos.fst", "graph.txt", "key.fst", "labelling.xml", "language.conf", "language.info", "locale.info", "lseq.fst", "msg.fst", "numbers.fst", "phonemes.xml", "phrasing.dt", "spell.fst", "syl.fst", "tok.fst"};
    private static final String[] ELISE_VOICE_FILES = {"24000/bpf.txt", "variants/b12.patch", "variants/b20.patch", "variants/b6.patch", "variants/base.data", "variants/gain.txt", "variants/ms_gain.txt", "variants/repair.patch", "voice.info", "voice.params"};
    private static final Object STATE_LOCK = new Object();
    private static final Object FS_LOCK = new Object();
    private static QualityState sPendingPrimary = null;
    private static QualityState sPendingSecondary = null;
    private static long sVersion = 0;
    private static Context sAppContext = null;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "RHVoice-FasihQuality");
            thread.setDaemon(true);
            return thread;
        }
    });
    private static final Runnable COMMIT_RUNNABLE = new Runnable() {
        @Override
        public void run() {
            final Context context;
            synchronized (FasihQualityHelper.STATE_LOCK) {
                context = FasihQualityHelper.sAppContext;
            }
            if (context != null) {
                FasihQualityHelper.WORKER.execute(new Runnable() {
                    @Override
                    public void run() {
                        FasihQualityHelper.processPending(context);
                    }
                });
            }
        }
    };

    public static final class QualityState {
        public final String breathiness;
        public final int clarity;
        public final boolean modulation;
        public final boolean repair;

        public QualityState(int clarity, String breathiness, boolean repair, boolean modulation) {
            this.clarity = Math.max(0, Math.min(100, clarity));
            this.breathiness = "b6".equals(breathiness) || "b12".equals(breathiness) || "b20".equals(breathiness)
                    ? breathiness : FasihQualityHelper.DEFAULT_BREATHINESS;
            this.repair = repair;
            this.modulation = modulation;
        }

        /** The settings as written next to the voice files, to tell whether they are up to date. */
        public String stamp() {
            return String.format(Locale.US, "clarity=%d\nbreathiness=%s\nsharpening=0\nrepair=%d\nms=%d\n",
                    clarity, breathiness, repair ? 1 : 0, modulation ? 1 : 0);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof QualityState)) {
                return false;
            }
            QualityState state = (QualityState) other;
            return clarity == state.clarity && repair == state.repair && modulation == state.modulation
                    && breathiness.equals(state.breathiness);
        }

        @Override
        public int hashCode() {
            return ((clarity * 31 + breathiness.hashCode()) * 31 + (repair ? 1 : 0)) * 31 + (modulation ? 1 : 0);
        }
    }

    private FasihQualityHelper() {
    }

    public static boolean isSeparateSecondaryActive(Context context) {
        if (context == null) {
            return false;
        }
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            return prefs.getBoolean("use_bilingual", true) && prefs.getBoolean("separate_secondary_settings", false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static QualityState readStateFromPrefs(Context context) {
        return readPrimaryState(context);
    }

    public static QualityState readPrimaryState(Context context) {
        if (context == null) {
            return new QualityState(50, DEFAULT_BREATHINESS, false, true);
        }
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            return new QualityState(prefs.getInt(PREF_CLARITY, 50), prefs.getString(PREF_BREATHINESS, DEFAULT_BREATHINESS),
                    prefs.getBoolean("consonant_repair", false), prefs.getBoolean(PREF_MODULATION, true));
        } catch (Throwable t) {
            return new QualityState(50, DEFAULT_BREATHINESS, false, true);
        }
    }

    public static QualityState readSecondaryState(Context context) {
        if (context == null) {
            return new QualityState(50, DEFAULT_BREATHINESS, false, true);
        }
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            if (isSeparateSecondaryActive(context)) {
                return new QualityState(prefs.getInt(PREF_SEC_CLARITY, 50), prefs.getString(PREF_SEC_BREATHINESS, DEFAULT_BREATHINESS),
                        false, prefs.getBoolean(PREF_SEC_MODULATION, true));
            }
            return new QualityState(prefs.getInt(PREF_CLARITY, 50), prefs.getString(PREF_BREATHINESS, DEFAULT_BREATHINESS),
                    false, prefs.getBoolean(PREF_MODULATION, true));
        } catch (Throwable t) {
            return new QualityState(50, DEFAULT_BREATHINESS, false, true);
        }
    }

    public static QualityState currentWantedState(Context context) {
        synchronized (STATE_LOCK) {
            if (sPendingPrimary != null) {
                return sPendingPrimary;
            }
            return readPrimaryState(context);
        }
    }

    public static QualityState currentWantedSecondaryState(Context context) {
        synchronized (STATE_LOCK) {
            if (sPendingSecondary != null) {
                return sPendingSecondary;
            }
            return readSecondaryState(context);
        }
    }

    public static void scheduleApply(Context context) {
        if (context == null) {
            return;
        }
        if (context.getApplicationContext() != null) {
            context = context.getApplicationContext();
        }
        QualityState primaryState = readPrimaryState(context);
        QualityState secondaryState = readSecondaryState(context);
        synchronized (STATE_LOCK) {
            sAppContext = context;
            sPendingPrimary = primaryState;
            sPendingSecondary = secondaryState;
            sVersion++;
        }
        MAIN_HANDLER.removeCallbacks(COMMIT_RUNNABLE);
        MAIN_HANDLER.postDelayed(COMMIT_RUNNABLE, DEBOUNCE_MS);
    }

    public static void processPending(Context context) {
        QualityState primaryState;
        QualityState secondaryState;
        long version;
        synchronized (STATE_LOCK) {
            primaryState = sPendingPrimary != null ? sPendingPrimary : readPrimaryState(context);
            secondaryState = sPendingSecondary != null ? sPendingSecondary : readSecondaryState(context);
            version = sVersion;
        }
        boolean changed = applyState(context, primaryState, secondaryState, false);
        synchronized (STATE_LOCK) {
            // A change made while applying is applied by the next run.
            if (sVersion == version) {
                sPendingPrimary = null;
                sPendingSecondary = null;
            }
        }
        if (changed) {
            notifyEngineReload(context);
        }
    }

    public static void notifyEngineReload(Context context) {
        if (context == null) {
            return;
        }
        Intent intent = new Intent(RHVoiceService.ACTION_CONFIG_CHANGE);
        intent.putExtra(ConsonantRepairHelper.EXTRA_RELOAD_ENGINE, true);
        try {
            LocalBroadcastManager.getInstance(context).sendBroadcast(intent);
        } catch (Throwable ignored) {
        }
    }

    private static File getDataDir(Context context) {
        return new File(context.getFilesDir(), "data");
    }

    private static File getGlobalPrimaryStampFile(Context context) {
        return new File(getDataDir(context), "quality.txt");
    }

    private static File getGlobalSecondaryStampFile(Context context) {
        return new File(getDataDir(context), "quality_sec.txt");
    }

    private static File getRepairMarkerFile(Context context) {
        return new File(getDataDir(context), "voices/Arabic/.repair_applied");
    }

    private static boolean isArabicLangDirName(String name) {
        return "Arabic".equalsIgnoreCase(name) || "Arabic_fasih".equalsIgnoreCase(name);
    }

    /** Every voice folder, in every language folder. */
    private static List<File> listAllVoiceDirs(Context context) {
        List<File> voiceDirs = new ArrayList<>();
        File[] languageDirs = new File(getDataDir(context), "voices").listFiles();
        if (languageDirs == null) {
            return voiceDirs;
        }
        for (File languageDir : languageDirs) {
            File[] voices = languageDir != null && languageDir.isDirectory() ? languageDir.listFiles() : null;
            if (voices == null) {
                continue;
            }
            for (File voice : voices) {
                if (voice != null && voice.isDirectory()) {
                    voiceDirs.add(voice);
                }
            }
        }
        return voiceDirs;
    }

    /**
     * True for a compact voice whose quality can be changed: it ships its base model, or it is an
     * Arabic voice (other than Zayd) with a model and a repair patch.
     */
    public static boolean isCompatibleVoiceDir(File voiceDir) {
        if (voiceDir == null || !voiceDir.isDirectory() || UnitsPackageHelper.isUnitVoiceDir(voiceDir)) {
            return false;
        }
        File base = new File(voiceDir, "variants/base.data");
        if (base.isFile() && base.length() > 0) {
            return true;
        }
        File languageDir = voiceDir.getParentFile();
        if ("Zayd".equalsIgnoreCase(voiceDir.getName()) || languageDir == null || !isArabicLangDirName(languageDir.getName())) {
            return false;
        }
        return new File(voiceDir, "24000/voice.data").isFile() && isValidFpatPatch(new File(voiceDir, "variants/repair.patch"));
    }

    public static boolean isSyncNeeded(Context context) {
        if (context == null) {
            return false;
        }
        synchronized (FS_LOCK) {
            QualityState primary = currentWantedState(context);
            QualityState secondary = currentWantedSecondaryState(context);
            if (primary.repair != getRepairMarkerFile(context).exists()) {
                return true;
            }
            String primaryStamp = primary.stamp();
            String secondaryStamp = secondary.stamp();
            if (!primaryStamp.equals(readTextSafe(getGlobalPrimaryStampFile(context)))) {
                return true;
            }
            if (!secondaryStamp.equals(readTextSafe(getGlobalSecondaryStampFile(context)))) {
                return true;
            }
            for (File file : listAllVoiceDirs(context)) {
                if (isCompatibleVoiceDir(file)) {
                    File parentFile = file.getParentFile();
                    if (!(parentFile != null && isArabicLangDirName(parentFile.getName()) ? primaryStamp : secondaryStamp).equals(readTextSafe(new File(file, "variants/quality.txt")))) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    public static boolean syncIfNeeded(Context context) {
        if (context == null) {
            return false;
        }
        return applyState(context, currentWantedState(context), currentWantedSecondaryState(context), true);
    }

    public static void prepareVoiceAfterInstall(Context context, File file) {
        try {
            if (context == null || file == null) {
                return;
            }
            synchronized (FS_LOCK) {
                if (isCompatibleVoiceDir(file)) {
                    File languageDir = file.getParentFile();
                    boolean arabic = languageDir != null && isArabicLangDirName(languageDir.getName());
                    try {
                        applyToVoice(context, file, arabic ? currentWantedState(context) : currentWantedSecondaryState(context), arabic);
                    } catch (Throwable t) {
                        Log.e(TAG, "Failed to prepare quality for " + file.getName(), t);
                    }
                }
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    /**
     * Brings every installed compatible voice to the wanted quality state.
     *
     * @param onlyIfChanged when true (sync on start-up) a voice is skipped if
     *                      both the global stamp and its own stamp already match
     * @return true when anything changed and the engine should reload
     */
    private static boolean applyState(Context context, QualityState primary, QualityState secondary,
                                      boolean onlyIfChanged) {
        try {
            if (context == null || primary == null || secondary == null) {
                return false;
            }
            synchronized (FS_LOCK) {
                String primaryStamp = primary.stamp();
                String secondaryStamp = secondary.stamp();
                boolean primaryChanged = !primaryStamp.equals(readTextSafe(getGlobalPrimaryStampFile(context)));
                boolean secondaryChanged = !secondaryStamp.equals(readTextSafe(getGlobalSecondaryStampFile(context)));
                boolean repairChanged = primary.repair != getRepairMarkerFile(context).exists();
                boolean anyApplied = false;
                for (File voiceDir : listAllVoiceDirs(context)) {
                    if (!isCompatibleVoiceDir(voiceDir)) {
                        continue;
                    }
                    File langDir = voiceDir.getParentFile();
                    boolean arabic = langDir != null && isArabicLangDirName(langDir.getName());
                    QualityState state = arabic ? primary : secondary;
                    String stamp = arabic ? primaryStamp : secondaryStamp;
                    boolean globalChanged = arabic ? primaryChanged : secondaryChanged;
                    String voiceStamp = readTextSafe(new File(voiceDir, "variants/quality.txt"));
                    if (onlyIfChanged && !globalChanged && stamp.equals(voiceStamp)) {
                        continue;
                    }
                    try {
                        if (applyToVoice(context, voiceDir, state, arabic)) {
                            anyApplied = true;
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "Failed applying quality to " + voiceDir.getName(), t);
                    }
                }
                if (primaryChanged || anyApplied || !onlyIfChanged) {
                    try {
                        writeTextAtomically(getGlobalPrimaryStampFile(context), primaryStamp);
                    } catch (Throwable t) {
                        Log.e(TAG, "Failed writing global quality.txt", t);
                    }
                }
                if (secondaryChanged || anyApplied || !onlyIfChanged) {
                    try {
                        writeTextAtomically(getGlobalSecondaryStampFile(context), secondaryStamp);
                    } catch (Throwable t) {
                        Log.e(TAG, "Failed writing global quality_sec.txt", t);
                    }
                }
                if (repairChanged || !onlyIfChanged) {
                    File marker = getRepairMarkerFile(context);
                    if (primary.repair) {
                        if (!marker.exists()) {
                            try {
                                writeTextAtomically(marker, "1");
                            } catch (Throwable ignored) {
                            }
                        }
                    } else if (marker.exists()) {
                        marker.delete();
                    }
                }
                return anyApplied || primaryChanged || secondaryChanged || repairChanged;
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    /**
     * Rewrites one voice's files for {@code state}: voice.data from the untouched base model with
     * the breathiness and (Arabic only) repair patches, clarity and gain in voice.params, and the
     * modulation postfilter file present or not. Files already up to date are left alone.
     */
    private static boolean applyToVoice(Context context, File voiceDir, QualityState state, boolean arabic) throws IOException {
        try {
            File modelDir = new File(voiceDir, "24000");
            File voiceData = new File(modelDir, "voice.data");
            File variants = new File(voiceDir, "variants");
            if (!variants.exists()) {
                variants.mkdirs();
            }
            File base = new File(variants, "base.data");
            if (!base.isFile() || base.length() <= 0) {
                // No base model shipped: keep a copy of the original voice.data the first time.
                File savedBase = new File(modelDir, "voice.data.base");
                if (!savedBase.isFile() || savedBase.length() <= 0) {
                    if (!voiceData.isFile() || voiceData.length() <= 0) {
                        return false;
                    }
                    copyFileAtomically(voiceData, savedBase);
                }
                base = savedBase;
            }
            File repairPatch = new File(variants, "repair.patch");
            if (arabic && !repairPatch.isFile() && context != null) {
                copyAssetIfPresent(context.getAssets(), "patches/Arabic/" + voiceDir.getName() + "/repair.patch", repairPatch);
            }
            File modulationSource = new File(variants, "ms_gain.txt");
            File modulationActive = new File(modelDir, "ms_gain.txt");
            if (!modulationSource.isFile() && modulationActive.isFile()) {
                copyFileAtomically(modulationActive, modulationSource);
            }

            List<File> patches = new ArrayList<>();
            if (!DEFAULT_BREATHINESS.equals(state.breathiness)) {
                File breathiness = new File(variants, state.breathiness + ".patch");
                if (isValidFpatPatch(breathiness)) {
                    patches.add(breathiness);
                }
            }
            if (arabic && state.repair && isValidFpatPatch(repairPatch) && repairPatch.length() > MIN_MEANINGFUL_REPAIR_BYTES) {
                patches.add(repairPatch);
            }
            File stampFile = new File(variants, "quality.txt");
            String stamp = state.stamp();
            String savedStamp = readTextSafe(stampFile);
            if (!stamp.equals(savedStamp) || !voiceData.isFile()) {
                applyPatchesToVoiceData(base, patches, voiceData);
            }

            String params = String.format(Locale.US, "beta=%.3f\ngain=%s\n",
                    state.clarity * 0.6 / 100.0, resolveVoiceGain(voiceDir, variants));
            File paramsFile = new File(voiceDir, "voice.params");
            if (!params.equals(readTextSafe(paramsFile))) {
                writeTextAtomically(paramsFile, params);
            }

            if (state.modulation) {
                if (modulationSource.isFile()
                        && (!modulationActive.isFile() || modulationActive.length() != modulationSource.length())) {
                    copyFileAtomically(modulationSource, modulationActive);
                }
            } else if (modulationActive.isFile() && modulationSource.isFile()) {
                modulationActive.delete();
            }
            if (!stamp.equals(savedStamp)) {
                writeTextAtomically(stampFile, stamp);
            }
            return true;
        } finally {
            FasihCache.invalidate();
        }
    }

    /**
     * The add-on's compact voice archives keep the model in variants/base.data and the voice files
     * in data/; this puts the model where the engine reads it (data/24000/voice.data) and the
     * variants next to it, so data/ becomes a complete voice folder.
     */
    public static void unwrapFasihArchiveLayout(File root) {
        try {
            if (root == null || !root.isDirectory()) {
                return;
            }
            try {
                File base = new File(root, "variants/base.data");
                File dataDir = new File(root, "data");
                if (!base.isFile() || !new File(dataDir, "voice.info").isFile()) {
                    return;
                }
                File modelDir = new File(dataDir, "24000");
                if (!modelDir.isDirectory()) {
                    modelDir.mkdirs();
                }
                File model = new File(modelDir, "voice.data");
                if (!model.isFile() || model.length() == 0) {
                    copyFileAtomically(base, model);
                }
                File variants = new File(root, "variants");
                File movedVariants = new File(dataDir, "variants");
                if (variants.isDirectory() && !movedVariants.exists() && !variants.renameTo(movedVariants)) {
                    copyDirRecursive(variants, movedVariants);
                }
            } catch (Throwable t) {
                Log.e(TAG, "Failed unwrapping Fasih archive layout", t);
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    public static boolean isFasihRepoVoice(VoiceCatalogData.VoiceSpec voiceSpec) {
        return voiceSpec != null && voiceSpec.dataUrl != null && voiceSpec.dataUrl.startsWith(FASIH_REPO_VOICE_PREFIX);
    }

    /**
     * Installs a voice published in the Fasih GitHub repository: lists the
     * voice (and, for non-Arabic voices, its language) through the GitHub tree
     * API, downloads every file from raw.githubusercontent.com into staging
     * directories and then moves them into place.
     */
    public static boolean installFasihRepoVoice(Context context, VoiceCatalogData.LanguageSpec languageSpec,
                                                VoiceCatalogData.VoiceSpec voiceSpec, File dataDir,
                                                AtomicBoolean cancelled,
                                                VoiceManagerHelper.ProgressCallback progressCallback) {
        try {
            return installFasihRepoVoiceInternal(context, languageSpec, voiceSpec, dataDir, cancelled, progressCallback);
        } finally {
            FasihCache.invalidate();
        }
    }

    private static boolean installFasihRepoVoiceInternal(Context context, VoiceCatalogData.LanguageSpec languageSpec,
                                                         VoiceCatalogData.VoiceSpec voiceSpec, File dataDir,
                                                         AtomicBoolean cancelled,
                                                         VoiceManagerHelper.ProgressCallback progressCallback) {
        if (context == null || languageSpec == null || voiceSpec == null || dataDir == null) {
            return false;
        }
        String url = voiceSpec.dataUrl;
        if (url == null || !url.startsWith(FASIH_REPO_VOICE_PREFIX)) {
            return false;
        }
        String voiceName = url.substring(FASIH_REPO_VOICE_PREFIX.length());
        int query = voiceName.indexOf('?');
        if (query >= 0) {
            voiceName = voiceName.substring(0, query);
        }
        while (voiceName.endsWith("/")) {
            voiceName = voiceName.substring(0, voiceName.length() - 1);
        }
        if (voiceName.isEmpty()) {
            voiceName = voiceSpec.id;
        }
        String languageRepoDir = "French".equalsIgnoreCase(languageSpec.id)
                ? "lang_fr/French/"
                : "lang/" + languageSpec.id + "/";
        String voiceRepoDir = "voices/" + voiceName + "/";

        File downloadDir = VoiceManagerHelper.getDownloadWorkDir(context);
        File languageStage = new File(downloadDir, "fasih_lang_" + voiceName);
        File voiceStage = new File(downloadDir, "fasih_voice_" + voiceName);
        VoiceManagerHelper.deleteRecursive(languageStage);
        VoiceManagerHelper.deleteRecursive(voiceStage);
        languageStage.mkdirs();
        voiceStage.mkdirs();
        try {
            List<RepoFile> languageFiles = new ArrayList<>();
            List<RepoFile> voiceFiles = new ArrayList<>();
            long totalBytes = fetchFasihTreeEntries(languageRepoDir, voiceRepoDir, languageFiles, voiceFiles);
            // The tree API is rate limited; fall back to the known file lists.
            if (voiceFiles.isEmpty()) {
                for (String file : ELISE_VOICE_FILES) {
                    voiceFiles.add(new RepoFile(voiceRepoDir + file, file, 0L));
                }
            }
            if (languageFiles.isEmpty() && "French".equalsIgnoreCase(languageSpec.id)) {
                for (String file : FRENCH_LANG_FILES) {
                    languageFiles.add(new RepoFile(languageRepoDir + file, file, 0L));
                }
            }
            if (totalBytes <= 0) {
                totalBytes = FALLBACK_TOTAL_BYTES;
            }
            List<RepoFile> files = new ArrayList<>();
            for (RepoFile file : languageFiles) {
                file.destRoot = languageStage;
                files.add(file);
            }
            for (RepoFile file : voiceFiles) {
                file.destRoot = voiceStage;
                files.add(file);
            }

            byte[] buffer = new byte[32768];
            long doneBytes = 0;
            for (int i = 0; i < files.size(); i++) {
                if (cancelled != null && cancelled.get()) {
                    return false;
                }
                RepoFile file = files.get(i);
                long n = downloadRawGithubFile(FASIH_RAW_BASE + file.repoPath, new File(file.destRoot, file.relPath),
                        buffer, cancelled, doneBytes, totalBytes, progressCallback);
                if (n < 0) {
                    return false;
                }
                doneBytes += n;
                if (progressCallback != null) {
                    // Downloading is the first 92% of the progress bar.
                    progressCallback.onProgress((int) Math.min(92L, Math.max(1L, doneBytes * 92L / Math.max(1L, totalBytes))));
                }
            }
            if (cancelled != null && cancelled.get()) {
                return false;
            }

            File baseData = new File(voiceStage, "variants/base.data");
            File voiceData = new File(voiceStage, "24000/voice.data");
            if (baseData.isFile() && !voiceData.isFile()) {
                copyFileAtomically(baseData, voiceData);
            }
            File variantGain = new File(voiceStage, "variants/ms_gain.txt");
            File activeGain = new File(voiceStage, "24000/ms_gain.txt");
            if (variantGain.isFile() && !activeGain.isFile()) {
                copyFileAtomically(variantGain, activeGain);
            }
            if (!languageFiles.isEmpty()) {
                replaceDirectoryAtomically(languageStage, new File(new File(dataDir, "languages"), languageSpec.id));
            }
            File voiceFolder = VoiceCatalog.getVoiceFolder(context, voiceSpec);
            replaceDirectoryAtomically(voiceStage, voiceFolder);
            if (!languageSpec.isArabic) {
                EmojiCleanupHelper.cleanupInjectedFallbackEmojisInDir(dataDir);
            }
            if (!VoiceCatalog.isVoiceFolderValid(voiceFolder)) {
                return false;
            }
            prepareVoiceAfterInstall(context, voiceFolder);
            VoiceVersionHelper.saveInstalledVoiceFromSpec(context, voiceSpec);
            VoiceManagerHelper.notifyEngineReload(context);
            if (progressCallback != null) {
                progressCallback.onProgress(100);
            }
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Failed downloading Fasih repo voice " + voiceSpec.id, t);
            return false;
        } finally {
            VoiceManagerHelper.deleteRecursive(languageStage);
            VoiceManagerHelper.deleteRecursive(voiceStage);
        }
    }

    private static final class RepoFile {
        File destRoot;
        final String relPath;
        final String repoPath;
        final long size;

        RepoFile(String repoPath, String relPath, long size) {
            this.repoPath = repoPath;
            this.relPath = relPath;
            this.size = size;
        }
    }

    /**
     * Lists the files under {@code languagePrefix} and {@code voicePrefix} in the
     * Fasih repository through the GitHub tree API.
     *
     * @return the total size in bytes, or 0 when the listing is unavailable
     */
    private static long fetchFasihTreeEntries(String languagePrefix, String voicePrefix,
                                              List<RepoFile> languageFiles, List<RepoFile> voiceFiles) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(FASIH_TREE_API).openConnection();
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("User-Agent", "Fasih-Android");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return 0L;
            }
            StringBuilder json = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    json.append(line);
                }
            }
            JSONArray tree = new JSONObject(json.toString()).optJSONArray("tree");
            if (tree == null) {
                return 0L;
            }
            long total = 0;
            for (int i = 0; i < tree.length(); i++) {
                JSONObject entry = tree.optJSONObject(i);
                if (entry == null || !"blob".equals(entry.optString("type"))) {
                    continue;
                }
                String path = entry.optString("path", "");
                long size = entry.optLong("size", 0L);
                if (path.startsWith(languagePrefix)) {
                    languageFiles.add(new RepoFile(path, path.substring(languagePrefix.length()), size));
                    total += size;
                } else if (path.startsWith(voicePrefix)) {
                    voiceFiles.add(new RepoFile(path, path.substring(voicePrefix.length()), size));
                    total += size;
                }
            }
            return total;
        } catch (Throwable t) {
            languageFiles.clear();
            voiceFiles.clear();
            return 0L;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * Downloads one raw file into {@code dest} (through a .part file).
     *
     * @return the number of bytes written, or -1 on HTTP error or cancellation
     */
    private static long downloadRawGithubFile(String url, File dest, byte[] buffer, AtomicBoolean cancelled,
                                              long doneBefore, long totalBytes,
                                              VoiceManagerHelper.ProgressCallback progressCallback) throws IOException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File part = new File(parent, dest.getName() + ".part");
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("User-Agent", "Fasih-Android");
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return -1L;
            }
            long written = 0;
            try (InputStream in = connection.getInputStream();
                 FileOutputStream out = new FileOutputStream(part)) {
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (cancelled != null && cancelled.get()) {
                        return -1L;
                    }
                    out.write(buffer, 0, n);
                    written += n;
                    if (progressCallback != null && totalBytes > 0) {
                        progressCallback.onProgress((int) Math.min(92L, ((doneBefore + written) * 92) / totalBytes));
                    }
                }
                out.flush();
                out.getFD().sync();
            }
            replaceAtomically(part, dest);
            return written;
        } finally {
            connection.disconnect();
            if (part.exists()) {
                part.delete();
            }
        }
    }

    /**
     * Moves {@code source} to {@code target}. An existing target is kept aside until the move has
     * worked and is put back if it fails.
     */
    private static void replaceDirectoryAtomically(File source, File target) throws IOException {
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            File backup = null;
            if (target.exists()) {
                backup = new File(parent, target.getName() + ".bak_" + System.currentTimeMillis());
                VoiceManagerHelper.deleteRecursive(backup);
                if (!target.renameTo(backup)) {
                    throw new IOException("Cannot backup directory " + target);
                }
            }
            if (!source.renameTo(target)) {
                if (backup != null && backup.exists()) {
                    backup.renameTo(target);
                }
                throw new IOException("Cannot move staged directory to " + target);
            }
            if (backup != null && backup.exists()) {
                VoiceManagerHelper.deleteRecursive(backup);
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    private static void copyDirRecursive(File source, File target) throws IOException {
        if (!source.isDirectory()) {
            copyFileAtomically(source, target);
            return;
        }
        if (!target.exists()) {
            target.mkdirs();
        }
        File[] children = source.listFiles();
        if (children != null) {
            for (File child : children) {
                copyDirRecursive(child, new File(target, child.getName()));
            }
        }
    }

    /** Writes {@code base} with {@code patches} applied in order to {@code target}. */
    private static void applyPatchesToVoiceData(File base, List<File> patches, File target) throws IOException {
        if (patches.isEmpty()) {
            copyFileAtomically(base, target);
            return;
        }
        File dir = target.getParentFile();
        // Intermediate results alternate between two files so a patch never reads its own output.
        File[] steps = {new File(dir, "voice.data.tmp1"), new File(dir, "voice.data.tmp2")};
        File result = new File(dir, "voice.data.tmp");
        try {
            File input = base;
            for (int i = 0; i < patches.size(); i++) {
                File output = i == patches.size() - 1 ? result : steps[i % 2];
                streamPatch(input, patches.get(i), output);
                input = output;
            }
            replaceAtomically(result, target);
        } finally {
            for (File step : steps) {
                if (step.exists()) {
                    step.delete();
                }
            }
            if (result.exists()) {
                result.delete();
            }
        }
    }

    private static void streamPatch(File base, File patch, File out) throws IOException {
        try (InputStream baseIn = new BufferedInputStream(new FileInputStream(base), 65536);
             InputStream patchIn = new BufferedInputStream(new FileInputStream(patch), 32768);
             FileOutputStream fileOut = new FileOutputStream(out);
             BufferedOutputStream bufferedOut = new BufferedOutputStream(fileOut, 65536)) {
            ConsonantRepairHelper.applyPatchStreaming(baseIn, patchIn, bufferedOut);
            bufferedOut.flush();
            fileOut.getFD().sync();
        }
    }

    /** A patch file starts with the magic "FPAT". */
    private static boolean isValidFpatPatch(File file) {
        if (file == null || !file.isFile() || file.length() <= 8) {
            return false;
        }
        byte[] magic = new byte[4];
        try (FileInputStream in = new FileInputStream(file)) {
            return in.read(magic) == 4
                    && magic[0] == 'F' && magic[1] == 'P' && magic[2] == 'A' && magic[3] == 'T';
        } catch (IOException e) {
            return false;
        }
    }

    /** The voice's gain: variants/gain.txt, else the gain in voice.params, else 0.7. */
    private static String resolveVoiceGain(File voiceDir, File variants) {
        String fromVariant = readTextSafe(new File(variants, "gain.txt"));
        if (fromVariant != null && !fromVariant.trim().isEmpty()) {
            return fromVariant.trim();
        }
        String params = readTextSafe(new File(voiceDir, "voice.params"));
        if (params != null) {
            for (String line : params.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.startsWith("gain=")) {
                    String value = trimmed.substring(5).trim();
                    if (!value.isEmpty()) {
                        return value;
                    }
                }
            }
        }
        return "0.7";
    }

    private static void copyAssetIfPresent(AssetManager assets, String assetPath, File dest) {
        if (assets == null) {
            return;
        }
        try (InputStream in = assets.open(assetPath)) {
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            File tmp = new File(parent, dest.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buffer = new byte[16384];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                }
                out.flush();
                out.getFD().sync();
            }
            replaceAtomically(tmp, dest);
        } catch (IOException ignored) {
            // The asset is optional.
        }
    }

    private static void copyFileAtomically(File src, File dest) throws IOException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(parent, dest.getName() + ".tmp");
        try (InputStream in = new BufferedInputStream(new FileInputStream(src), 65536);
             FileOutputStream fileOut = new FileOutputStream(tmp);
             BufferedOutputStream out = new BufferedOutputStream(fileOut, 65536)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }
            out.flush();
            fileOut.getFD().sync();
        }
        replaceAtomically(tmp, dest);
    }

    private static void writeTextAtomically(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(parent, file.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.getFD().sync();
        }
        replaceAtomically(tmp, file);
    }

    private static void replaceAtomically(File src, File dest) throws IOException {
        try {
            if (src.renameTo(dest)) {
                return;
            }
            if (dest.exists() && !dest.delete()) {
                throw new IOException("Cannot delete target " + dest);
            }
            if (!src.renameTo(dest)) {
                throw new IOException("Cannot rename " + src + " to " + dest);
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    /** Reads a small text file; keeps a single trailing newline if the file has one. */
    private static String readTextSafe(File file) {
        if (file == null || !file.isFile()) {
            return null;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(line);
            }
            if (sb.length() > 0 && file.length() > 0) {
                try (FileInputStream in = new FileInputStream(file)) {
                    long length = file.length();
                    if (length > 0) {
                        in.skip(length - 1);
                        if (in.read() == '\n') {
                            sb.append('\n');
                        }
                    }
                }
            }
            return sb.toString();
        } catch (IOException e) {
            return null;
        }
    }

    /** The folder of an installed voice given by folder or engine name, among Arabic or among other voices. */
    private static File findInstalledVoiceDirByName(Context context, String voice, boolean arabic) {
        if (context == null || voice == null || voice.trim().isEmpty()) {
            return null;
        }
        String wanted = voice.trim();
        File[] languageDirs = new File(getDataDir(context), "voices").listFiles();
        if (languageDirs == null) {
            return null;
        }
        for (File languageDir : languageDirs) {
            if (languageDir == null || !languageDir.isDirectory() || isArabicLangDirName(languageDir.getName()) != arabic) {
                continue;
            }
            File[] voiceDirs = languageDir.listFiles();
            if (voiceDirs == null) {
                continue;
            }
            for (File voiceDir : voiceDirs) {
                if (voiceDir == null || !voiceDir.isDirectory()) {
                    continue;
                }
                if (wanted.equalsIgnoreCase(voiceDir.getName())) {
                    return voiceDir;
                }
                String info = readTextSafe(new File(voiceDir, "voice.info"));
                if (info == null) {
                    continue;
                }
                for (String line : info.split("\n")) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("name=") && wanted.equalsIgnoreCase(trimmed.substring(5).trim())) {
                        return voiceDir;
                    }
                }
            }
        }
        return null;
    }

    public static boolean isPrimaryVoiceCompatible(Context context) {
        if (context == null || UnitsPackageHelper.isPrimaryUnitVoice(context)) {
            return false;
        }
        String voice = VoiceSelectorHelper.getDefaultPrimaryVoice(context);
        if (ConsonantRepairHelper.isCompatibleVoice(context, voice)) {
            return true;
        }
        File dir = findInstalledVoiceDirByName(context, voice, true);
        return dir != null && isCompatibleVoiceDir(dir);
    }

    public static boolean isSecondaryVoiceCompatible(Context context) {
        if (context == null || UnitsPackageHelper.isSecondaryUnitVoice(context)) {
            return false;
        }
        File dir = findInstalledVoiceDirByName(context, VoiceSelectorHelper.resolveSecondaryVoice(context), false);
        return dir != null && isCompatibleVoiceDir(dir);
    }

    public static void setupGeneralSettingsCard(Activity activity) {
        updateGeneralSettingsCard(activity);
    }

    /**
     * "Advanced settings" on the general screen: shown when the primary voice supports them, or
     * the secondary voice does and shares the general settings.
     */
    public static void updateGeneralSettingsCard(final Activity activity) {
        View card = activity != null ? activity.findViewById(R.id.card_advanced_settings) : null;
        if (card == null) {
            return;
        }
        final boolean primaryCompatible = isPrimaryVoiceCompatible(activity);
        boolean secondaryShared = !isSeparateSecondaryActive(activity) && isSecondaryVoiceCompatible(activity);
        boolean visible = primaryCompatible || secondaryShared;
        card.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) {
            card.setOnClickListener(null);
            return;
        }
        card.setOnClickListener(v -> {
            Intent intent = new Intent(activity, AdvancedSettingsActivity.class);
            intent.putExtra(EXTRA_SECONDARY_MODE, false);
            intent.putExtra(EXTRA_SHOW_REPAIR, primaryCompatible);
            activity.startActivity(intent);
        });
    }

    public static void setupSecondarySettingsCard(Activity activity) {
        updateSecondarySettingsCard(activity);
    }

    /** "Advanced settings" on the secondary voice screen, for a compatible secondary voice. */
    public static void updateSecondarySettingsCard(final Activity activity) {
        View card = activity != null ? activity.findViewById(R.id.card_advanced_settings) : null;
        if (card == null) {
            return;
        }
        boolean compatible = isSecondaryVoiceCompatible(activity);
        card.setVisibility(compatible ? View.VISIBLE : View.GONE);
        if (!compatible) {
            card.setOnClickListener(null);
            return;
        }
        card.setOnClickListener(v -> {
            Intent intent = new Intent(activity, AdvancedSettingsActivity.class);
            intent.putExtra(EXTRA_SECONDARY_MODE, true);
            intent.putExtra(EXTRA_SHOW_REPAIR, false);
            activity.startActivity(intent);
        });
    }

    /** The label of a breathiness level ("b0", "b6", "b12" or "b20"). */
    public static String getBreathinessLabel(Context context, String level) {
        if ("b6".equals(level)) {
            return context.getString(R.string.breathiness_b6);
        }
        if ("b12".equals(level)) {
            return context.getString(R.string.breathiness_b12);
        }
        return context.getString("b20".equals(level) ? R.string.breathiness_b20 : R.string.breathiness_b0);
    }
}
