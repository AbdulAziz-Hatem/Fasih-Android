package org.pbt.fasih;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.TextUtils;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Installing, updating and deleting voices (with their language data when needed), and playing
 * voice samples in the voice manager.
 */
public final class VoiceManagerHelper {
    public static final int DELETE_ERR_FAILED = 2;
    public static final int DELETE_ERR_LAST_ARABIC = 1;
    public static final int DELETE_OK = 0;
    private static final String TAG = "Fasih.VoiceManager";

    /** Install failure reasons, read with {@link #lastFailure()} after a failed install. */
    public static final int FAIL_DOWNLOAD = 1;
    public static final int FAIL_NO_SPACE = 2;
    public static final int FAIL_INSTALL = 3;
    public static final int FAIL_CORRUPT = 4;

    private static final ThreadLocal<Integer> LAST_FAILURE = new ThreadLocal<>();
    private static final ThreadLocal<Long> LAST_REQUIRED_BYTES = new ThreadLocal<>();
    private static final long SPACE_MARGIN_BYTES = 50L * 1024 * 1024;

    public interface ProgressCallback {
        /** Overall progress, 0..100 (the language package, if any, takes the first 30). */
        void onProgress(int percent);

        /** Bytes of the file being downloaded; {@code total} is 0 or less when unknown. */
        default void onBytes(long downloaded, long total) {
        }

        /** The download is complete and the voice is being unpacked and put in place. */
        default void onInstalling() {
        }
    }

    /** Reason of the last failed install on this thread: one of the FAIL_ constants. */
    public static int lastFailure() {
        Integer reason = LAST_FAILURE.get();
        return reason == null ? FAIL_DOWNLOAD : reason;
    }

    /** Free space the last FAIL_NO_SPACE install needed, in bytes. */
    public static long lastRequiredBytes() {
        Long bytes = LAST_REQUIRED_BYTES.get();
        return bytes == null ? 0L : bytes;
    }

    /** Private, never purged by Android (unlike the cache directory used before). */
    public static File getDownloadWorkDir(Context context) {
        File dir = new File(context.getFilesDir(), "voice_dl");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        // Downloads used to live in the cache directory, where Android may delete them mid-install.
        deleteRecursive(new File(context.getCacheDir(), "voice_dl"));
        return dir;
    }

    /**
     * Space needed to download and install a voice: the archive, its unpacked files, the unit
     * table of a premium voice unpacked from units.bin.q, and the installed copy that stays in
     * place during an update.
     */
    private static long requiredInstallBytes(Context context, VoiceCatalogData.VoiceSpec voiceSpec, boolean isUpdate) {
        long archive = Math.max(0L, voiceSpec.sizeBytes);
        boolean premium = "premium".equalsIgnoreCase(voiceSpec.quality);
        long unpacked = premium ? archive * 5 / 4 : archive * 7 / 5;
        long unitsExtra = premium ? archive / 3 : 0L;
        long installedCopy = 0L;
        if (isUpdate) {
            File current = VoiceCatalog.getVoiceFolder(context, voiceSpec);
            installedCopy = current != null ? sizeOf(current) : 0L;
        }
        return archive + unpacked + unitsExtra + installedCopy + SPACE_MARGIN_BYTES;
    }

    private static long sizeOf(File file) {
        if (file == null || !file.exists()) {
            return 0L;
        }
        if (file.isFile()) {
            return file.length();
        }
        long total = 0L;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                total += sizeOf(child);
            }
        }
        return total;
    }

    private static boolean checkSpace(File dir, long required) {
        if (UnitsPackageHelper.hasEnoughFreeSpace(dir, required)) {
            return true;
        }
        LAST_FAILURE.set(FAIL_NO_SPACE);
        LAST_REQUIRED_BYTES.set(required);
        return false;
    }

    public interface SampleStateListener {
        void onSampleStateChanged(String voiceId, boolean playing);
    }

    private static boolean downloadFile(String url, File target, String sha256, String md5, long expectedSize,
                                        boolean noCache, AtomicBoolean cancelled, ProgressCallback progress) {
        return DownloadResilienceHelper.downloadFileWithResume(url, target, sha256, md5, expectedSize, noCache, cancelled, progress);
    }

    private static void extractZipFlat(File zip, File targetDir, AtomicBoolean cancelled) throws IOException {
        DownloadResilienceHelper.extractZipVerified(zip, targetDir, cancelled);
    }

    /** Writes a compact voice's files for the current quality settings (premium voices have none). */
    private static void prepareBaseAndApplyConsonantRepair(Context context, File voiceDir) {
        if (!UnitsPackageHelper.isUnitVoiceDir(voiceDir)) {
            FasihQualityHelper.prepareVoiceAfterInstall(context, voiceDir);
        }
    }

    private VoiceManagerHelper() {
    }

    public static boolean installOrUpdateVoice(Context context, VoiceCatalogData.LanguageSpec languageSpec,
                                               VoiceCatalogData.VoiceSpec voiceSpec, boolean isUpdate,
                                               AtomicBoolean cancelled, final ProgressCallback progressCallback) {
        try {
            return installOrUpdateVoiceLocked(context, languageSpec, voiceSpec, isUpdate, cancelled, progressCallback);
        } finally {
            FasihCache.invalidate();
        }
    }

    private static boolean installOrUpdateVoiceLocked(Context context, VoiceCatalogData.LanguageSpec languageSpec,
                                                      VoiceCatalogData.VoiceSpec voiceSpec, boolean isUpdate,
                                                      AtomicBoolean cancelled, final ProgressCallback progressCallback) {
        if (context == null || languageSpec == null || voiceSpec == null) {
            return false;
        }
        LAST_FAILURE.set(FAIL_DOWNLOAD);
        LAST_REQUIRED_BYTES.remove();
        File downloadDir = getDownloadWorkDir(context);
        File dataDir = VoiceCatalog.getDataDir(context);
        if (!dataDir.exists()) {
            dataDir.mkdirs();
        }
        if (FasihQualityHelper.isFasihRepoVoice(voiceSpec)) {
            return FasihQualityHelper.installFasihRepoVoice(context, languageSpec, voiceSpec, dataDir, cancelled, progressCallback);
        }
        final long required = requiredInstallBytes(context, voiceSpec, isUpdate);
        if (!checkSpace(dataDir, required)) {
            return false;
        }
        final boolean needLanguage = !languageSpec.isArabic
                && !TextUtils.isEmpty(languageSpec.dataUrl)
                && !isLanguageInstalled(dataDir, languageSpec.id);
        File languageZip = new File(downloadDir, "lang_" + safeName(languageSpec.id) + ".zip.part");
        File voiceZip = new File(downloadDir, "voice_" + safeName(voiceSpec.id) + ".zip.part");
        File stageDir = new File(downloadDir, "stage_" + safeName(voiceSpec.id) + "_" + System.currentTimeMillis());
        boolean installed = false;
        try {
            if (needLanguage) {
                // The language package takes the first 30% of the progress bar.
                boolean ok = downloadFile(languageSpec.dataUrl, languageZip, null, languageSpec.dataMd5, 0L, false,
                        cancelled, new ProgressCallback() {
                            @Override
                            public void onProgress(int percent) {
                                if (progressCallback != null) {
                                    progressCallback.onProgress((percent * 30) / 100);
                                }
                            }

                            @Override
                            public void onBytes(long downloaded, long total) {
                                if (progressCallback != null) {
                                    progressCallback.onBytes(downloaded, total);
                                }
                            }
                        });
                if (!ok || isCancelled(cancelled)) {
                    LAST_FAILURE.set(DownloadResilienceHelper.lastFailure());
                    return false;
                }
                LAST_FAILURE.set(FAIL_INSTALL);
                File languageTarget = new File(dataDir, "languages/" + languageSpec.id);
                File languageStage = new File(stageDir, "lang");
                extractZipFlat(languageZip, languageStage, cancelled);
                if (isCancelled(cancelled)) {
                    return false;
                }
                replaceDirectoryAtomically(findDirWithMarkerFile(languageStage, languageSpec.id, "language.info"), languageTarget);
                EmojiCleanupHelper.cleanupInjectedFallbackEmojisInDir(dataDir);
                languageZip.delete();
            }
            if ("Arabic_fasih".equalsIgnoreCase(voiceSpec.languageId)) {
                ensureBundledLanguageIfMissing(context, dataDir, "Arabic_fasih");
            } else if ("Arabic".equalsIgnoreCase(voiceSpec.languageId)) {
                ensureBundledLanguageIfMissing(context, dataDir, "Arabic");
            }
            final int progressBase = needLanguage ? 30 : 0;
            final int progressSpan = 100 - progressBase;
            String url = voiceSpec.dataUrl;
            if (isUpdate && "Arabic".equalsIgnoreCase(voiceSpec.voiceDirLang)) {
                // Bust CDN caches so an update never gets the previous archive.
                url = url + (url.contains("?") ? "&" : "?") + "v=" + VoiceVersionHelper.urlEncodeVersion(voiceSpec);
            }
            boolean ok = downloadFile(url, voiceZip, voiceSpec.sha256, voiceSpec.dataMd5, voiceSpec.sizeBytes, isUpdate,
                    cancelled, new ProgressCallback() {
                        @Override
                        public void onProgress(int percent) {
                            if (progressCallback != null) {
                                progressCallback.onProgress(progressBase + ((percent * progressSpan) / 100));
                            }
                        }

                        @Override
                        public void onBytes(long downloaded, long total) {
                            if (progressCallback != null) {
                                progressCallback.onBytes(downloaded, total);
                            }
                        }
                    });
            if (!ok || isCancelled(cancelled)) {
                LAST_FAILURE.set(DownloadResilienceHelper.lastFailure());
                return false;
            }
            if (progressCallback != null) {
                progressCallback.onInstalling();
            }
            // Space may have been used up while downloading.
            if (!checkSpace(dataDir, required - Math.max(0L, voiceSpec.sizeBytes))) {
                return false;
            }
            LAST_FAILURE.set(FAIL_INSTALL);
            extractVoicePackage(voiceZip, new File(stageDir, "voice"), voiceSpec, dataDir, cancelled);
            if (isCancelled(cancelled)) {
                return false;
            }
            if (!languageSpec.isArabic) {
                EmojiCleanupHelper.cleanupInjectedFallbackEmojisInDir(dataDir);
            }
            File voiceFolder = VoiceCatalog.getVoiceFolder(context, voiceSpec);
            if (!VoiceCatalog.isVoiceFolderValid(voiceFolder)) {
                return false;
            }
            prepareBaseAndApplyConsonantRepair(context, voiceFolder);
            VoiceVersionHelper.saveInstalledVoiceFromSpec(context, voiceSpec);
            notifyEngineReload(context);
            if (progressCallback != null) {
                progressCallback.onProgress(100);
            }
            installed = true;
            LAST_FAILURE.remove();
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "installOrUpdateVoice failed for " + voiceSpec.id, t);
            return false;
        } finally {
            // A partial download is kept for the next attempt unless the user cancelled; a finished
            // archive that failed to install is not worth keeping.
            if (installed || isCancelled(cancelled) || lastFailure() != FAIL_DOWNLOAD) {
                deletePartial(languageZip);
                deletePartial(voiceZip);
            }
            deleteRecursive(stageDir);
        }
    }

    private static void deletePartial(File file) {
        file.delete();
        new File(file.getPath() + ".meta").delete();
    }

    private static boolean isCancelled(AtomicBoolean cancelled) {
        return cancelled != null && cancelled.get();
    }

    private static boolean isLanguageInstalled(File dataDir, String language) {
        File info = new File(dataDir, "languages/" + language + "/language.info");
        return info.isFile() && info.length() > 5;
    }

    /**
     * Copies a language bundled in the app's assets when it is not installed yet. The files go to a
     * temporary folder first, so an interrupted copy never leaves a half-installed language.
     */
    private static void ensureBundledLanguageIfMissing(Context context, File dataDir, String language) {
        if (isLanguageInstalled(dataDir, language)) {
            return;
        }
        File target = new File(dataDir, "languages/" + language);
        File staging = new File(dataDir, "languages/." + language + ".tmp");
        try {
            AssetManager assets = context.getAssets();
            String assetDir = "data/languages/" + language;
            String[] files = assets != null ? assets.list(assetDir) : null;
            if (files == null || files.length == 0) {
                return;
            }
            deleteRecursive(staging);
            staging.mkdirs();
            byte[] buffer = new byte[16384];
            for (String name : files) {
                try (InputStream in = assets.open(assetDir + "/" + name);
                     FileOutputStream out = new FileOutputStream(new File(staging, name))) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                }
            }
            deleteRecursive(target);
            if (!staging.renameTo(target)) {
                deleteRecursive(staging);
            }
        } catch (Throwable ignored) {
            deleteRecursive(staging);
        }
    }

    /**
     * Unpacks a downloaded package into {@code stageDir} and moves it into {@code dataDir}. A
     * package with "voices" or "languages" folders is copied as it is laid out; a single-voice
     * package (the Fasih add-on layout) is adapted and put in the voice's own folder.
     */
    private static void extractVoicePackage(File zip, File stageDir, VoiceCatalogData.VoiceSpec voiceSpec, File dataDir,
                                            AtomicBoolean cancelled) throws Throwable {
        try {
            extractZipFlat(zip, stageDir, cancelled);
            if (isCancelled(cancelled)) {
                return;
            }
            zip.delete();
            File voices = new File(stageDir, "voices");
            File languages = new File(stageDir, "languages");
            if (voices.isDirectory() || languages.isDirectory()) {
                File[] languageDirs = languages.listFiles();
                if (languageDirs != null) {
                    for (File language : languageDirs) {
                        if (language.isDirectory()) {
                            replaceDirectoryAtomically(language, new File(dataDir, "languages/" + language.getName()));
                        }
                    }
                }
                File[] voiceLanguageDirs = voices.listFiles();
                if (voiceLanguageDirs != null) {
                    for (File languageDir : voiceLanguageDirs) {
                        File[] voiceDirs = languageDir.isDirectory() ? languageDir.listFiles() : null;
                        if (voiceDirs == null) {
                            continue;
                        }
                        for (File voice : voiceDirs) {
                            if (voice.isDirectory()) {
                                replaceDirectoryAtomically(voice,
                                        new File(dataDir, "voices/" + languageDir.getName() + "/" + voice.getName()));
                            }
                        }
                    }
                }
                return;
            }
            FasihQualityHelper.unwrapFasihArchiveLayout(stageDir);
            File voiceRoot = findDirWithMarkerFile(stageDir, voiceSpec.id, "voice.info");
            File target = new File(dataDir, "voices/" + voiceSpec.voiceDirLang + "/" + voiceSpec.id);
            UnitsPackageHelper.adaptExtractedVoicePackage(voiceRoot, voiceSpec);
            replaceDirectoryAtomically(voiceRoot, target);
        } finally {
            FasihCache.invalidate();
        }
    }

    private static File findDirWithMarkerFile(File root, String id, String marker) {
        if (new File(root, marker).isFile()) {
            return root;
        }
        if (!TextUtils.isEmpty(id)) {
            File named = new File(root, id);
            if (named.isDirectory() && new File(named, marker).isFile()) {
                return named;
            }
        }
        File[] children = root.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child == null || !child.isDirectory()) {
                    continue;
                }
                if (new File(child, marker).isFile() || (!TextUtils.isEmpty(id) && child.getName().equalsIgnoreCase(id))) {
                    return child;
                }
            }
        }
        return root;
    }

    /**
     * Deletes a voice. Returns 0 when deleted, 1 when it is the only Arabic voice (not deleted),
     * 2 on failure. Settings that pointed at the voice move to another installed voice.
     */
    public static int deleteVoice(Context context, VoiceCatalogData.LanguageSpec languageSpec, VoiceCatalogData.VoiceSpec voiceSpec) {
        if (context == null || languageSpec == null || voiceSpec == null) {
            return 2;
        }
        if (languageSpec.isArabic && VoiceCatalog.getInstalledArabicVoices(context).size() <= 1) {
            return 1;
        }
        File folder = VoiceCatalog.getVoiceFolder(context, voiceSpec);
        // Settings store the engine's name of a voice, which can differ from its catalog id.
        String engineName = VoiceCatalog.readVoiceInfoField(new File(folder, "voice.info"), "name", voiceSpec.id);
        boolean deleted = deleteRecursive(folder);
        FasihCache.invalidate();
        if (!deleted) {
            return 2;
        }
        VoiceCatalog.clearInstalledVersion(context, voiceSpec.id);
        reconcilePreferencesAfterDelete(context, voiceSpec, engineName);
        notifyEngineReload(context);
        return 0;
    }

    /** Points the default voices and the number / emoji voices away from a deleted voice. */
    private static void reconcilePreferencesAfterDelete(Context context, VoiceCatalogData.VoiceSpec voiceSpec, String engineName) {
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            SharedPreferences.Editor editor = prefs.edit();
            boolean changed = false;
            String primary = prefs.getString("selected_voice", "");
            if (matchesVoice(primary, voiceSpec, engineName) || voiceSpec.nameAr.equals(primary)) {
                List<VoiceCatalog.InstalledVoice> arabic = VoiceCatalog.getInstalledArabicVoices(context);
                if (!arabic.isEmpty()) {
                    editor.putString("selected_voice", arabic.get(0).engineName);
                } else {
                    editor.remove("selected_voice");
                }
                changed = true;
            }
            if (matchesVoice(prefs.getString("selected_secondary_voice", ""), voiceSpec, engineName)) {
                List<VoiceCatalog.InstalledVoice> secondary = VoiceCatalog.getInstalledSecondaryVoices(context);
                if (!secondary.isEmpty()) {
                    editor.putString("selected_secondary_voice", secondary.get(0).engineName);
                } else {
                    editor.remove("selected_secondary_voice");
                }
                changed = true;
            }
            if (matchesVoice(prefs.getString("voice_for_numbers", "context_auto"), voiceSpec, engineName)) {
                editor.putString("voice_for_numbers", "context_auto");
                changed = true;
            }
            if (matchesVoice(prefs.getString("voice_for_emojis", "context_auto"), voiceSpec, engineName)) {
                editor.putString("voice_for_emojis", "context_auto");
                changed = true;
            }
            if (changed) {
                editor.commit();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean matchesVoice(String stored, VoiceCatalogData.VoiceSpec voiceSpec, String engineName) {
        return matchesVoice(stored, voiceSpec) || (!TextUtils.isEmpty(stored) && stored.equalsIgnoreCase(engineName));
    }

    private static boolean matchesVoice(String str, VoiceCatalogData.VoiceSpec voiceSpec) {
        if (TextUtils.isEmpty(str) || voiceSpec == null) {
            return false;
        }
        return str.equalsIgnoreCase(voiceSpec.id) || ("SLT".equalsIgnoreCase(voiceSpec.id) && "Slt".equalsIgnoreCase(str));
    }

    /** Asks the speech service to reload the engine (voices were added or removed). */
    public static void notifyEngineReload(Context context) {
        try {
            if (context == null) {
                return;
            }
            Intent intent = new Intent(RHVoiceService.ACTION_CONFIG_CHANGE);
            intent.putExtra(ConsonantRepairHelper.EXTRA_RELOAD_ENGINE, true);
            try {
                LocalBroadcastManager.getInstance(context).sendBroadcast(intent);
            } catch (Throwable ignored) {
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    /** Moves {@code source} to {@code target}, replacing it; copies when a rename is not possible. */
    private static void replaceDirectoryAtomically(File source, File target) throws IOException {
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            if (target.exists()) {
                deleteRecursive(target);
            }
            if (!source.renameTo(target)) {
                copyDirectory(source, target);
                deleteRecursive(source);
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    private static void copyDirectory(File source, File target) throws IOException {
        if (!source.isDirectory()) {
            copyFileThrows(source, target);
            return;
        }
        if (!target.exists() && !target.mkdirs()) {
            throw new IOException("Cannot mkdir " + target);
        }
        File[] children = source.listFiles();
        if (children != null) {
            for (File child : children) {
                copyDirectory(child, new File(target, child.getName()));
            }
        }
    }

    private static void copyFileThrows(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (InputStream in = new BufferedInputStream(new FileInputStream(src), 32768);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buffer = new byte[32768];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
    }

    /** Deletes a file or folder with everything in it; true when nothing is left. */
    public static boolean deleteRecursive(File file) {
        try {
            if (file == null || !file.exists()) {
                return true;
            }
            File[] children = file.isDirectory() ? file.listFiles() : null;
            if (children != null) {
                for (File child : children) {
                    if (!deleteRecursive(child)) {
                        return false;
                    }
                }
            }
            return file.delete();
        } finally {
            FasihCache.invalidate();
        }
    }

    /** A name safe to use in a file name. */
    private static String safeName(String name) {
        return name.replaceAll("[^A-Za-z0-9_\\-]", "_");
    }

    /**
     * Plays voice samples: an installed voice speaks its language's sample sentence, a voice not
     * installed plays its recorded sample from the catalog. One sample plays at a time; asking
     * for the playing one again stops it.
     */
    public static final class VoiceSampleController {
        private final Context context;
        private final SampleStateListener listener;
        private final Handler mainHandler = new Handler(Looper.getMainLooper());
        private String playingVoiceId;
        private MediaPlayer mediaPlayer;
        private TextToSpeech tts;
        private boolean ttsReady;
        /** The sample to speak once the speech engine is ready. */
        private String pendingTtsVoiceId;
        private String pendingTtsLangId;
        private String currentUtteranceId;
        private int utteranceCounter;

        public VoiceSampleController(Context context, SampleStateListener listener) {
            this.context = context.getApplicationContext();
            this.listener = listener;
        }

        public String getPlayingVoiceId() {
            return playingVoiceId;
        }

        public void toggleSample(VoiceCatalogData.LanguageSpec language, VoiceCatalogData.VoiceSpec voice) {
            if (language == null || voice == null || !voice.hasSample) {
                return;
            }
            if (voice.id.equalsIgnoreCase(playingVoiceId)) {
                stop();
                return;
            }
            stop();
            if (VoiceCatalog.isVoiceInstalled(context, voice)) {
                playLocalTtsSample(language, voice);
            } else if (TextUtils.isEmpty(voice.sampleUrl) || !VoiceCatalog.isNetworkAvailable(context)) {
                notifyState(null, true);
            } else {
                playRemoteSample(voice);
            }
        }

        private void playRemoteSample(final VoiceCatalogData.VoiceSpec voice) {
            playingVoiceId = voice.id;
            notifyState(playingVoiceId, false);
            try {
                MediaPlayer player = new MediaPlayer();
                mediaPlayer = player;
                player.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build());
                player.setOnPreparedListener(prepared -> {
                    if (mediaPlayer == prepared && voice.id.equals(playingVoiceId)) {
                        prepared.start();
                    } else {
                        try {
                            prepared.release();
                        } catch (Throwable ignored) {
                        }
                    }
                });
                player.setOnCompletionListener(done -> {
                    if (mediaPlayer == done) {
                        stop();
                    }
                });
                player.setOnErrorListener((failed, what, extra) -> {
                    if (mediaPlayer == failed) {
                        stopInternal(true);
                    }
                    return true;
                });
                player.setDataSource(voice.sampleUrl);
                player.prepareAsync();
            } catch (Throwable t) {
                stopInternal(true);
            }
        }

        private void playLocalTtsSample(VoiceCatalogData.LanguageSpec language, VoiceCatalogData.VoiceSpec voice) {
            playingVoiceId = voice.id;
            notifyState(playingVoiceId, false);
            if (tts != null) {
                if (ttsReady) {
                    speakNow(language.id, voice.id);
                } else {
                    pendingTtsVoiceId = voice.id;
                    pendingTtsLangId = language.id;
                }
                return;
            }
            pendingTtsVoiceId = voice.id;
            pendingTtsLangId = language.id;
            tts = new TextToSpeech(context, status -> mainHandler.post(() -> {
                if (status != TextToSpeech.SUCCESS) {
                    stopInternal(true);
                    return;
                }
                ttsReady = true;
                if (pendingTtsVoiceId != null && pendingTtsVoiceId.equals(playingVoiceId)) {
                    speakNow(pendingTtsLangId, pendingTtsVoiceId);
                }
            }), context.getPackageName());
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) {
                }

                @Override
                public void onDone(final String utteranceId) {
                    mainHandler.post(() -> {
                        if (utteranceId != null && utteranceId.equals(currentUtteranceId)) {
                            stop();
                        }
                    });
                }

                @Override
                public void onError(final String utteranceId) {
                    mainHandler.post(() -> {
                        if (utteranceId != null && utteranceId.equals(currentUtteranceId)) {
                            stopInternal(true);
                        }
                    });
                }
            });
        }

        /** Speaks the sample sentence of {@code languageId} with voice {@code voiceId} on Fasih's engine. */
        public void speakNow(String languageId, String voiceId) {
            if (tts == null || !ttsReady) {
                return;
            }
            try {
                currentUtteranceId = "vm_sample_" + (++utteranceCounter);
                Bundle params = new Bundle();
                params.putString(RHVoiceService.KEY_PARAM_TEST_VOICE, voiceId);
                if (tts.speak(VoiceCatalog.getSampleTextForLanguage(languageId), TextToSpeech.QUEUE_FLUSH, params,
                        currentUtteranceId) != TextToSpeech.SUCCESS) {
                    stopInternal(true);
                }
            } catch (Throwable t) {
                stopInternal(true);
            }
        }

        public void stop() {
            stopInternal(false);
        }

        /** Stops any sample; {@code failed} tells the listener the sample could not play. */
        public void stopInternal(boolean failed) {
            boolean wasPlaying = playingVoiceId != null;
            playingVoiceId = null;
            pendingTtsVoiceId = null;
            pendingTtsLangId = null;
            currentUtteranceId = null;
            if (mediaPlayer != null) {
                try {
                    if (mediaPlayer.isPlaying()) {
                        mediaPlayer.stop();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    mediaPlayer.release();
                } catch (Throwable ignored) {
                }
                mediaPlayer = null;
            }
            if (tts != null && ttsReady) {
                try {
                    tts.stop();
                } catch (Throwable ignored) {
                }
            }
            if (wasPlaying || failed) {
                notifyState(null, failed);
            }
        }

        public void release() {
            stopInternal(false);
            if (tts != null) {
                try {
                    tts.shutdown();
                } catch (Throwable ignored) {
                }
                tts = null;
                ttsReady = false;
            }
        }

        private void notifyState(final String voiceId, final boolean failed) {
            if (listener != null) {
                mainHandler.post(() -> listener.onSampleStateChanged(voiceId, failed));
            }
        }
    }

    /**
     * Speaks a voice-manager sample request (marked with {@link RHVoiceService#KEY_PARAM_TEST_VOICE})
     * with the requested voice; false when the request is not one.
     */
    public static boolean tryHandleTestVoice(RHVoiceService service, SynthesisRequest request, TTSEngine engine,
                                             TTSClient client, SynthesisParameters params) {
        if (service == null || request == null || engine == null || client == null) {
            return false;
        }
        Bundle extras = request.getParams();
        String voice = extras != null ? extras.getString(RHVoiceService.KEY_PARAM_TEST_VOICE) : null;
        if (TextUtils.isEmpty(voice)) {
            return false;
        }
        String text = request.getText();
        if (TextUtils.isEmpty(text)) {
            return true;
        }
        String engineVoice = VoiceCatalog.resolveEngineVoiceName(service, voice);
        if (TextUtils.isEmpty(engineVoice)) {
            engineVoice = voice.trim();
        }
        if (VoiceCatalog.isArabicVoice(service, engineVoice)) {
            BilingualHelper.speakDirectChunk(engine, client, BilingualHelper.processMixed(service, text), engineVoice, params);
        } else {
            BilingualHelper.speakDirectChunk(engine, client, text, engineVoice,
                    BilingualHelper.getSecondaryParameters(service, params));
        }
        return true;
    }
}
