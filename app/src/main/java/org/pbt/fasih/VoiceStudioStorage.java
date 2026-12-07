package org.pbt.fasih;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Persists Voice Studio recordings in the Fasih corpus layout:
 * <pre>
 *   files/voice_studio/
 *     metadata.csv   ("0001|...")
 *     wavs/0001.wav  (24 kHz, 16-bit PCM, mono)
 * </pre>
 */
public final class VoiceStudioStorage {
    private static final String PREFS_NAME = "fasih_voice_studio";
    private static final String KEY_CONSENT = "consent_accepted";
    private static final String KEY_BASELINE_DBFS = "baseline_noise_dbfs";
    private static final long MIN_FREE_BYTES = 50L * 1024L * 1024L;

    private VoiceStudioStorage() {
    }

    public static File getRootDir(Context context) {
        return new File(context.getFilesDir(), "voice_studio");
    }

    public static File getWavsDir(Context context) {
        return new File(getRootDir(context), "wavs");
    }

    public static File getWavFile(Context context, String promptId) {
        return new File(getWavsDir(context), promptId + ".wav");
    }

    public static File getMetadataFile(Context context) {
        return new File(getRootDir(context), "metadata.csv");
    }

    public static boolean hasEnoughFreeSpace(Context context) {
        File dir = context.getFilesDir();
        return dir != null && dir.getUsableSpace() >= MIN_FREE_BYTES;
    }

    public static boolean isConsentAccepted(Context context) {
        return prefs(context).getBoolean(KEY_CONSENT, false);
    }

    public static void setConsentAccepted(Context context, boolean accepted) {
        prefs(context).edit().putBoolean(KEY_CONSENT, accepted).apply();
    }

    public static double getBaselineNoiseDbfs(Context context) {
        if (!prefs(context).contains(KEY_BASELINE_DBFS)) {
            return Double.NaN;
        }
        return Float.valueOf(prefs(context).getFloat(KEY_BASELINE_DBFS, -100f)).doubleValue();
    }

    public static void setBaselineNoiseDbfs(Context context, double dbfs) {
        if (Double.isNaN(dbfs)) {
            prefs(context).edit().remove(KEY_BASELINE_DBFS).apply();
        } else {
            prefs(context).edit().putFloat(KEY_BASELINE_DBFS, (float) dbfs).apply();
        }
    }

    public static boolean hasRecording(Context context, String promptId) {
        File f = getWavFile(context, promptId);
        return f.isFile() && f.length() > 44;
    }

    public static int countCompleted(Context context, List<VoiceStudioPrompt> prompts) {
        int count = 0;
        for (VoiceStudioPrompt p : prompts) {
            if (hasRecording(context, p.id)) {
                count++;
            }
        }
        return count;
    }

    public static int findFirstUnrecordedIndex(Context context, List<VoiceStudioPrompt> prompts) {
        for (int i = 0; i < prompts.size(); i++) {
            if (!hasRecording(context, prompts.get(i).id)) {
                return i;
            }
        }
        return 0;
    }

    /** Estimates total recorded audio duration in seconds across completed WAV files. */
    public static double getTotalDurationSeconds(Context context, List<VoiceStudioPrompt> prompts) {
        long dataBytes = 0L;
        for (VoiceStudioPrompt p : prompts) {
            File f = getWavFile(context, p.id);
            if (f.isFile() && f.length() > 44) {
                dataBytes += (f.length() - 44L);
            }
        }
        return dataBytes / (double) (VoiceQualityGate.SAMPLE_RATE * 2L);
    }

    /** Saves a 24 kHz mono PCM-16 WAV atomically and updates metadata.csv. */
    public static void saveTake(Context context, VoiceStudioPrompt prompt,
                                short[] samples, List<VoiceStudioPrompt> allPrompts) throws IOException {
        File wavsDir = getWavsDir(context);
        if (!wavsDir.exists() && !wavsDir.mkdirs()) {
            throw new IOException("Failed to create wavs directory");
        }
        File target = getWavFile(context, prompt.id);
        File tmp = new File(wavsDir, prompt.id + ".wav.tmp");
        writeWavPcm16(tmp, samples, VoiceQualityGate.SAMPLE_RATE);
        if (target.exists() && !target.delete()) {
            throw new IOException("Failed to replace existing wav file");
        }
        if (!tmp.renameTo(target)) {
            throw new IOException("Failed to commit wav file");
        }
        writeMetadataCsv(context, allPrompts);
    }

    public static void writeMetadataCsv(Context context, List<VoiceStudioPrompt> allPrompts) throws IOException {
        File root = getRootDir(context);
        if (!root.exists() && !root.mkdirs()) {
            throw new IOException("Failed to create studio root directory");
        }
        StringBuilder sb = new StringBuilder();
        for (VoiceStudioPrompt p : allPrompts) {
            if (hasRecording(context, p.id)) {
                sb.append(p.id).append('|').append(p.text).append('\n');
            }
        }
        File target = getMetadataFile(context);
        File tmp = new File(root, "metadata.csv.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            fos.getFD().sync();
        }
        if (target.exists() && !target.delete()) {
            throw new IOException("Failed to replace metadata.csv");
        }
        if (!tmp.renameTo(target)) {
            throw new IOException("Failed to commit metadata.csv");
        }
    }

    public static void deleteAll(Context context) {
        deleteRecursive(getRootDir(context));
        prefs(context).edit().remove(KEY_BASELINE_DBFS).apply();
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static void writeWavPcm16(File outFile, short[] samples, int sampleRate) throws IOException {
        int dataBytes = samples.length * 2;
        int byteRate = sampleRate * 2;
        try (BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(outFile))) {
            // RIFF header (44 bytes)
            bos.write(new byte[]{'R', 'I', 'F', 'F'});
            writeIntLE(bos, 36 + dataBytes);
            bos.write(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
            writeIntLE(bos, 16); // PCM subchunk size
            writeShortLE(bos, (short) 1); // PCM format
            writeShortLE(bos, (short) 1); // Mono
            writeIntLE(bos, sampleRate);
            writeIntLE(bos, byteRate);
            writeShortLE(bos, (short) 2); // Block align
            writeShortLE(bos, (short) 16); // Bits per sample
            bos.write(new byte[]{'d', 'a', 't', 'a'});
            writeIntLE(bos, dataBytes);

            byte[] buf = new byte[Math.min(8192, Math.max(2, dataBytes))];
            int bi = 0;
            for (short s : samples) {
                buf[bi++] = (byte) (s & 0xFF);
                buf[bi++] = (byte) ((s >> 8) & 0xFF);
                if (bi == buf.length) {
                    bos.write(buf, 0, bi);
                    bi = 0;
                }
            }
            if (bi > 0) {
                bos.write(buf, 0, bi);
            }
            bos.flush();
        }
    }

    private static void writeIntLE(BufferedOutputStream out, int v) throws IOException {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 24) & 0xFF);
    }

    private static void writeShortLE(BufferedOutputStream out, short v) throws IOException {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
