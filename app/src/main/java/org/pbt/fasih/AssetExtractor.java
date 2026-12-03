package org.pbt.fasih;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Copies the bundled engine data (language rules, the Zayd voice and the English BDL voice)
 * from the APK assets into the app's files directory, where the native engine reads them.
 */
public final class AssetExtractor {
    private static final String TAG = "ArabicTTS.AssetExtractor";

    /**
     * Bumped whenever the bundled data layout changes. A different stored value forces every
     * rule file to be refreshed from the APK on the next start.
     */
    private static final int ASSET_SCHEMA_VERSION = 200000;

    private AssetExtractor() {
    }

    private static boolean hasFile(File dir, String relativePath, long minLength) {
        File file = new File(dir, relativePath);
        return file.exists() && file.length() > minLength;
    }

    /**
     * Makes sure the bundled data is present and current. The fast path (everything already
     * extracted for this schema) only checks a few files and resyncs the quality variants.
     */
    public static synchronized void copyAssets(Context context) {
        if (context == null) {
            return;
        }
        File targetDir = new File(context.getFilesDir(), "data");
        SharedPreferences prefs = context.getSharedPreferences("asset_extractor", Context.MODE_PRIVATE);
        int lastExtractedVersion = prefs.getInt("extracted_version", -1);

        boolean languagesPresent = hasFile(targetDir, "languages/Arabic/numbers.fst", 100)
                && hasFile(targetDir, "languages/Arabic_fasih/language.info", 10)
                && hasFile(targetDir, "languages/Arabic_fasih/g2p.fst", 10000)
                && hasFile(targetDir, "languages/Arabic_fasih/labelling.xml", 100)
                && hasFile(targetDir, "languages/English/language.info", 10);
        boolean anyArabicVoice = !VoiceCatalog.getInstalledArabicVoices(context).isEmpty();

        if (lastExtractedVersion == ASSET_SCHEMA_VERSION && languagesPresent && anyArabicVoice) {
            ConsonantRepairHelper.syncIfNeeded(context);
            EmojiCleanupHelper.cleanupInjectedFallbackEmojis(context);
            return;
        }

        Log.i(TAG, "Extracting bundled TTS data assets to: " + targetDir.getAbsolutePath());
        boolean schemaChanged = lastExtractedVersion != ASSET_SCHEMA_VERSION;
        boolean firstInstall = schemaChanged && lastExtractedVersion < 0;
        try {
            cleanupLegacyZaydFiles(new File(targetDir, "voices/Arabic/Zayd/24000"));
            copyAssetFolder(context.getAssets(), "data/languages", new File(targetDir, "languages"), schemaChanged);

            File zaydDir = new File(targetDir, "voices/Arabic/Zayd");
            if (!anyArabicVoice || !VoiceCatalog.isVoiceFolderValid(zaydDir) || firstInstall) {
                copyAssetFolder(context.getAssets(), "data/voices/Arabic/Zayd", zaydDir, schemaChanged);
                VoiceCatalog.setInstalledVersion(context, "Zayd", 1);
            }

            File bdlDir = new File(targetDir, "voices/English/BDL");
            if (!VoiceCatalog.isVoiceFolderValid(bdlDir) || firstInstall) {
                copyAssetFolder(context.getAssets(), "data/voices/English/BDL", bdlDir, schemaChanged);
                VoiceVersionHelper.setInstalledVersionString(context, "BDL", "4.1");
            }

            // The voice folders changed underneath the in-memory voice lists.
            FasihCache.invalidate();
            UnitsPackageHelper.onAfterAssetCopy(context);
            ConsonantRepairHelper.syncIfNeeded(context);
            EmojiCleanupHelper.cleanupInjectedFallbackEmojis(context);
            prefs.edit().putInt("extracted_version", ASSET_SCHEMA_VERSION).apply();
            Log.i(TAG, "Assets extraction completed successfully");
        } catch (IOException e) {
            Log.e(TAG, "Failed to extract assets", e);
        } finally {
            FasihCache.invalidate();
        }
    }

    /** Older builds kept extra quality files next to Zayd's voice data; only these two belong there. */
    private static void cleanupLegacyZaydFiles(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            String name = file.getName();
            if (!"voice.data".equals(name) && !"bpf.txt".equals(name)) {
                file.delete();
            }
        }
    }

    private static void copyAssetFolder(AssetManager assetManager, String assetPath, File targetDir, boolean overwrite) throws IOException {
        String[] assets = assetManager.list(assetPath);
        if (assets == null || assets.length == 0) {
            // It's a file, copy it
            copyAssetFile(assetManager, assetPath, targetDir, overwrite);
            return;
        }
        // It's a directory, create it and copy contents
        if (!targetDir.exists() && !targetDir.mkdirs() && !targetDir.isDirectory()) {
            throw new IOException("Failed to create directory: " + targetDir.getAbsolutePath());
        }
        for (String asset : assets) {
            copyAssetFolder(assetManager, assetPath + "/" + asset, new File(targetDir, asset), overwrite);
        }
    }

    private static void copyAssetFile(AssetManager assetManager, String assetPath, File targetFile, boolean overwrite) throws IOException {
        // Rule and metadata files are always refreshed so fixes shipped in an update take effect;
        // large voice data is only copied when missing (or when the schema changed).
        boolean isRuleFile = assetPath.endsWith(".info") || assetPath.endsWith(".conf")
                || assetPath.endsWith(".fst") || assetPath.endsWith(".dt")
                || assetPath.endsWith("graph.txt") || assetPath.endsWith("phonemes.xml")
                || assetPath.endsWith("labelling.xml") || assetPath.endsWith("bpf.txt");
        if (!overwrite && !isRuleFile && targetFile.exists() && targetFile.length() > 0) {
            return;
        }

        File parent = targetFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create parent directory for file: " + targetFile.getAbsolutePath());
        }

        Log.d(TAG, "Copying asset: " + assetPath + " -> " + targetFile.getAbsolutePath());
        try (InputStream in = assetManager.open(assetPath);
             OutputStream out = new FileOutputStream(targetFile)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            out.flush();
        }
    }
}
