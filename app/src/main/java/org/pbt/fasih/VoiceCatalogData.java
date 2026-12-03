package org.pbt.fasih;

import java.util.ArrayList;
import java.util.List;

public final class VoiceCatalogData {
    public static final class LanguageSpec {
        public final String dataMd5;
        public final String dataUrl;
        public final String id;
        public final boolean isArabic;
        public final String nameAr;
        public final String nameEn;
        public final List<VoiceSpec> voices;

        public LanguageSpec(String id, String nameEn, String nameAr, String dataUrl, String dataMd5, boolean isArabic, List<VoiceSpec> voices) {
            this.id = id;
            this.nameEn = nameEn;
            this.nameAr = nameAr;
            this.dataUrl = dataUrl;
            this.dataMd5 = dataMd5;
            this.isArabic = isArabic;
            this.voices = voices;
        }
    }

    public static final class VoiceSpec {
        public final String dataMd5;
        public final String dataUrl;
        public final boolean hasConsonantRepair;
        public final boolean hasSample;
        public String gender = "";
        public String quality = "";
        public final String id;
        public final String languageId;
        public final String nameAr;
        public final String nameEn;
        public final String sampleUrl;
        public final String sha256;
        public final long sizeBytes;
        public String targetVoiceInfoLang;
        public final int version;
        public String versionName;
        public final String voiceDirLang;

        public VoiceSpec(String id, String nameEn, String nameAr, String languageId, String voiceDirLang, int version, String dataUrl, String dataMd5, String sha256, long sizeBytes, String sampleUrl, boolean hasSample, boolean hasConsonantRepair) {
            this.id = id;
            this.nameEn = nameEn;
            this.nameAr = nameAr;
            this.languageId = languageId;
            this.voiceDirLang = voiceDirLang;
            this.version = version;
            this.dataUrl = dataUrl;
            this.dataMd5 = dataMd5;
            this.sha256 = sha256;
            this.sizeBytes = sizeBytes;
            this.sampleUrl = sampleUrl;
            this.hasSample = hasSample;
            this.hasConsonantRepair = hasConsonantRepair;
            this.versionName = String.valueOf(Math.max(1, version));
            this.targetVoiceInfoLang = voiceDirLang;
        }
    }

    public static List<VoiceSpec> getDefaultArabicVoices() {
        List<VoiceSpec> list = new ArrayList<>();
        VoiceSpec zayd = new VoiceSpec(
            "Zayd",
            "Zayd (Compact)",
            "زيد (Compact)",
            "Arabic",
            "Arabic",
            1,
            "https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/Arabic/Zayd/Zayd_Android.zip",
            null,
            null,
            9321072L,
            "https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/Arabic/Zayd/Zayd.mp3",
            true,
            false
        );
        zayd.versionName = "1.0";
        zayd.targetVoiceInfoLang = "Arabic";
        zayd.gender = "male";
        zayd.quality = "compact";
        list.add(zayd);
        return list;
    }

    public static List<LanguageSpec> getAllLanguages(List<VoiceSpec> arabicVoices) {
        List<LanguageSpec> langs = new ArrayList<>();
        List<VoiceSpec> ar = arabicVoices != null && !arabicVoices.isEmpty() ? arabicVoices : getDefaultArabicVoices();
        langs.add(new LanguageSpec("Arabic", "Arabic", "العربية", null, null, true, ar));
        List<VoiceSpec> en = new ArrayList<>();
        VoiceSpec bdl = new VoiceSpec(
            "BDL",
            "BDL",
            "BDL",
            "English",
            "English",
            4,
            "https://rhvoice.org/download/RHVoice-voice-English-BDL-v4.1.zip",
            "E3/pQyFc64MEABd73bHlCQ==",
            null,
            0L,
            "https://rhvoice.org/download/demo_android_bdl.ogg",
            true,
            false
        );
        bdl.versionName = "4.1";
        bdl.gender = "male";
        bdl.quality = "official";
        en.add(bdl);
        langs.add(new LanguageSpec(
            "English",
            "English",
            "الإنجليزية",
            "https://github.com/RHVoice/English/releases/download/2.17/RHVoice-language-English-v2.17.zip",
            "3xoZUPPivAZRTrJUtInGRw==",
            false,
            en
        ));
        return langs;
    }
}
