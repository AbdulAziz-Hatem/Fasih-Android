package org.pbt.fasih;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;

/**
 * Removes emoji.fst files that an earlier version copied from the English or Setswana language
 * into other languages, where they made the engine read emojis in the wrong language. Only files
 * identical to those copies (same size and SHA-256) are removed.
 */
public final class EmojiCleanupHelper {
    private static final String ENGLISH_EMOJI_SHA256 = "cdf4fe938dcc4b857f82e363bd6725141503a18cde8f10a2e477e3602ef41f43";
    private static final long ENGLISH_EMOJI_SIZE = 80119;
    private static final String SETSWANA_EMOJI_SHA256 = "298c9807720964921f07d0b096135345e9f9d385df5aeb55d83b16f485c114fc";
    private static final long SETSWANA_EMOJI_SIZE = 365580;

    private EmojiCleanupHelper() {
    }

    public static void cleanupInjectedFallbackEmojis(Context context) {
        if (context == null) {
            return;
        }
        try {
            File filesDir = context.getFilesDir();
            if (filesDir != null) {
                cleanupInjectedFallbackEmojisInDir(new File(filesDir, "data"));
            }
        } catch (Throwable ignored) {
        }
    }

    /** Cleans the languages under {@code dataDir} (English keeps its own file). */
    public static void cleanupInjectedFallbackEmojisInDir(File dataDir) {
        if (dataDir == null || !dataDir.isDirectory()) {
            return;
        }
        File[] languages = new File(dataDir, "languages").listFiles();
        if (languages == null) {
            return;
        }
        for (File language : languages) {
            if (language == null || !language.isDirectory() || "English".equalsIgnoreCase(language.getName())) {
                continue;
            }
            File emoji = new File(language, "emoji.fst");
            if (!emoji.isFile()) {
                continue;
            }
            long length = emoji.length();
            boolean copiedEnglish = length == ENGLISH_EMOJI_SIZE && ENGLISH_EMOJI_SHA256.equalsIgnoreCase(sha256Hex(emoji));
            boolean copiedSetswana = length == SETSWANA_EMOJI_SIZE && SETSWANA_EMOJI_SHA256.equalsIgnoreCase(sha256Hex(emoji));
            if (copiedEnglish || copiedSetswana) {
                emoji.delete();
            }
        }
    }

    /** Lower-case hex SHA-256 of {@code file}, or an empty string if it cannot be read. */
    private static String sha256Hex(File file) {
        InputStream in = null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            in = new FileInputStream(file);
            byte[] buffer = new byte[16384];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            byte[] hash = digest.digest();
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                int value = b & 0xFF;
                if (value < 0x10) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(value));
            }
            return hex.toString();
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
