package org.pbt.fasih;

import android.content.Context;
import android.speech.tts.Voice;
import android.text.TextUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * In-memory memoization for the voice catalog and the installed-voice scans.
 *
 * Before this class every utterance parsed the whole unified catalog JSON from disk and
 * re-scanned every voice folder (and read every voice.info) dozens of times. The cached
 * values are validated against a cheap on-disk signature (sizes and modification times of
 * the catalog file and of every voice folder), so any install, update or deletion is seen
 * immediately; within a short window the signature check itself is skipped.
 *
 * Callers always receive fresh list copies because several call sites reorder or extend
 * the lists they get back.
 */
public final class FasihCache {
    private static final long FAST_WINDOW_MS = 400L;

    private static volatile Context sApp;
    private static volatile int sGeneration = 0;
    private static final Object LOCK = new Object();

    // Unified catalog (parsed JSON).
    private static String sLangKey;
    private static List<VoiceCatalogData.LanguageSpec> sLangs;

    // Installed voice scans.
    private static String sArKey;
    private static long sArStamp;
    private static int sArGen = -1;
    private static List<VoiceCatalog.InstalledVoice> sAr;

    private static String sSecKey;
    private static long sSecStamp;
    private static int sSecGen = -1;
    private static List<VoiceCatalog.InstalledVoice> sSec;

    // isArabicVoice memo, tied to the current Arabic/catalog snapshot.
    private static Object sArabicMemoOwner;
    private static Object sArabicMemoCatalog;
    private static final Map<String, Boolean> ARABIC_MEMO = new HashMap<>();

    private FasihCache() {
    }

    public static void setApp(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        sApp = app != null ? app : context;
    }

    public static Context app() {
        return sApp;
    }

    private static Context remember(Context context) {
        if (context != null && sApp == null) {
            setApp(context);
        }
        return context;
    }

    /** Drops every cached scan; called after asset extraction, installs and deletions. */
    public static void invalidate() {
        synchronized (LOCK) {
            sGeneration++;
            sLangKey = null;
            sLangs = null;
            sArKey = null;
            sAr = null;
            sSecKey = null;
            sSec = null;
            sArabicMemoOwner = null;
            sArabicMemoCatalog = null;
            ARABIC_MEMO.clear();
        }
    }

    // ------------------------------------------------------------------ catalog

    private static String catalogKey(Context context) {
        try {
            File f = new File(new File(context.getFilesDir(), "cache"), "unified_catalog.json");
            if (!f.isFile()) {
                return "none";
            }
            return f.length() + ":" + f.lastModified();
        } catch (Throwable t) {
            return "err";
        }
    }

    private static List<VoiceCatalogData.LanguageSpec> copyLanguages(List<VoiceCatalogData.LanguageSpec> src) {
        if (src == null) {
            return null;
        }
        ArrayList<VoiceCatalogData.LanguageSpec> out = new ArrayList<>(src.size());
        for (int i = 0; i < src.size(); i++) {
            VoiceCatalogData.LanguageSpec l = src.get(i);
            if (l == null) {
                out.add(null);
                continue;
            }
            List<VoiceCatalogData.VoiceSpec> voices = l.voices == null ? null : new ArrayList<>(l.voices);
            out.add(new VoiceCatalogData.LanguageSpec(l.id, l.nameEn, l.nameAr, l.dataUrl, l.dataMd5, l.isArabic, voices));
        }
        return out;
    }

    private static List<VoiceCatalogData.LanguageSpec> languagesShared(Context context) {
        String key = catalogKey(context);
        synchronized (LOCK) {
            if (key.equals(sLangKey)) {
                return sLangs;
            }
        }
        List<VoiceCatalogData.LanguageSpec> parsed = UnitsPackageHelper.getCachedUnifiedLanguagesUncached(context);
        synchronized (LOCK) {
            sLangKey = key;
            sLangs = parsed;
        }
        return parsed;
    }

    public static List<VoiceCatalogData.LanguageSpec> unifiedLanguages(Context context) {
        if (context == null) {
            return null;
        }
        remember(context);
        try {
            return copyLanguages(languagesShared(context));
        } catch (Throwable t) {
            return UnitsPackageHelper.getCachedUnifiedLanguagesUncached(context);
        }
    }

    // ------------------------------------------------------------ voice scans

    private static void appendDirSignature(StringBuilder sb, File dir) {
        sb.append(dir.lastModified()).append('|');
        File[] voices = dir.listFiles();
        if (voices == null) {
            return;
        }
        for (File v : voices) {
            if (v == null) {
                continue;
            }
            sb.append(v.getName()).append(':').append(v.lastModified());
            File info = new File(v, "voice.info");
            sb.append(':').append(info.length()).append(':').append(info.lastModified());
            sb.append(':').append(new File(v, "24000/voice.data").length());
            sb.append(':').append(new File(v, "16000/voice.data").length());
            sb.append(':').append(new File(v, "units.bin").length());
            sb.append(':').append(new File(v, "audio.opa").length());
            sb.append(';');
        }
    }

    private static String localeKey(Context context) {
        try {
            Locale l = UnitsPackageHelper.getAppLocale(context);
            return l == null ? "" : l.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String arabicKey(Context context) {
        StringBuilder sb = new StringBuilder(512);
        sb.append(localeKey(context)).append('#').append(catalogKey(context)).append('#');
        File data = VoiceCatalog.getDataDir(context);
        if (data != null) {
            appendDirSignature(sb, new File(data, "voices/Arabic"));
        }
        return sb.toString();
    }

    private static String secondaryKey(Context context) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append(localeKey(context)).append('#').append(catalogKey(context)).append('#');
        File data = VoiceCatalog.getDataDir(context);
        if (data != null) {
            File voices = new File(data, "voices");
            sb.append(voices.lastModified()).append('#');
            File[] langs = voices.listFiles();
            if (langs != null) {
                for (File lang : langs) {
                    if (lang == null || !lang.isDirectory() || "Arabic".equalsIgnoreCase(lang.getName())) {
                        continue;
                    }
                    sb.append(lang.getName()).append('{');
                    appendDirSignature(sb, lang);
                    sb.append('}');
                }
            }
        }
        return sb.toString();
    }

    public static List<VoiceCatalog.InstalledVoice> installedArabic(Context context) {
        if (context == null) {
            return VoiceCatalog.getInstalledArabicVoicesUncached(null);
        }
        remember(context);
        try {
            long now = System.currentTimeMillis();
            String loc = localeKey(context);
            synchronized (LOCK) {
                if (sAr != null && sArGen == sGeneration && now - sArStamp >= 0 && now - sArStamp < FAST_WINDOW_MS
                        && sArKey != null && sArKey.startsWith(loc + "#")) {
                    return new ArrayList<>(sAr);
                }
            }
            String key = arabicKey(context);
            int gen;
            synchronized (LOCK) {
                gen = sGeneration;
                if (sAr != null && sArGen == gen && key.equals(sArKey)) {
                    sArStamp = now;
                    return new ArrayList<>(sAr);
                }
            }
            List<VoiceCatalog.InstalledVoice> fresh = VoiceCatalog.getInstalledArabicVoicesUncached(context);
            synchronized (LOCK) {
                if (gen == sGeneration) {
                    sAr = new ArrayList<>(fresh);
                    sArKey = key;
                    sArGen = gen;
                    sArStamp = System.currentTimeMillis();
                }
            }
            return new ArrayList<>(fresh);
        } catch (Throwable t) {
            return VoiceCatalog.getInstalledArabicVoicesUncached(context);
        }
    }

    public static List<VoiceCatalog.InstalledVoice> installedSecondary(Context context) {
        if (context == null) {
            return VoiceCatalog.getInstalledSecondaryVoicesUncached(null);
        }
        remember(context);
        try {
            long now = System.currentTimeMillis();
            String loc = localeKey(context);
            synchronized (LOCK) {
                if (sSec != null && sSecGen == sGeneration && now - sSecStamp >= 0 && now - sSecStamp < FAST_WINDOW_MS
                        && sSecKey != null && sSecKey.startsWith(loc + "#")) {
                    return new ArrayList<>(sSec);
                }
            }
            String key = secondaryKey(context);
            int gen;
            synchronized (LOCK) {
                gen = sGeneration;
                if (sSec != null && sSecGen == gen && key.equals(sSecKey)) {
                    sSecStamp = now;
                    return new ArrayList<>(sSec);
                }
            }
            List<VoiceCatalog.InstalledVoice> fresh = VoiceCatalog.getInstalledSecondaryVoicesUncached(context);
            synchronized (LOCK) {
                if (gen == sGeneration) {
                    sSec = new ArrayList<>(fresh);
                    sSecKey = key;
                    sSecGen = gen;
                    sSecStamp = System.currentTimeMillis();
                }
            }
            return new ArrayList<>(fresh);
        } catch (Throwable t) {
            return VoiceCatalog.getInstalledSecondaryVoicesUncached(context);
        }
    }

    /**
     * Same answer as the original VoiceCatalog.isArabicVoice, but a missing context now falls
     * back to the application context (the audio filter used to pass null, which made every
     * Arabic voice except Zayd look like a secondary voice), and answers are memoised until
     * the installed voices or the catalog change.
     */
    public static boolean isArabicVoice(Context context, String name) {
        if (TextUtils.isEmpty(name)) {
            return true;
        }
        Context ctx = context != null ? remember(context) : sApp;
        if (ctx == null) {
            return VoiceCatalog.isArabicVoiceUncached(null, name);
        }
        try {
            installedArabic(ctx);
            languagesShared(ctx);
            String k = name.trim().toLowerCase(Locale.ROOT) + "\u0000" + name;
            synchronized (LOCK) {
                if (sArabicMemoOwner != sAr || sArabicMemoCatalog != sLangs) {
                    ARABIC_MEMO.clear();
                    sArabicMemoOwner = sAr;
                    sArabicMemoCatalog = sLangs;
                }
                Boolean b = ARABIC_MEMO.get(k);
                if (b != null) {
                    return b;
                }
            }
            boolean r = VoiceCatalog.isArabicVoiceUncached(ctx, name);
            synchronized (LOCK) {
                if (ARABIC_MEMO.size() > 256) {
                    ARABIC_MEMO.clear();
                }
                ARABIC_MEMO.put(k, r);
            }
            return r;
        } catch (Throwable t) {
            return VoiceCatalog.isArabicVoiceUncached(ctx, name);
        }
    }

    // --------------------------------------------------- TTS service helpers

    /** onGetLanguage without the MissingResourceException some device locales trigger. */
    public static String[] safeLanguage(Locale locale) {
        if (locale == null) {
            locale = Locale.getDefault();
        }
        String lang = "";
        String country = "";
        String variant = "";
        try {
            lang = locale.getISO3Language();
        } catch (Throwable t) {
            lang = "";
        }
        try {
            country = locale.getISO3Country();
        } catch (Throwable t) {
            country = "";
        }
        try {
            variant = locale.getVariant();
        } catch (Throwable t) {
            variant = "";
        }
        if (TextUtils.isEmpty(lang)) {
            lang = "ara";
            country = "";
            variant = "";
        }
        return new String[]{lang, country == null ? "" : country, variant == null ? "" : variant};
    }

    public static String safeIso3Language(Locale locale) {
        try {
            if (locale != null) {
                String s = locale.getISO3Language();
                if (!TextUtils.isEmpty(s)) {
                    return s;
                }
            }
        } catch (Throwable ignored) {
        }
        return "ara";
    }

    private static boolean bundledZaydAvailable(Context context) {
        try {
            String[] list = context.getAssets().list("data/voices/Arabic/Zayd");
            return list != null && list.length > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * The voices advertised to Android. While the bundled Zayd voice is still being copied on
     * first launch its folder is not valid yet; advertising it keeps an Arabic voice in the list
     * (and TextToSpeech.setLanguage() from failing with LANG_NOT_SUPPORTED) during that window.
     */
    public static List<Voice> androidVoices(Context context, List<Voice> fromCatalog) {
        List<Voice> out = fromCatalog != null ? fromCatalog : new ArrayList<Voice>();
        try {
            for (Voice voice : out) {
                if ("ar".equals(voice.getLocale().getLanguage())) {
                    return out;
                }
            }
            if (context != null && bundledZaydAvailable(context)) {
                out.add(0, new Voice(VoiceCatalog.BUNDLED_ZAYD_SYSTEM_NAME, new Locale("ar"), Voice.QUALITY_HIGH,
                        Voice.LATENCY_NORMAL, false, new HashSet<String>()));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static int validVoiceName(Context context, String name, int fromCatalog) {
        if (fromCatalog == 0) {
            return 0;
        }
        try {
            if (context != null && name != null
                    && ("zayd".equalsIgnoreCase(name.trim()) || VoiceCatalog.BUNDLED_ZAYD_SYSTEM_NAME.equalsIgnoreCase(name.trim()))
                    && VoiceCatalog.getInstalledArabicVoices(context).isEmpty() && bundledZaydAvailable(context)) {
                return 0;
            }
        } catch (Throwable ignored) {
        }
        return fromCatalog;
    }

}
