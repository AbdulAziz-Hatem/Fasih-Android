package org.pbt.fasih;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.os.StatFs;
import android.preference.PreferenceManager;
import android.text.TextUtils;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

public final class UnitsPackageHelper {
    private static final String TAG = "Fasih.UnitsPackage";
    public static final String UNIFIED_CATALOG_URL = "https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/catalog/voices.json";
    private static final String CACHE_DIR = "cache";
    private static final String UNIFIED_CACHE_FILE = "unified_catalog.json";
    private static final AtomicBoolean REFRESH_IN_FLIGHT = new AtomicBoolean(false);
    private static final Map<String, String> LANG_TAG_MAP = new HashMap<>();

    static {
        LANG_TAG_MAP.put("arabic", "ar");
        LANG_TAG_MAP.put("arabic_fasih", "ar");
        LANG_TAG_MAP.put("english", "en");
        LANG_TAG_MAP.put("french", "fr");
        LANG_TAG_MAP.put("spanish", "es");
        LANG_TAG_MAP.put("brazilian-portuguese", "pt-BR");
        LANG_TAG_MAP.put("russian", "ru");
        LANG_TAG_MAP.put("ukrainian", "uk");
        LANG_TAG_MAP.put("polish", "pl");
        LANG_TAG_MAP.put("czech", "cs");
        LANG_TAG_MAP.put("slovak", "sk");
        LANG_TAG_MAP.put("croatian", "hr");
        LANG_TAG_MAP.put("serbian", "sr");
        LANG_TAG_MAP.put("belarusian", "be");
        LANG_TAG_MAP.put("romanian", "ro");
        LANG_TAG_MAP.put("albanian", "sq");
        LANG_TAG_MAP.put("macedonian", "mk");
        LANG_TAG_MAP.put("georgian", "ka");
        LANG_TAG_MAP.put("kyrgyz", "ky");
        LANG_TAG_MAP.put("tatar", "tt");
        LANG_TAG_MAP.put("turkmen", "tk");
        LANG_TAG_MAP.put("uzbek", "uz");
        LANG_TAG_MAP.put("vietnamese", "vi");
        LANG_TAG_MAP.put("nepali", "ne");
        LANG_TAG_MAP.put("luxembourgish", "lb");
        LANG_TAG_MAP.put("setswana", "tn");
        LANG_TAG_MAP.put("esperanto", "eo");
    }

    private UnitsPackageHelper() {
    }

    /** The locale of a voice language folder ("English" → en, "Brazilian-Portuguese" → pt-BR), or null. */
    public static Locale localeForLanguage(String langId) {
        if (langId == null) {
            return null;
        }
        String tag = LANG_TAG_MAP.get(langId.trim().toLowerCase(Locale.ROOT));
        if (tag == null) {
            return null;
        }
        int dash = tag.indexOf('-');
        return dash < 0 ? new Locale(tag) : new Locale(tag.substring(0, dash), tag.substring(dash + 1));
    }

    public static boolean isUnitVoiceDir(File voiceDir) {
        if (voiceDir == null || !voiceDir.isDirectory()) {
            return false;
        }
        return new File(voiceDir, "units.bin").isFile() || new File(voiceDir, "units.bin.q").isFile();
    }

    public static boolean isUnitVoiceFolderValid(File voiceDir) {
        if (voiceDir == null || !voiceDir.isDirectory()) {
            return false;
        }
        if (!new File(voiceDir, "voice.info").isFile()) {
            return false;
        }
        File units = new File(voiceDir, "units.bin");
        File opa = new File(voiceDir, "audio.opa");
        return units.isFile() && units.length() > 1000L && opa.isFile() && opa.length() > 1000L;
    }

    public static boolean hasEnoughFreeSpace(File dir, long neededBytes) {
        if (dir == null || neededBytes <= 0L) {
            return true;
        }
        try {
            File target = dir.exists() ? dir : dir.getParentFile();
            if (target == null || !target.exists()) {
                return true;
            }
            StatFs sf = new StatFs(target.getAbsolutePath());
            return sf.getAvailableBytes() >= neededBytes;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isPrimaryUnitVoice(Context context) {
        if (context == null) {
            return false;
        }
        try {
            String resolved = VoiceSelectorHelper.getDefaultPrimaryVoice(context);
            if (TextUtils.isEmpty(resolved)) {
                return false;
            }
            File dataDir = VoiceCatalog.getDataDir(context);
            if (dataDir == null) {
                return false;
            }
            File voicesAr = new File(dataDir, "voices/Arabic");
            File direct = new File(voicesAr, resolved);
            if (isUnitVoiceDir(direct)) {
                return true;
            }
            File[] dirs = voicesAr.listFiles();
            if (dirs != null) {
                for (File d : dirs) {
                    if (d != null && d.isDirectory()) {
                        String nm = VoiceCatalog.readVoiceInfoField(new File(d, "voice.info"), "name", d.getName());
                        if (resolved.equalsIgnoreCase(nm) || resolved.equalsIgnoreCase(d.getName())) {
                            if (isUnitVoiceDir(d)) {
                                return true;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean isSecondaryUnitVoice(Context context) {
        if (context == null) {
            return false;
        }
        try {
            String sec = VoiceSelectorHelper.resolveSecondaryVoice(context);
            if (TextUtils.isEmpty(sec)) {
                return false;
            }
            File dataDir = VoiceCatalog.getDataDir(context);
            if (dataDir == null) {
                return false;
            }
            File voicesRoot = new File(dataDir, "voices");
            File[] langs = voicesRoot.listFiles();
            if (langs != null) {
                for (File ldir : langs) {
                    if (ldir != null && ldir.isDirectory()) {
                        File[] vdirs = ldir.listFiles();
                        if (vdirs != null) {
                            for (File vd : vdirs) {
                                if (vd != null && vd.isDirectory()) {
                                    String nm = VoiceCatalog.readVoiceInfoField(new File(vd, "voice.info"), "name", vd.getName());
                                    if (sec.equalsIgnoreCase(nm) || sec.equalsIgnoreCase(vd.getName())) {
                                        if (isUnitVoiceDir(vd)) {
                                            return true;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void onAfterAssetCopy(Context context) {
        try {
            if (context == null) {
                return;
            }
            try {
                SharedPreferences verSp = context.getSharedPreferences("voice_versions", Context.MODE_PRIVATE);
                if (!verSp.contains("meta_name_en_bdl") && !verSp.contains("ver_str_bdl")) {
                    verSp.edit().putString("ver_str_bdl", "4.1").putInt("ver_bdl", 4).apply();
                }
                File dataDir = VoiceCatalog.getDataDir(context);
                if (dataDir != null && !verSp.contains("meta_name_en_slt")) {
                    File oldSlt = new File(new File(dataDir, "voices"), "English/SLT");
                    if (oldSlt.isDirectory()) {
                        deleteDir(oldSlt);
                    }
                    SharedPreferences defSp = PreferenceManager.getDefaultSharedPreferences(context);
                    SharedPreferences.Editor ed = null;
                    for (String key : new String[]{"selected_secondary_voice", "voice_for_numbers", "voice_for_emojis"}) {
                        String cur = defSp.getString(key, null);
                        if ("Slt".equalsIgnoreCase(cur)) {
                            if (ed == null) ed = defSp.edit();
                            ed.putString(key, "Bdl");
                        }
                    }
                    if (ed != null) {
                        ed.apply();
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "onAfterAssetCopy warning", t);
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    public static void adaptExtractedVoicePackage(File voiceDir, VoiceCatalogData.VoiceSpec spec) throws IOException {
        try {
            if (voiceDir == null || !voiceDir.isDirectory()) {
                return;
            }
            // If Riad's NVDA pack extracted data/ inside voiceDir without unwrapping, promote data/* up
            File nestedData = new File(voiceDir, "data");
            if (nestedData.isDirectory() && new File(nestedData, "voice.info").isFile() && !new File(voiceDir, "voice.info").isFile()) {
                File[] children = nestedData.listFiles();
                if (children != null) {
                    for (File ch : children) {
                        File dst = new File(voiceDir, ch.getName());
                        if (!ch.renameTo(dst)) {
                            copyRecursive(ch, dst);
                        }
                    }
                }
                deleteDir(nestedData);
            }
            // Remove NVDA-only files if present
            for (String extra : new String[]{"manifest.ini", "doc"}) {
                File f = new File(voiceDir, extra);
                if (f.isFile()) {
                    f.delete();
                } else if (f.isDirectory()) {
                    deleteDir(f);
                }
            }
            // Unpack units.bin.q -> units.bin atomically
            File qFile = new File(voiceDir, "units.bin.q");
            File uFile = new File(voiceDir, "units.bin");
            if (qFile.isFile()) {
                unpackVqUnits(qFile, uFile);
                qFile.delete();
            }
            // Rewrite language=Arabic -> targetVoiceInfoLang (e.g., Arabic_fasih) in voice.info
            File vi = new File(voiceDir, "voice.info");
            if (vi.isFile() && spec != null) {
                String targetLang = !TextUtils.isEmpty(spec.targetVoiceInfoLang) ? spec.targetVoiceInfoLang : spec.voiceDirLang;
                if (!TextUtils.isEmpty(targetLang) && !"Arabic".equalsIgnoreCase(targetLang)) {
                    rewriteVoiceInfoLanguage(vi, targetLang);
                }
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    private static void rewriteVoiceInfoLanguage(File voiceInfo, String targetLang) throws IOException {
        try {
            StringBuilder sb = new StringBuilder();
            boolean replaced = false;
            try (BufferedReader br = new BufferedReader(new FileReader(voiceInfo))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String tr = line.trim();
                    if (tr.startsWith("language=")) {
                        sb.append("language=").append(targetLang).append('\n');
                        replaced = true;
                    } else {
                        sb.append(line).append('\n');
                    }
                }
            }
            if (!replaced) {
                sb.append("language=").append(targetLang).append('\n');
            }
            File tmp = new File(voiceInfo.getParentFile(), "voice.info.tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
                fos.getFD().sync();
            }
            if (!tmp.renameTo(voiceInfo)) {
                voiceInfo.delete();
                if (!tmp.renameTo(voiceInfo)) {
                    throw new IOException("Failed to rename voice.info");
                }
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    public static void unpackVqUnits(File src, File dst) throws IOException {
        try {
            try (RandomAccessFile raf = new RandomAccessFile(src, "r");
                 FileChannel ch = raf.getChannel()) {
                long len = ch.size();
                if (len < 36) {
                    throw new IOException("Truncated units.bin.q");
                }
                MappedByteBuffer buf = ch.map(FileChannel.MapMode.READ_ONLY, 0, len);
                buf.order(ByteOrder.LITTLE_ENDIAN);

                byte[] magic = new byte[8];
                buf.get(magic);
                if (!Arrays.equals(magic, "FSUQ0003".getBytes(StandardCharsets.US_ASCII))) {
                    throw new IOException("Invalid quantized unit table magic");
                }

                int nu = buf.getInt(8);
                int nutt = buf.getInt(12);
                int jd = buf.getInt(16);
                int nc = buf.getInt(20);
                int dStride = jd + 1;
                int rec = 16 + nc + 2 * dStride;
                int hl = 28 + 4 * jd + 20 * nutt + (nu + 7) / 8;

                int p = hl;
                int mGroups = buf.getInt(p);
                int nrest = buf.getInt(p + 4);
                p += 8;

                int[] g0 = new int[mGroups];
                int[] gl = new int[mGroups];
                byte[][] books = new byte[mGroups][];
                for (int g = 0; g < mGroups; g++) {
                    g0[g] = buf.getInt(p);
                    gl[g] = buf.getInt(p + 4);
                    p += 8;
                    int w = 2 * gl[g];
                    byte[] book = new byte[256 * w];
                    buf.position(p);
                    buf.get(book);
                    books[g] = book;
                    p += 256 * w;
                }

                int fixed = 16 + nc;
                int fixedStart = p;
                long codesStart = (long) fixedStart + (long) fixed * (long) nu;
                long ne = (long) nu + (long) nrest;

                File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
                if (tmp.exists()) {
                    tmp.delete();
                }
                try (FileOutputStream fos = new FileOutputStream(tmp);
                     BufferedOutputStream bos = new BufferedOutputStream(fos, 1024 * 1024)) {
                    byte[] hdr = new byte[hl];
                    buf.position(0);
                    buf.get(hdr);
                    byte[] outMagic = "FSUV0003".getBytes(StandardCharsets.US_ASCII);
                    System.arraycopy(outMagic, 0, hdr, 0, 8);
                    bos.write(hdr);

                    final int batch = 4096;
                    byte[] outChunk = new byte[batch * rec];
                    for (int base = 0; base < nu; base += batch) {
                        int cnt = Math.min(batch, nu - base);
                        for (int j = 0; j < fixed; j++) {
                            int colPos = fixedStart + j * nu + base;
                            for (int i = 0; i < cnt; i++) {
                                outChunk[i * rec + j] = buf.get(colPos + i);
                            }
                        }
                        for (int g = 0; g < mGroups; g++) {
                            int w = 2 * gl[g];
                            byte[] book = books[g];
                            int featOff = fixed + 2 * g0[g];
                            long codeCol = codesStart + (long) g * ne + base;
                            for (int i = 0; i < cnt; i++) {
                                int code = buf.get((int) (codeCol + i)) & 0xFF;
                                System.arraycopy(book, code * w, outChunk, i * rec + featOff, w);
                            }
                        }
                        bos.write(outChunk, 0, cnt * rec);
                    }

                    if (nrest > 0) {
                        int edgeBytes = 2 * dStride;
                        byte[] restChunk = new byte[batch * edgeBytes];
                        for (int base = 0; base < nrest; base += batch) {
                            int cnt = Math.min(batch, nrest - base);
                            for (int g = 0; g < mGroups; g++) {
                                int w = 2 * gl[g];
                                byte[] book = books[g];
                                int featOff = 2 * g0[g];
                                long codeCol = codesStart + (long) g * ne + nu + base;
                                for (int i = 0; i < cnt; i++) {
                                    int code = buf.get((int) (codeCol + i)) & 0xFF;
                                    System.arraycopy(book, code * w, restChunk, i * edgeBytes + featOff, w);
                                }
                            }
                            bos.write(restChunk, 0, cnt * edgeBytes);
                        }
                    }
                    bos.flush();
                    fos.getFD().sync();
                }
                if (!tmp.renameTo(dst)) {
                    if (dst.exists()) {
                        dst.delete();
                    }
                    if (!tmp.renameTo(dst)) {
                        throw new IOException("Failed to rename unpacked units.bin");
                    }
                }
            }
        } finally {
            FasihCache.invalidate();
        }
    }

    public static Locale getAppLocale(Context context) {
        if (context != null) {
            try {
                Configuration cfg = context.getResources().getConfiguration();
                if (Build.VERSION.SDK_INT >= 24 && !cfg.getLocales().isEmpty()) {
                    return cfg.getLocales().get(0);
                }
                if (cfg.locale != null) {
                    return cfg.locale;
                }
            } catch (Throwable ignored) {
            }
        }
        return Locale.getDefault();
    }

    public static String getLocalizedLanguageName(Context context, String langId) {
        if (TextUtils.isEmpty(langId)) {
            return "";
        }
        if ("Arabic".equalsIgnoreCase(langId) || "Arabic_fasih".equalsIgnoreCase(langId)) {
            if (context != null) {
                try {
                    return context.getString(R.string.lang_arabic);
                } catch (Throwable ignored) {
                }
            }
        }
        String key = langId.trim().toLowerCase(Locale.ROOT);
        String tag = LANG_TAG_MAP.get(key);
        if (tag != null) {
            try {
                Locale appLoc = getAppLocale(context);
                Locale target = Locale.forLanguageTag(tag);
                String disp = target.getDisplayName(appLoc);
                if (!TextUtils.isEmpty(disp) && !disp.equalsIgnoreCase(tag)) {
                    return Character.toUpperCase(disp.charAt(0)) + disp.substring(1);
                }
            } catch (Throwable ignored) {
            }
        }
        List<VoiceCatalogData.LanguageSpec> langs = getCachedUnifiedLanguages(context);
        if (langs != null) {
            boolean ar = VoiceCatalog.isArabicLocale(context);
            for (VoiceCatalogData.LanguageSpec ls : langs) {
                if (ls.id.equalsIgnoreCase(langId)) {
                    return ar ? ls.nameAr : ls.nameEn;
                }
            }
        }
        return langId;
    }

    /** Unified language catalog (bundled + downloaded); cached by {@link FasihCache}. */
    public static List<VoiceCatalogData.LanguageSpec> getCachedUnifiedLanguages(Context context) {
        return FasihCache.unifiedLanguages(context);
    }

    public static List<VoiceCatalogData.LanguageSpec> getCachedUnifiedLanguagesUncached(Context context) {
        if (context == null) {
            return null;
        }
        try {
            File f = new File(new File(context.getFilesDir(), CACHE_DIR), UNIFIED_CACHE_FILE);
            if (!f.isFile() || f.length() < 20) {
                return null;
            }
            byte[] data = new byte[(int) f.length()];
            try (FileInputStream fis = new FileInputStream(f)) {
                int off = 0;
                while (off < data.length) {
                    int n = fis.read(data, off, data.length - off);
                    if (n < 0) break;
                    off += n;
                }
                List<VoiceCatalogData.LanguageSpec> parsed = parseUnifiedCatalogJson(new String(data, 0, off, StandardCharsets.UTF_8));
                if (parsed != null && !parsed.isEmpty()) {
                    return parsed;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static List<VoiceCatalogData.VoiceSpec> getCachedArabicVoices(Context context) {
        List<VoiceCatalogData.LanguageSpec> langs = getCachedUnifiedLanguages(context);
        if (langs != null) {
            for (VoiceCatalogData.LanguageSpec ls : langs) {
                if (ls.isArabic && ls.voices != null && !ls.voices.isEmpty()) {
                    return ls.voices;
                }
            }
        }
        return null;
    }

    public static List<VoiceCatalogData.LanguageSpec> fetchAndCacheUnifiedCatalog(Context context) {
        if (context == null || !VoiceCatalog.isNetworkAvailable(context)) {
            return null;
        }
        HttpURLConnection conn = null;
        BufferedInputStream bis = null;
        try {
            conn = (HttpURLConnection) new URL(UNIFIED_CATALOG_URL + "?t=" + System.currentTimeMillis()).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setUseCaches(false);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("User-Agent", "Fasih-Android");
            if (conn.getResponseCode() != 200) {
                return null;
            }
            bis = new BufferedInputStream(conn.getInputStream(), 8192);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = bis.read(buf)) != -1) {
                total += n;
                if (total > 2 * 1024 * 1024) {
                    return null;
                }
                baos.write(buf, 0, n);
            }
            byte[] raw = baos.toByteArray();
            List<VoiceCatalogData.LanguageSpec> parsed = parseUnifiedCatalogJson(new String(raw, StandardCharsets.UTF_8));
            if (parsed == null || parsed.isEmpty()) {
                return null;
            }
            VoiceVersionHelper.snapshotInstalledArabicMetadata(context);
            File cacheDir = new File(context.getFilesDir(), CACHE_DIR);
            if (!cacheDir.exists()) {
                cacheDir.mkdirs();
            }
            File target = new File(cacheDir, UNIFIED_CACHE_FILE);
            File tmp = new File(cacheDir, UNIFIED_CACHE_FILE + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(raw);
                fos.flush();
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) target.delete();
                tmp.renameTo(target);
            }
            return parsed;
        } catch (Throwable t) {
            Log.w(TAG, "Failed fetching unified catalog", t);
            return null;
        } finally {
            try { if (bis != null) bis.close(); } catch (Throwable ignored) {}
            if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) {}
        }
    }

    public static void refreshUnifiedCatalogAsync(final Context context, final Runnable onUpdated) {
        if (context == null || !VoiceCatalog.isNetworkAvailable(context)) {
            return;
        }
        if (!REFRESH_IN_FLIGHT.compareAndSet(false, true)) {
            return;
        }
        final Context appCtx = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    List<VoiceCatalogData.LanguageSpec> res = fetchAndCacheUnifiedCatalog(appCtx);
                    if (res != null && !res.isEmpty() && onUpdated != null) {
                        onUpdated.run();
                    }
                } finally {
                    REFRESH_IN_FLIGHT.set(false);
                }
            }
        }, "Fasih-CatalogRefresh").start();
    }

    private static String optStringSafe(JSONObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) {
            return fallback;
        }
        String val = obj.optString(key, fallback);
        if (val == null || "null".equalsIgnoreCase(val.trim())) {
            return fallback;
        }
        return val.trim();
    }

    public static List<VoiceCatalogData.LanguageSpec> parseUnifiedCatalogJson(String jsonStr) {
        List<VoiceCatalogData.LanguageSpec> out = new ArrayList<>();
        if (TextUtils.isEmpty(jsonStr)) {
            return out;
        }
        try {
            JSONObject root = new JSONObject(jsonStr);
            JSONArray langs = root.optJSONArray("languages");
            if (langs == null) {
                return out;
            }
            for (int i = 0; i < langs.length(); i++) {
                JSONObject lo = langs.optJSONObject(i);
                if (lo == null) continue;
                String lid = optStringSafe(lo, "id", "");
                if (lid.isEmpty()) continue;
                String lnameEn = optStringSafe(lo, "nameEn", lid);
                String lnameAr = optStringSafe(lo, "nameAr", lnameEn);
                String lDataUrl = optStringSafe(lo, "dataUrl", "");
                String lDataMd5 = optStringSafe(lo, "dataMd5", "");
                boolean isAr = lo.optBoolean("isArabic", "Arabic".equalsIgnoreCase(lid));
                JSONArray vArr = lo.optJSONArray("voices");
                List<VoiceCatalogData.VoiceSpec> vList = new ArrayList<>();
                if (vArr != null) {
                    for (int j = 0; j < vArr.length(); j++) {
                        JSONObject vo = vArr.optJSONObject(j);
                        if (vo == null) continue;
                        String vid = optStringSafe(vo, "id", "");
                        String vUrl = optStringSafe(vo, "dataUrl", "");
                        if (vid.isEmpty() || vUrl.isEmpty()) continue;
                        String vNameEn = optStringSafe(vo, "nameEn", vid);
                        String vNameAr = optStringSafe(vo, "nameAr", vNameEn);
                        String vLangId = optStringSafe(vo, "languageId", lid);
                        String vTargetLang = optStringSafe(vo, "voiceDirLang", vLangId);
                        String diskDirLang = isAr ? "Arabic" : vTargetLang;
                        String verStr = VoiceVersionHelper.parseJsonVersion(vo);
                        int verMajor = VoiceVersionHelper.extractMajorInt(verStr);
                        String vMd5 = optStringSafe(vo, "dataMd5", "");
                        String vSha = optStringSafe(vo, "sha256", "");
                        long size = vo.optLong("sizeBytes", 0L);
                        String sUrl = optStringSafe(vo, "sampleUrl", "");
                        boolean hasSample = vo.optBoolean("hasSample", !sUrl.isEmpty()) && !sUrl.isEmpty();
                        boolean hasRepair = vo.optBoolean("hasConsonantRepair", false);
                        String vGender = optStringSafe(vo, "gender", "");
                        String vQuality = optStringSafe(vo, "quality", "");
                        VoiceCatalogData.VoiceSpec spec = new VoiceCatalogData.VoiceSpec(
                            vid, vNameEn, vNameAr, vLangId, diskDirLang, verMajor,
                            vUrl, vMd5.isEmpty() ? null : vMd5, vSha.isEmpty() ? null : vSha,
                            size, sUrl.isEmpty() ? null : sUrl, hasSample, hasRepair
                        );
                        spec.versionName = verStr;
                        spec.targetVoiceInfoLang = vTargetLang;
                        spec.gender = vGender.toLowerCase(Locale.ROOT);
                        spec.quality = vQuality.toLowerCase(Locale.ROOT);
                        vList.add(spec);
                    }
                }
                out.add(new VoiceCatalogData.LanguageSpec(
                    lid, lnameEn, lnameAr,
                    lDataUrl.isEmpty() ? null : lDataUrl,
                    lDataMd5.isEmpty() ? null : lDataMd5,
                    isAr, vList
                ));
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed parsing unified catalog", t);
        }
        return out;
    }

    private static void copyRecursive(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.exists() && !dst.mkdirs()) {
                throw new IOException("mkdirs failed: " + dst);
            }
            File[] kids = src.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    copyRecursive(k, new File(dst, k.getName()));
                }
            }
        } else {
            File p = dst.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            byte[] buf = new byte[32768];
            try (FileInputStream fis = new FileInputStream(src);
                 FileOutputStream fos = new FileOutputStream(dst)) {
                int n;
                while ((n = fis.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                }
            }
        }
    }

    private static void deleteDir(File dir) {
        try {
            File[] kids = dir.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    if (k.isDirectory()) deleteDir(k);
                    else k.delete();
                }
            }
            dir.delete();
        } finally {
            FasihCache.invalidate();
        }
    }
}
