package org.pbt.fasih;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import java.net.URLEncoder;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

/**
 * Voice versions (catalog versus installed, compared like semantic versions) and the names and
 * language of installed voices, remembered so they can be shown when the catalog is unavailable.
 */
public final class VoiceVersionHelper {
    private static final String PREF_META = "voice_meta";
    private static final String PREF_VERSIONS = "voice_versions";
    private static final String KEY_NAME_AR = "meta_name_ar_";
    private static final String KEY_NAME_EN = "meta_name_en_";
    private static final String KEY_LANG = "meta_lang_";
    private static final String KEY_REPAIR = "meta_repair_";

    private VoiceVersionHelper() {
    }

    /** "v2.1" → "2.1"; empty, missing or "null" → "1". */
    public static String normalizeVersionString(String version) {
        if (version == null) {
            return "1";
        }
        String trimmed = version.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
            return "1";
        }
        if ((trimmed.startsWith("v") || trimmed.startsWith("V")) && trimmed.length() > 1
                && Character.isDigit(trimmed.charAt(1))) {
            trimmed = trimmed.substring(1).trim();
        }
        return trimmed.isEmpty() ? "1" : trimmed;
    }

    /** The "version" field of a catalog entry, normalized. */
    public static String parseJsonVersion(JSONObject entry) {
        Object version = entry == null ? null : entry.opt("version");
        if (version == null || version == JSONObject.NULL) {
            return "1";
        }
        return normalizeVersionString(String.valueOf(version));
    }

    /** The leading number of a version ("2.1.3" → 2), at least 1. */
    public static int extractMajorInt(String version) {
        String normalized = normalizeVersionString(version);
        int digits = 0;
        while (digits < normalized.length() && Character.isDigit(normalized.charAt(digits))) {
            digits++;
        }
        if (digits == 0) {
            return 1;
        }
        try {
            long major = Long.parseLong(normalized.substring(0, digits));
            if (major <= 0) {
                return 1;
            }
            return major > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) major;
        } catch (Throwable t) {
            return 1;
        }
    }

    /**
     * Compares two versions the way semantic versioning does: numeric parts as numbers, a
     * pre-release ("2.0-beta") before its release, build metadata ("+abc") ignored.
     * Returns -1, 0 or 1.
     */
    public static int compareVersions(String first, String second) {
        String a = stripBuildMetadata(normalizeVersionString(first));
        String b = stripBuildMetadata(normalizeVersionString(second));
        int dashA = a.indexOf('-');
        int dashB = b.indexOf('-');
        String coreA = dashA >= 0 ? a.substring(0, dashA) : a;
        String coreB = dashB >= 0 ? b.substring(0, dashB) : b;
        String preA = dashA >= 0 ? a.substring(dashA + 1).trim() : "";
        String preB = dashB >= 0 ? b.substring(dashB + 1).trim() : "";

        String[] partsA = coreA.split("[._]+");
        String[] partsB = coreB.split("[._]+");
        int count = Math.max(partsA.length, partsB.length);
        for (int i = 0; i < count; i++) {
            String partA = i < partsA.length && !partsA[i].isEmpty() ? partsA[i] : "0";
            String partB = i < partsB.length && !partsB[i].isEmpty() ? partsB[i] : "0";
            int result = compareIdentifier(partA, partB);
            if (result != 0) {
                return result < 0 ? -1 : 1;
            }
        }
        if (preA.isEmpty() && preB.isEmpty()) {
            return 0;
        }
        if (preA.isEmpty()) {
            return 1;                                   // a release comes after its pre-releases
        }
        if (preB.isEmpty()) {
            return -1;
        }
        String[] idsA = preA.split("[._-]+");
        String[] idsB = preB.split("[._-]+");
        int idCount = Math.max(idsA.length, idsB.length);
        for (int i = 0; i < idCount; i++) {
            if (i >= idsA.length) {
                return -1;
            }
            if (i >= idsB.length) {
                return 1;
            }
            int result = comparePreReleaseIdentifier(idsA[i], idsB[i]);
            if (result != 0) {
                return result < 0 ? -1 : 1;
            }
        }
        return 0;
    }

    private static String stripBuildMetadata(String version) {
        int plus = version.indexOf('+');
        return plus >= 0 ? version.substring(0, plus).trim() : version;
    }

    private static boolean isAllDigits(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isDigit(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** Compares digit strings of any length as numbers. */
    private static int compareUnsignedDigits(String a, String b) {
        String x = trimLeadingZeros(a);
        String y = trimLeadingZeros(b);
        if (x.length() != y.length()) {
            return x.length() < y.length() ? -1 : 1;
        }
        return Integer.compare(x.compareTo(y), 0);
    }

    private static String trimLeadingZeros(String digits) {
        int start = 0;
        while (start < digits.length() - 1 && digits.charAt(start) == '0') {
            start++;
        }
        return digits.substring(start);
    }

    private static int compareIdentifier(String a, String b) {
        if (isAllDigits(a) && isAllDigits(b)) {
            return compareUnsignedDigits(a, b);
        }
        return Integer.compare(a.compareToIgnoreCase(b), 0);
    }

    /** Numeric pre-release identifiers sort before alphanumeric ones. */
    private static int comparePreReleaseIdentifier(String a, String b) {
        boolean numericA = isAllDigits(a);
        boolean numericB = isAllDigits(b);
        if (numericA && numericB) {
            return compareUnsignedDigits(a, b);
        }
        if (numericA) {
            return -1;
        }
        if (numericB) {
            return 1;
        }
        return Integer.compare(a.compareToIgnoreCase(b), 0);
    }

    /** The catalog version of a voice. */
    public static String getEffectiveVersionString(VoiceCatalogData.VoiceSpec spec) {
        if (spec == null) {
            return "1";
        }
        if (!TextUtils.isEmpty(spec.versionName)) {
            return normalizeVersionString(spec.versionName);
        }
        return String.valueOf(Math.max(1, spec.version));
    }

    public static String urlEncodeVersion(VoiceCatalogData.VoiceSpec spec) {
        String version = getEffectiveVersionString(spec);
        try {
            return URLEncoder.encode(version, "UTF-8");
        } catch (Throwable t) {
            return version;
        }
    }

    /** The installed version saved for voice {@code id}; "1" when none was saved. */
    public static String getInstalledVersionStringById(Context context, String id) {
        if (context == null || TextUtils.isEmpty(id)) {
            return "1";
        }
        try {
            String key = id.toLowerCase(Locale.ROOT);
            Map<String, ?> saved = context.getSharedPreferences(PREF_VERSIONS, 0).getAll();
            Object full = saved.get("ver_str_" + key);
            if (full instanceof String && !TextUtils.isEmpty((String) full)) {
                return normalizeVersionString((String) full);
            }
            Object major = saved.get("ver_" + key);       // versions saved by older releases
            if (major instanceof Number) {
                long value = ((Number) major).longValue();
                if (value > 0) {
                    return String.valueOf(value);
                }
            } else if (major instanceof String && !TextUtils.isEmpty((String) major)) {
                return normalizeVersionString((String) major);
            }
            return "1";
        } catch (Throwable t) {
            return "1";
        }
    }

    /** The installed version of {@code spec}, or "" when it is not installed. */
    public static String getInstalledVersionString(Context context, VoiceCatalogData.VoiceSpec spec) {
        if (context == null || spec == null || !VoiceCatalog.isVoiceInstalled(context, spec)) {
            return "";
        }
        return getInstalledVersionStringById(context, spec.id);
    }

    public static int getInstalledVersionInt(Context context, VoiceCatalogData.VoiceSpec spec) {
        String version = getInstalledVersionString(context, spec);
        return TextUtils.isEmpty(version) ? 0 : extractMajorInt(version);
    }

    /** Saved synchronously: it is written right after an installation on a worker thread. */
    public static void setInstalledVersionString(Context context, String id, String version) {
        if (context == null || TextUtils.isEmpty(id)) {
            return;
        }
        try {
            String key = id.toLowerCase(Locale.ROOT);
            String normalized = normalizeVersionString(version);
            context.getSharedPreferences(PREF_VERSIONS, 0).edit()
                    .putString("ver_str_" + key, normalized)
                    .putInt("ver_" + key, extractMajorInt(normalized))
                    .commit();
        } catch (Throwable ignored) {
        }
    }

    /** True when {@code spec} is installed and the catalog has a newer version. */
    public static boolean hasUpdateAvailable(Context context, VoiceCatalogData.VoiceSpec spec) {
        if (context == null || spec == null || TextUtils.isEmpty(spec.dataUrl) || !VoiceCatalog.isVoiceInstalled(context, spec)) {
            return false;
        }
        return compareVersions(getEffectiveVersionString(spec), getInstalledVersionString(context, spec)) > 0;
    }

    public static void saveInstalledVoiceFromSpec(Context context, VoiceCatalogData.VoiceSpec spec) {
        if (context == null || spec == null || TextUtils.isEmpty(spec.id)) {
            return;
        }
        setInstalledVersionString(context, spec.id, getEffectiveVersionString(spec));
        saveInstalledVoiceMetadata(context, spec);
    }

    /** Remembers the names, language and letter-repair support of an installed voice. */
    public static void saveInstalledVoiceMetadata(Context context, VoiceCatalogData.VoiceSpec spec) {
        if (context == null || spec == null || TextUtils.isEmpty(spec.id)) {
            return;
        }
        try {
            String id = spec.id.toLowerCase(Locale.ROOT);
            SharedPreferences meta = context.getSharedPreferences(PREF_META, 0);
            String nameAr = !TextUtils.isEmpty(spec.nameAr) ? spec.nameAr : spec.id;
            String nameEn = !TextUtils.isEmpty(spec.nameEn) ? spec.nameEn : spec.id;
            String language = !TextUtils.isEmpty(spec.languageId) ? spec.languageId : "Arabic_fasih";
            if (!nameAr.equals(meta.getString(KEY_NAME_AR + id, "")) || !nameEn.equals(meta.getString(KEY_NAME_EN + id, ""))) {
                meta.edit()
                        .putString(KEY_NAME_AR + id, nameAr)
                        .putString(KEY_NAME_EN + id, nameEn)
                        .putString(KEY_LANG + id, language)
                        .putBoolean(KEY_REPAIR + id, spec.hasConsonantRepair)
                        .commit();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Forgets the version and metadata of a removed voice. */
    public static void clearInstalledVoice(Context context, String id) {
        if (context == null || TextUtils.isEmpty(id)) {
            return;
        }
        try {
            String key = id.toLowerCase(Locale.ROOT);
            context.getSharedPreferences(PREF_VERSIONS, 0).edit()
                    .remove("ver_" + key).remove("ver_str_" + key).commit();
            context.getSharedPreferences(PREF_META, 0).edit()
                    .remove(KEY_NAME_AR + key).remove(KEY_NAME_EN + key)
                    .remove(KEY_LANG + key).remove(KEY_REPAIR + key).commit();
        } catch (Throwable ignored) {
        }
    }

    /** Saves the metadata of every installed Arabic voice the cached catalog knows. */
    public static void snapshotInstalledArabicMetadata(Context context) {
        if (context == null) {
            return;
        }
        try {
            List<VoiceCatalogData.VoiceSpec> cached = VoiceCatalog.getCachedArabicVoices(context);
            if (cached == null) {
                return;
            }
            for (VoiceCatalogData.VoiceSpec spec : cached) {
                if (spec != null && VoiceCatalog.isVoiceInstalled(context, spec)) {
                    saveInstalledVoiceMetadata(context, spec);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * The display name of an installed voice from its saved metadata ({@code arabicUi}: the Arabic
     * name if there is one). {@code voice} may be the voice id or one of its names.
     */
    public static String lookupSavedOrDefaultVoiceName(Context context, String voice, boolean arabicUi) {
        if (TextUtils.isEmpty(voice)) {
            return null;
        }
        if (context == null) {
            for (VoiceCatalogData.VoiceSpec spec : VoiceCatalogData.getDefaultArabicVoices()) {
                if (spec.id.equalsIgnoreCase(voice) || spec.nameAr.equals(voice) || spec.nameEn.equalsIgnoreCase(voice)) {
                    return spec.nameEn;
                }
            }
            return null;
        }
        SharedPreferences meta = context.getSharedPreferences(PREF_META, 0);
        String id = voice.toLowerCase(Locale.ROOT);
        String nameAr = meta.getString(KEY_NAME_AR + id, null);
        String nameEn = meta.getString(KEY_NAME_EN + id, null);
        if (TextUtils.isEmpty(nameAr) && TextUtils.isEmpty(nameEn)) {
            // Not an id: look for a voice saved under that name.
            for (Map.Entry<String, ?> entry : meta.getAll().entrySet()) {
                String key = entry.getKey();
                boolean isNameKey = key != null && (key.startsWith(KEY_NAME_EN) || key.startsWith(KEY_NAME_AR));
                if (!isNameKey || !(entry.getValue() instanceof String) || !voice.equalsIgnoreCase((String) entry.getValue())) {
                    continue;
                }
                String foundId = key.substring(key.startsWith(KEY_NAME_EN) ? KEY_NAME_EN.length() : KEY_NAME_AR.length());
                return pickName(meta.getString(KEY_NAME_AR + foundId, null), meta.getString(KEY_NAME_EN + foundId, null), arabicUi);
            }
        }
        return pickName(nameAr, nameEn, arabicUi);
    }

    /** The Arabic name in the Arabic interface when there is one, else the English name (else the Arabic). */
    private static String pickName(String nameAr, String nameEn, boolean arabicUi) {
        if (arabicUi && !TextUtils.isEmpty(nameAr)) {
            return nameAr;
        }
        return !TextUtils.isEmpty(nameEn) ? nameEn : nameAr;
    }

    /**
     * Adds installed Arabic voices that the catalog list does not contain (the catalog could not
     * be loaded, or a voice left it), so they can still be chosen and deleted.
     */
    public static void appendInstalledOrphanArabicVoices(Context context, List<VoiceCatalogData.VoiceSpec> voices) {
        if (context == null || voices == null) {
            return;
        }
        try {
            Set<String> listed = new HashSet<>();
            for (VoiceCatalogData.VoiceSpec spec : voices) {
                if (spec != null && !TextUtils.isEmpty(spec.id)) {
                    listed.add(spec.id.toLowerCase(Locale.ROOT));
                }
            }
            List<VoiceCatalog.InstalledVoice> installed = VoiceCatalog.getInstalledArabicVoices(context);
            if (installed == null || installed.isEmpty()) {
                return;
            }
            SharedPreferences meta = context.getSharedPreferences(PREF_META, 0);
            List<VoiceCatalogData.VoiceSpec> defaults = VoiceCatalogData.getDefaultArabicVoices();
            for (VoiceCatalog.InstalledVoice voice : installed) {
                if (voice == null || TextUtils.isEmpty(voice.folderId)) {
                    continue;
                }
                String id = voice.folderId.toLowerCase(Locale.ROOT);
                if (listed.contains(id)) {
                    continue;
                }
                voices.add(orphanSpec(context, meta, defaults, voice, id));
                listed.add(id);
            }
        } catch (Throwable ignored) {
        }
    }

    /** A catalog entry for an installed voice, from its saved metadata, the built-in defaults, or its folder. */
    private static VoiceCatalogData.VoiceSpec orphanSpec(Context context, SharedPreferences meta,
                                                         List<VoiceCatalogData.VoiceSpec> defaults,
                                                         VoiceCatalog.InstalledVoice voice, String id) {
        boolean zayd = "Zayd".equalsIgnoreCase(voice.folderId);
        String fallbackName = !TextUtils.isEmpty(voice.engineName) ? voice.engineName : voice.folderId;
        String nameAr = meta.getString(KEY_NAME_AR + id, null);
        String nameEn = meta.getString(KEY_NAME_EN + id, null);
        String language = meta.getString(KEY_LANG + id, null);
        boolean repair = meta.getBoolean(KEY_REPAIR + id, !zayd);

        if (TextUtils.isEmpty(nameAr) || TextUtils.isEmpty(nameEn) || TextUtils.isEmpty(language)) {
            for (VoiceCatalogData.VoiceSpec spec : defaults) {
                if (!spec.id.equalsIgnoreCase(voice.folderId)) {
                    continue;
                }
                if (TextUtils.isEmpty(nameAr)) {
                    nameAr = spec.nameAr;
                }
                if (TextUtils.isEmpty(nameEn)) {
                    nameEn = spec.nameEn;
                }
                if (TextUtils.isEmpty(language)) {
                    language = spec.languageId;
                }
                if (!meta.contains(KEY_REPAIR + id)) {
                    repair = spec.hasConsonantRepair;
                }
                break;
            }
        }
        if (TextUtils.isEmpty(nameAr)) {
            nameAr = fallbackName;
        }
        if (TextUtils.isEmpty(nameEn)) {
            nameEn = fallbackName;
        }
        if (TextUtils.isEmpty(language)) {
            language = zayd ? "Arabic" : "Arabic_fasih";
        }
        String version = getInstalledVersionStringById(context, voice.folderId);
        VoiceCatalogData.VoiceSpec spec = new VoiceCatalogData.VoiceSpec(voice.folderId, nameEn, nameAr, language,
                "Arabic", extractMajorInt(version), "", null, null, 0L, null, true, repair);
        spec.versionName = version;
        return spec;
    }
}
