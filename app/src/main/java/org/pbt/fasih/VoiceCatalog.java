package org.pbt.fasih;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.text.TextUtils;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The voice catalog and the voices installed on the device: which voices exist, where they are
 * stored, which are installed, and the names they are shown and advertised under.
 */
public final class VoiceCatalog {
    private static final String ARABIC_CACHE_FILE = "arabic_voices.json";
    public static final String ARABIC_VOICES_JSON_URL = "https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/catalog/voices.json";
    private static final String CACHE_DIR = "cache";

    /** A voice found in the app's voice folders. */
    public static final class InstalledVoice {
        /** The name the engine knows the voice by (from voice.info). */
        public final String engineName;
        /** The voice's folder, which is also its catalog id. */
        public final String folderId;
        /** The language folder the voice is in. */
        public final String langDirName;
        public final boolean isArabic;
        public final String displayName;
        public final String displayWithLanguage;
        /**
         * The name other apps see in Android's voice list: the catalog's English name, with the
         * quality ("Jamal (Compact)", "Jamal (Premium)"), the same in every interface language.
         */
        public final String systemName;

        public InstalledVoice(String engineName, String folderId, String langDirName, boolean isArabic,
                              String displayName, String displayWithLanguage) {
            this(engineName, folderId, langDirName, isArabic, displayName, displayWithLanguage, engineName);
        }

        public InstalledVoice(String engineName, String folderId, String langDirName, boolean isArabic,
                              String displayName, String displayWithLanguage, String systemName) {
            this.engineName = engineName;
            this.folderId = folderId;
            this.langDirName = langDirName;
            this.isArabic = isArabic;
            this.displayName = displayName;
            this.displayWithLanguage = displayWithLanguage;
            this.systemName = TextUtils.isEmpty(systemName) ? engineName : systemName.trim();
        }

        /** True when {@code name} is one of the names this voice is known by. */
        public boolean isNamed(String name) {
            return name != null && (engineName.equalsIgnoreCase(name) || systemName.equalsIgnoreCase(name)
                    || folderId.equalsIgnoreCase(name) || displayName.equals(name));
        }
    }

    private VoiceCatalog() {
    }

    public static void clearInstalledVersion(Context context, String id) {
        VoiceVersionHelper.clearInstalledVoice(context, id);
    }

    public static int getInstalledVersion(Context context, VoiceCatalogData.VoiceSpec spec) {
        return VoiceVersionHelper.getInstalledVersionInt(context, spec);
    }

    public static String getLocalizedLanguageName(Context context, String languageId) {
        return UnitsPackageHelper.getLocalizedLanguageName(context, languageId);
    }

    public static boolean hasUpdateAvailable(Context context, VoiceCatalogData.VoiceSpec spec) {
        return VoiceVersionHelper.hasUpdateAvailable(context, spec);
    }

    public static boolean isVoiceInstalled(Context context, VoiceCatalogData.VoiceSpec spec) {
        return VoiceSortHelper.isVoiceInstalledRobust(context, spec);
    }

    public static void setInstalledVersion(Context context, String id, int version) {
        VoiceVersionHelper.setInstalledVersionString(context, id, String.valueOf(Math.max(1, version)));
    }

    /** True when the app's interface is in Arabic. */
    public static boolean isArabicLocale(Context context) {
        if (context == null) {
            return "ar".equalsIgnoreCase(Locale.getDefault().getLanguage());
        }
        try {
            Configuration configuration = context.getResources().getConfiguration();
            String language;
            if (Build.VERSION.SDK_INT >= 24 && !configuration.getLocales().isEmpty()) {
                language = configuration.getLocales().get(0).getLanguage();
            } else {
                language = configuration.locale != null ? configuration.locale.getLanguage() : null;
            }
            if (TextUtils.isEmpty(language)) {
                language = Locale.getDefault().getLanguage();
            }
            return "ar".equalsIgnoreCase(language);
        } catch (Throwable t) {
            return "ar".equalsIgnoreCase(Locale.getDefault().getLanguage());
        }
    }

    public static boolean isNetworkAvailable(Context context) {
        return FasihCompat.isNetworkAvailable(context);
    }

    /** The folder holding the "languages" and "voices" folders. */
    public static File getDataDir(Context context) {
        if (context == null) {
            return null;
        }
        try {
            File filesDir = context.getFilesDir();
            return filesDir == null ? null : new File(filesDir, "data");
        } catch (Throwable t) {
            return null;
        }
    }

    public static File getVoiceFolder(Context context, VoiceCatalogData.VoiceSpec spec) {
        return new File(getDataDir(context), "voices/" + spec.voiceDirLang + "/" + spec.id);
    }

    /** A complete voice: a premium (unit) voice, or a voice.info with a model of a real size. */
    public static boolean isVoiceFolderValid(File folder) {
        if (folder == null || !folder.isDirectory()) {
            return false;
        }
        if (UnitsPackageHelper.isUnitVoiceFolderValid(folder)) {
            return true;
        }
        if (!new File(folder, "voice.info").isFile()) {
            return false;
        }
        File model24k = new File(folder, "24000/voice.data");
        if (model24k.isFile() && model24k.length() > 10000) {
            return true;
        }
        File model16k = new File(folder, "16000/voice.data");
        return model16k.isFile() && model16k.length() > 10000;
    }

    /** The value of "{@code field}=..." in a voice.info file, or {@code fallback}. */
    public static String readVoiceInfoField(File file, String field, String fallback) {
        if (file == null || !file.isFile()) {
            return fallback;
        }
        String prefix = field + "=";
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.startsWith(prefix)) {
                    String value = trimmed.substring(prefix.length()).trim();
                    if (!value.isEmpty()) {
                        return value;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    /** The Arabic voices of the cached catalog (or of the older Arabic-only cache), else the built-in list. */
    public static List<VoiceCatalogData.VoiceSpec> getCachedArabicVoices(Context context) {
        if (context != null) {
            List<VoiceCatalogData.VoiceSpec> unified = UnitsPackageHelper.getCachedArabicVoices(context);
            if (unified != null && !unified.isEmpty()) {
                return unified;
            }
            try {
                File filesDir = context.getFilesDir();
                File legacy = filesDir == null ? null : new File(new File(filesDir, CACHE_DIR), ARABIC_CACHE_FILE);
                if (legacy != null && legacy.isFile() && legacy.length() > 10) {
                    List<VoiceCatalogData.VoiceSpec> voices = parseArabicVoicesJson(readUtf8(legacy));
                    if (!voices.isEmpty()) {
                        return voices;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return VoiceCatalogData.getDefaultArabicVoices();
    }

    private static String readUtf8(File file) throws java.io.IOException {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(file.length(), 1 << 20));
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** Downloads the catalog when online; returns its Arabic voices, or null. */
    public static List<VoiceCatalogData.VoiceSpec> fetchAndCacheArabicVoices(Context context) {
        if (context == null || !isNetworkAvailable(context) || UnitsPackageHelper.fetchAndCacheUnifiedCatalog(context) == null) {
            return null;
        }
        return UnitsPackageHelper.getCachedArabicVoices(context);
    }

    /** The voices of the older Arabic-only catalog format ({"voices": [...]}). */
    public static List<VoiceCatalogData.VoiceSpec> parseArabicVoicesJson(String json) {
        List<VoiceCatalogData.VoiceSpec> voices = new ArrayList<>();
        if (TextUtils.isEmpty(json)) {
            return voices;
        }
        try {
            JSONArray entries = new JSONObject(json).optJSONArray("voices");
            if (entries == null) {
                return voices;
            }
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.optJSONObject(i);
                if (entry == null) {
                    continue;
                }
                String id = entry.optString("id", "").trim();
                String url = entry.optString("downloadUrl", "").trim();
                if (id.isEmpty() || url.isEmpty()) {
                    continue;
                }
                String nameAr = entry.optString("nameAr", id).trim();
                String nameEn = entry.optString("nameEn", id).trim();
                String language = entry.optString(ImportConfigService.EXTRA_LANGUAGE, "Arabic_fasih").trim();
                String version = VoiceVersionHelper.parseJsonVersion(entry);
                String sampleUrl = entry.optString("sampleUrl", "").trim();
                String sha256 = entry.optString("sha256", "").trim();
                long size = entry.optLong("sizeBytes", 0L);
                boolean repair = entry.optBoolean("hasConsonantRepair", !"Zayd".equalsIgnoreCase(id));
                VoiceCatalogData.VoiceSpec spec = new VoiceCatalogData.VoiceSpec(id, nameEn, nameAr, language, "Arabic",
                        VoiceVersionHelper.extractMajorInt(version), url, null, sha256.isEmpty() ? null : sha256, size,
                        sampleUrl.isEmpty() ? null : sampleUrl, !sampleUrl.isEmpty(), repair);
                spec.versionName = version;
                voices.add(spec);
            }
        } catch (Throwable ignored) {
        }
        return voices;
    }

    /** All catalog languages (the cached catalog, else the built-in list). */
    public static List<VoiceCatalogData.LanguageSpec> getLanguages(Context context) {
        List<VoiceCatalogData.LanguageSpec> cached = UnitsPackageHelper.getCachedUnifiedLanguages(context);
        return cached == null || cached.isEmpty() ? VoiceCatalogData.getAllLanguages(getCachedArabicVoices(context)) : cached;
    }

    public static VoiceCatalogData.LanguageSpec findLanguage(Context context, String languageId) {
        if (TextUtils.isEmpty(languageId)) {
            return null;
        }
        for (VoiceCatalogData.LanguageSpec language : getLanguages(context)) {
            if (language.id.equalsIgnoreCase(languageId)) {
                return language;
            }
        }
        return null;
    }

    /** The English name of a voice given by id or name, for voices the catalog may not know. */
    public static String getLocalizedVoiceName(Context context, String voice) {
        if (TextUtils.isEmpty(voice)) {
            return "";
        }
        for (VoiceCatalogData.VoiceSpec spec : getCachedArabicVoices(context)) {
            if (matches(spec, voice)) {
                return spec.nameEn;
            }
        }
        if ("Slt".equalsIgnoreCase(voice)) {
            return "SLT";
        }
        if ("Bdl".equalsIgnoreCase(voice)) {
            return "BDL";
        }
        String saved = VoiceVersionHelper.lookupSavedOrDefaultVoiceName(context, voice, isArabicLocale(context));
        return saved != null ? saved : voice;
    }

    private static boolean matches(VoiceCatalogData.VoiceSpec spec, String voice) {
        return spec.id.equalsIgnoreCase(voice) || spec.nameAr.equals(voice) || spec.nameEn.equalsIgnoreCase(voice);
    }

    /** Installed Arabic voices; cached by {@link FasihCache} and invalidated on any change. */
    public static List<InstalledVoice> getInstalledArabicVoices(Context context) {
        return FasihCache.installedArabic(context);
    }

    /**
     * Installed Arabic voices: the catalog's voices first, in catalog order, then any other valid
     * voice folder. In the Arabic interface catalog voices are shown under their Arabic names.
     */
    public static List<InstalledVoice> getInstalledArabicVoicesUncached(Context context) {
        List<InstalledVoice> installed = new ArrayList<>();
        File dataDir = getDataDir(context);
        if (dataDir == null) {
            return installed;
        }
        boolean arabicUi = isArabicLocale(context);
        String languageName = getLocalizedLanguageName(context, "Arabic");
        File arabicDir = new File(dataDir, "voices/Arabic");
        Set<String> found = new HashSet<>();
        for (VoiceCatalogData.VoiceSpec spec : getCachedArabicVoices(context)) {
            File folder = new File(arabicDir, spec.id);
            if (!isVoiceFolderValid(folder)) {
                continue;
            }
            String engineName = readVoiceInfoField(new File(folder, "voice.info"), "name", spec.id);
            String display = withQuality(arabicUi && !TextUtils.isEmpty(spec.nameAr) ? spec.nameAr : spec.nameEn, folder);
            installed.add(new InstalledVoice(engineName, spec.id, "Arabic", true, display, display + " - " + languageName,
                    withQuality(spec.nameEn, folder)));
            found.add(spec.id.toLowerCase(Locale.ROOT));
        }
        File[] folders = arabicDir.listFiles();
        if (folders != null) {
            for (File folder : folders) {
                if (folder == null || !folder.isDirectory() || !isVoiceFolderValid(folder)
                        || found.contains(folder.getName().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                String engineName = readVoiceInfoField(new File(folder, "voice.info"), "name", folder.getName());
                // A voice no longer in the catalog keeps the names saved when it was installed.
                String saved = VoiceVersionHelper.lookupSavedOrDefaultVoiceName(context, folder.getName(), arabicUi);
                String savedEnglish = VoiceVersionHelper.lookupSavedOrDefaultVoiceName(context, folder.getName(), false);
                String display = withQuality(!TextUtils.isEmpty(saved) ? saved : getLocalizedVoiceName(context, engineName), folder);
                installed.add(new InstalledVoice(engineName, folder.getName(), "Arabic", true, display, display + " - " + languageName,
                        withQuality(!TextUtils.isEmpty(savedEnglish) ? savedEnglish : engineName, folder)));
            }
        }
        return installed;
    }

    /** Installed secondary (non-Arabic) voices; cached by {@link FasihCache}. */
    public static List<InstalledVoice> getInstalledSecondaryVoices(Context context) {
        return FasihCache.installedSecondary(context);
    }

    /**
     * Installed secondary voices: the built-in English voice, then the catalog's voices in catalog
     * order, then any other valid voice folder outside the Arabic one.
     */
    public static List<InstalledVoice> getInstalledSecondaryVoicesUncached(Context context) {
        List<InstalledVoice> installed = new ArrayList<>();
        File dataDir = getDataDir(context);
        if (dataDir == null) {
            return installed;
        }
        File voicesDir = new File(dataDir, "voices");
        Set<String> found = new HashSet<>();               // "language/voice", lower case

        File bdl = new File(voicesDir, "English/BDL");
        if (isVoiceFolderValid(bdl)) {
            String engineName = readVoiceInfoField(new File(bdl, "voice.info"), "name", "Bdl");
            String english = getLocalizedLanguageName(context, "English");
            installed.add(new InstalledVoice(engineName, "BDL", "English", false,
                    "BDL (" + english + ")", "BDL - " + english, "BDL"));
            found.add("english/bdl");
        }

        for (VoiceCatalogData.LanguageSpec language : getLanguages(context)) {
            if (language.isArabic) {
                continue;
            }
            File languageDir = new File(voicesDir, language.id);
            if (!languageDir.isDirectory()) {
                continue;
            }
            String languageName = getLocalizedLanguageName(context, language.id);
            for (VoiceCatalogData.VoiceSpec spec : language.voices) {
                String key = (language.id + "/" + spec.id).toLowerCase(Locale.ROOT);
                File folder = new File(languageDir, spec.id);
                if (found.contains(key) || !isVoiceFolderValid(folder)) {
                    continue;
                }
                String engineName = readVoiceInfoField(new File(folder, "voice.info"), "name", spec.id);
                installed.add(new InstalledVoice(engineName, spec.id, language.id, false,
                        spec.nameEn + " (" + languageName + ")", spec.nameEn + " - " + languageName,
                        withCatalogQuality(spec.nameEn, spec.quality)));
                found.add(key);
            }
        }

        File[] languageDirs = voicesDir.listFiles();
        if (languageDirs != null) {
            for (File languageDir : languageDirs) {
                if (languageDir == null || !languageDir.isDirectory() || "Arabic".equalsIgnoreCase(languageDir.getName())) {
                    continue;
                }
                File[] folders = languageDir.listFiles();
                if (folders == null) {
                    continue;
                }
                String languageName = getLocalizedLanguageName(context, languageDir.getName());
                for (File folder : folders) {
                    if (folder == null || !folder.isDirectory() || !isVoiceFolderValid(folder)) {
                        continue;
                    }
                    String key = (languageDir.getName() + "/" + folder.getName()).toLowerCase(Locale.ROOT);
                    if (found.contains(key)) {
                        continue;
                    }
                    String engineName = readVoiceInfoField(new File(folder, "voice.info"), "name", folder.getName());
                    String display = "Bdl".equalsIgnoreCase(engineName) ? "SLT" : engineName;
                    installed.add(new InstalledVoice(engineName, folder.getName(), languageDir.getName(), false,
                            display + " (" + languageName + ")", display + " - " + languageName, display));
                    found.add(key);
                }
            }
        }
        return installed;
    }

    public static List<InstalledVoice> getInstalledAllVoices(Context context) {
        List<InstalledVoice> all = new ArrayList<>(getInstalledArabicVoices(context));
        all.addAll(getInstalledSecondaryVoices(context));
        return all;
    }

    public static boolean isArabicVoice(Context context, String voice) {
        return FasihCache.isArabicVoice(context, voice);
    }

    /** True for an installed or known Arabic voice (and for no voice at all). */
    public static boolean isArabicVoiceUncached(Context context, String voice) {
        if (TextUtils.isEmpty(voice)) {
            return true;
        }
        if (context != null) {
            for (InstalledVoice installed : getInstalledArabicVoices(context)) {
                if (installed.engineName.equalsIgnoreCase(voice) || installed.folderId.equalsIgnoreCase(voice)) {
                    return true;
                }
            }
            for (VoiceCatalogData.VoiceSpec spec : getCachedArabicVoices(context)) {
                if (matches(spec, voice)) {
                    return true;
                }
            }
        }
        for (VoiceCatalogData.VoiceSpec spec : VoiceCatalogData.getDefaultArabicVoices()) {
            if (matches(spec, voice)) {
                return true;
            }
        }
        return false;
    }

    /** The sample sentence spoken for a language of the voice manager. */
    public static String getSampleTextForLanguage(String language) {
        if (TextUtils.isEmpty(language)) {
            return "Hello, this is a voice sample.";
        }
        if ("Arabic".equalsIgnoreCase(language) || "Arabic_fasih".equalsIgnoreCase(language)) {
            return "مَرْحَبًا، هَذَا نَمُوذَجٌ لِتَجْرِبَةِ الصَّوْتِ الْعَرَبِيِّ فِي مَحَرِّكِ فَصِيحْ.";
        }
        if ("English".equalsIgnoreCase(language)) {
            return "Hello, this is a sample of the English voice.";
        }
        if ("French".equalsIgnoreCase(language)) {
            return "Bonjour, ceci est un exemple de voix française.";
        }
        if ("Spanish".equalsIgnoreCase(language)) {
            return "Hola, esta es una muestra de voz en español.";
        }
        if ("Brazilian-Portuguese".equalsIgnoreCase(language)) {
            return "Olá, esta é uma amostra da voz em português.";
        }
        if ("Russian".equalsIgnoreCase(language)) {
            return "Здравствуйте, это образец русского голоса.";
        }
        if ("Ukrainian".equalsIgnoreCase(language)) {
            return "Вітаю, це зразок українського голосу.";
        }
        if ("Belarusian".equalsIgnoreCase(language)) {
            return "Вітаю, гэта ўзор беларускага голасу.";
        }
        if ("Polish".equalsIgnoreCase(language)) {
            return "Cześć, to jest próbka głosu polskiego.";
        }
        if ("Czech".equalsIgnoreCase(language)) {
            return "Dobrý den, toto je ukázka českého hlasu.";
        }
        if ("Slovak".equalsIgnoreCase(language)) {
            return "Dobrý deň, toto je ukážka slovenského hlasu.";
        }
        if ("Croatian".equalsIgnoreCase(language)) {
            return "Pozdrav, ovo je uzorak hrvatskog glasa.";
        }
        if ("Serbian".equalsIgnoreCase(language)) {
            return "Здраво, ово је узорак српског гласа.";
        }
        if ("Romanian".equalsIgnoreCase(language)) {
            return "Bună ziua, acesta este un exemplu de voce românească.";
        }
        if ("Albanian".equalsIgnoreCase(language)) {
            return "Përshëndetje, ky është një shembull i zërit shqip.";
        }
        if ("Macedonian".equalsIgnoreCase(language)) {
            return "Здраво, ова е примерок од македонскиот глас.";
        }
        if ("Georgian".equalsIgnoreCase(language)) {
            return "გამარჯობა, ეს არის ქართული ხმის ნიმუში.";
        }
        if ("Esperanto".equalsIgnoreCase(language)) {
            return "Saluton, ĉi tio estas ekzemplo de Esperanta voĉo.";
        }
        if ("Vietnamese".equalsIgnoreCase(language)) {
            return "Xin chào, đây là mẫu giọng nói tiếng Việt.";
        }
        if ("Turkish".equalsIgnoreCase(language) || "Turkmen".equalsIgnoreCase(language)) {
            return "Salam, bu türkmen sesiniň nusgasydyr.";
        }
        if ("Uzbek".equalsIgnoreCase(language)) {
            return "Salom, bu o‘zbekcha ovoz namunasi.";
        }
        if ("Kyrgyz".equalsIgnoreCase(language)) {
            return "Саламатсызбы, бул кыргыз үнүнүн үлгүсү.";
        }
        if ("Tatar".equalsIgnoreCase(language)) {
            return "Исәнмесез, бу татар тавышы үрнәге.";
        }
        if ("Setswana".equalsIgnoreCase(language)) {
            return "Dumela, seno ke sekai sa lentswe la Setswana.";
        }
        if ("Luxembourgish".equalsIgnoreCase(language)) {
            return "Moien, dat hei ass eng Prouf vun der Lëtzebuerger Stëmm.";
        }
        return "Nepali".equalsIgnoreCase(language) ? "नमस्ते, यो नेपाली आवाजको नमुना हो।" : "Hello, this is a voice sample.";
    }

    /** The engine's resource folders: every language with a language.info and every valid voice. */
    public static List<String> buildDynamicResourcePaths(Context context) {
        List<String> paths = new ArrayList<>();
        File dataDir = getDataDir(context);
        if (dataDir == null) {
            return paths;
        }
        File[] languages = new File(dataDir, "languages").listFiles();
        if (languages != null) {
            for (File language : languages) {
                if (language != null && language.isDirectory() && new File(language, "language.info").isFile()) {
                    paths.add(language.getAbsolutePath());
                }
            }
        }
        File[] voiceLanguages = new File(dataDir, "voices").listFiles();
        if (voiceLanguages != null) {
            for (File languageDir : voiceLanguages) {
                File[] voices = languageDir != null && languageDir.isDirectory() ? languageDir.listFiles() : null;
                if (voices == null) {
                    continue;
                }
                for (File voice : voices) {
                    if (isVoiceFolderValid(voice)) {
                        paths.add(voice.getAbsolutePath());
                    }
                }
            }
        }
        return paths;
    }

    public static boolean isVoiceInstalledByName(Context context, String voice) {
        return resolveEngineVoiceName(context, voice) != null;
    }

    /** The engine name of an installed voice given by engine name, folder, display name or catalog name. */
    public static String resolveEngineVoiceName(Context context, String voice) {
        if (context == null || TextUtils.isEmpty(voice)) {
            return null;
        }
        String wanted = voice.trim();
        List<InstalledVoice> installed = getInstalledAllVoices(context);
        for (InstalledVoice candidate : installed) {
            if (candidate.isNamed(wanted) || candidate.displayName.equalsIgnoreCase(wanted)) {
                return candidate.engineName;
            }
        }
        for (VoiceCatalogData.VoiceSpec spec : getCachedArabicVoices(context)) {
            if (!matches(spec, wanted)) {
                continue;
            }
            for (InstalledVoice candidate : installed) {
                if (candidate.isArabic && (candidate.folderId.equalsIgnoreCase(spec.id) || candidate.engineName.equalsIgnoreCase(spec.id))) {
                    return candidate.engineName;
                }
            }
        }
        return null;
    }

    /**
     * Voices advertised to Android. Falls back to the bundled Zayd voice when
     * the catalog does not list any installed voice yet.
     */
    public static List<Voice> buildAndroidTtsVoices(Context context) {
        return FasihCache.androidVoices(context, buildCatalogTtsVoices(context));
    }

    /**
     * {@code name} with the quality of the Arabic voice in {@code folder}: Premium for a
     * unit-selection voice, Compact for the others. A name that already has it is kept.
     */
    static String withQuality(String name, File folder) {
        if (TextUtils.isEmpty(name)) {
            return name;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("(compact)") || lower.contains("(premium)")) {
            return name;
        }
        if (UnitsPackageHelper.isUnitVoiceDir(folder)) {
            return name.replaceAll("(?i)[ _-]*premium$", "").trim() + " (Premium)";
        }
        return name.trim() + " (Compact)";
    }

    /** A non-Arabic voice's name with its catalog quality, when the catalog gives Compact or Premium. */
    static String withCatalogQuality(String name, String quality) {
        if (TextUtils.isEmpty(name) || quality == null) {
            return name;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("(compact)") || lower.contains("(premium)")) {
            return name;
        }
        if ("compact".equalsIgnoreCase(quality.trim())) {
            return name.trim() + " (Compact)";
        }
        if ("premium".equalsIgnoreCase(quality.trim())) {
            return name.trim() + " (Premium)";
        }
        return name;
    }

    /** The name Android's voice list shows for the installed voice {@code engineName}. */
    public static String systemNameOf(Context context, String engineName) {
        if (engineName != null) {
            for (InstalledVoice voice : getInstalledAllVoices(context)) {
                if (voice.engineName.equalsIgnoreCase(engineName)) {
                    return voice.systemName;
                }
            }
            if ("Zayd".equalsIgnoreCase(engineName)) {
                return BUNDLED_ZAYD_SYSTEM_NAME;    // while the bundled voice is still being copied
            }
        }
        return engineName;
    }

    static final String BUNDLED_ZAYD_SYSTEM_NAME = "Zayd (Compact)";

    /**
     * Every installed voice once, in its own language, under its name with the quality: the Arabic
     * voices as Arabic, the others as the language of their folder. Accepting any language is done by onIsLanguageAvailable, not here.
     */
    private static List<Voice> buildCatalogTtsVoices(Context context) {
        List<Voice> voices = new ArrayList<>();
        Set<String> names = new HashSet<>();
        Locale arabic = new Locale("ar");
        for (InstalledVoice voice : getInstalledArabicVoices(context)) {
            addAndroidVoice(voices, names, voice.systemName, arabic);
        }
        for (InstalledVoice voice : getInstalledSecondaryVoices(context)) {
            Locale locale = UnitsPackageHelper.localeForLanguage(voice.langDirName);
            if (locale != null) {
                addAndroidVoice(voices, names, voice.systemName, locale);
            }
        }
        return voices;
    }

    private static void addAndroidVoice(List<Voice> voices, Set<String> names, String name, Locale locale) {
        if (TextUtils.isEmpty(name) || !names.add(name.toLowerCase(Locale.ROOT))) {
            return;
        }
        voices.add(new Voice(name, locale, Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, new HashSet<String>()));
    }

    public static int isValidInstalledVoiceName(Context context, String voice) {
        int fromCatalog = TextUtils.isEmpty(voice) || resolveEngineVoiceName(context, voice) == null
                ? TextToSpeech.ERROR : TextToSpeech.SUCCESS;
        return FasihCache.validVoiceName(context, voice, fromCatalog);
    }
}
