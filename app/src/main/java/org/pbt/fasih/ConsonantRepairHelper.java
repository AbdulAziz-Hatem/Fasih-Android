package org.pbt.fasih;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Consonant sound repair" and the other voice variants of the Fasih add-on: which voices support
 * it, applying FPAT binary patches to voice data, and reloading the engine after a change.
 */
public final class ConsonantRepairHelper {
    /** Extra of the config-change broadcast: the engine must reload its voice files. */
    public static final String EXTRA_RELOAD_ENGINE = "reload_engine";

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "RHVoice-RepairWorker");
        thread.setDaemon(true);
        return thread;
    });
    private static final ExecutorService RELOAD_WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "RHVoice-RepairReload");
        thread.setDaemon(true);
        return thread;
    });

    /** FPAT header: "FPAT" and the number of hunks (little endian). */
    private static final int HEADER_SIZE = 8;
    /** Each hunk: offset (8 bytes) and length (4 bytes), followed by the replacement bytes. */
    private static final int HUNK_HEADER_SIZE = 12;

    private ConsonantRepairHelper() {
    }

    public static boolean isSyncNeeded(Context context) {
        return FasihQualityHelper.isSyncNeeded(context);
    }

    public static void setupCard(Activity activity) {
        FasihQualityHelper.setupGeneralSettingsCard(activity);
    }

    public static boolean syncIfNeeded(Context context) {
        return FasihQualityHelper.syncIfNeeded(context);
    }

    public static void updateCard(Activity activity) {
        FasihQualityHelper.updateGeneralSettingsCard(activity);
    }

    public static boolean isCompatibleVoice(String voice) {
        return isCompatibleVoice(null, voice);
    }

    /**
     * True when {@code voice} (name or folder) supports consonant repair: it ships a repair patch,
     * or the catalog says so. Zayd never does.
     */
    public static boolean isCompatibleVoice(Context context, String voice) {
        if (voice == null) {
            return false;
        }
        String wanted = voice.trim();
        if (wanted.isEmpty() || "Zayd".equalsIgnoreCase(wanted)) {
            return false;
        }
        if (context != null) {
            File[] folders = new File(new File(context.getFilesDir(), "data"), "voices/Arabic").listFiles();
            if (folders != null) {
                for (File folder : folders) {
                    if (folder == null || !folder.isDirectory()) {
                        continue;
                    }
                    String name = VoiceCatalog.readVoiceInfoField(new File(folder, "voice.info"), "name", folder.getName());
                    if (wanted.equalsIgnoreCase(folder.getName()) || wanted.equalsIgnoreCase(name)) {
                        File patch = new File(folder, "variants/repair.patch");
                        if (patch.isFile() && patch.length() > HEADER_SIZE) {
                            return true;
                        }
                    }
                }
            }
            for (VoiceCatalogData.VoiceSpec spec : VoiceCatalog.getCachedArabicVoices(context)) {
                if (isSpec(spec, wanted)) {
                    return spec.hasConsonantRepair;
                }
            }
        }
        for (VoiceCatalogData.VoiceSpec spec : VoiceCatalogData.getDefaultArabicVoices()) {
            if (isSpec(spec, wanted)) {
                return spec.hasConsonantRepair;
            }
        }
        return false;
    }

    private static boolean isSpec(VoiceCatalogData.VoiceSpec spec, String voice) {
        return voice.equalsIgnoreCase(spec.id) || voice.equalsIgnoreCase(spec.nameEn) || voice.equals(spec.nameAr);
    }

    /** True when the broadcast asks for a reload or the voice files are out of date with the settings. */
    public static boolean shouldReloadEngine(Context context, Intent intent) {
        if (intent != null && intent.getBooleanExtra(EXTRA_RELOAD_ENGINE, false)) {
            return true;
        }
        return isSyncNeeded(context);
    }

    /** Runs an engine reload on its own thread, one at a time. */
    public static void submitReload(Runnable reload) {
        if (reload != null) {
            RELOAD_WORKER.execute(reload);
        }
    }

    /** Rewrites the voice files for the current settings, then asks the service to reload the engine. */
    public static void applyAndNotify(Context context) {
        if (context == null) {
            return;
        }
        final Context appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        WORKER.execute(() -> {
            syncIfNeeded(appContext);
            Intent intent = new Intent(RHVoiceService.ACTION_CONFIG_CHANGE);
            intent.putExtra(EXTRA_RELOAD_ENGINE, true);
            try {
                LocalBroadcastManager.getInstance(appContext).sendBroadcast(intent);
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Writes {@code base} with an FPAT patch applied to {@code out}. Hunks must be in increasing
     * offset order and must not overlap; each replaces as many bytes as it carries.
     */
    public static void applyPatchStreaming(InputStream base, InputStream patch, OutputStream out) throws IOException {
        byte[] header = new byte[HEADER_SIZE];
        readFully(patch, header, HEADER_SIZE);
        if (header[0] != 'F' || header[1] != 'P' || header[2] != 'A' || header[3] != 'T') {
            throw new IOException("Invalid FPAT header");
        }
        long hunks = readUInt32LE(header, 4);
        byte[] hunkHeader = new byte[HUNK_HEADER_SIZE];
        byte[] buffer = new byte[65536];
        long cursor = 0;
        for (long index = 0; index < hunks; index++) {
            readFully(patch, hunkHeader, HUNK_HEADER_SIZE);
            long offset = readUInt64LE(hunkHeader, 0);
            long length = readUInt32LE(hunkHeader, 8);
            if (offset < cursor) {
                throw new IOException("Invalid FPAT hunk at index " + index + ": off=" + offset
                        + ", cursor=" + cursor + ", ln=" + length);
            }
            copyExact(base, out, offset - cursor, buffer);
            if (length > 0) {
                skipExact(base, length, buffer);
                copyExact(patch, out, length, buffer);
            }
            cursor = offset + length;
        }
        copyUntilEof(base, out, buffer);
    }

    private static void readFully(InputStream in, byte[] buffer, int count) throws IOException {
        int done = 0;
        while (done < count) {
            int read = in.read(buffer, done, count - done);
            if (read < 0) {
                throw new EOFException("Unexpected EOF after " + done + " of " + count + " bytes");
            }
            done += read;
        }
    }

    private static void copyExact(InputStream in, OutputStream out, long count, byte[] buffer) throws IOException {
        while (count > 0) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, count));
            if (read < 0) {
                throw new EOFException("Unexpected EOF while copying, remaining=" + count);
            }
            out.write(buffer, 0, read);
            count -= read;
        }
    }

    private static void skipExact(InputStream in, long count, byte[] buffer) throws IOException {
        while (count > 0) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, count));
            if (read < 0) {
                throw new EOFException("Unexpected EOF while skipping, remaining=" + count);
            }
            count -= read;
        }
    }

    private static void copyUntilEof(InputStream in, OutputStream out, byte[] buffer) throws IOException {
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
    }

    private static long readUInt32LE(byte[] bytes, int at) {
        return (bytes[at] & 0xFFL) | ((bytes[at + 1] & 0xFFL) << 8) | ((bytes[at + 2] & 0xFFL) << 16)
                | ((bytes[at + 3] & 0xFFL) << 24);
    }

    private static long readUInt64LE(byte[] bytes, int at) throws IOException {
        long low = readUInt32LE(bytes, at);
        long high = readUInt32LE(bytes, at + 4);
        if ((high & 0x80000000L) != 0) {
            throw new IOException("Offset exceeds signed 64-bit range");
        }
        return (high << 32) | low;
    }
}
