package org.pbt.fasih;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Whether voices are installed, and installed voices and languages listed first. */
public final class VoiceSortHelper {

    private VoiceSortHelper() {
    }

    /** True when any voice of {@code language} is installed (for Arabic: any Arabic voice). */
    public static boolean hasAnyInstalledVoice(Context context, VoiceCatalogData.LanguageSpec language) {
        if (context == null || language == null) {
            return false;
        }
        if (language.isArabic && !VoiceCatalog.getInstalledArabicVoices(context).isEmpty()) {
            return true;
        }
        if (language.voices != null) {
            for (VoiceCatalogData.VoiceSpec voice : language.voices) {
                if (voice != null && isVoiceInstalledRobust(context, voice)) {
                    return true;
                }
            }
        }
        File dataDir = VoiceCatalog.getDataDir(context);
        if (dataDir != null && language.id != null) {
            File[] folders = new File(dataDir, "voices/" + language.id).listFiles();
            if (folders != null) {
                for (File folder : folders) {
                    if (VoiceCatalog.isVoiceFolderValid(folder)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * True when {@code voice} is installed: its expected folder is valid, or a valid folder in its
     * language folder (matched without regard to case) has its id as folder name or voice name.
     */
    public static boolean isVoiceInstalledRobust(Context context, VoiceCatalogData.VoiceSpec voice) {
        if (context == null || voice == null) {
            return false;
        }
        if (VoiceCatalog.isVoiceFolderValid(VoiceCatalog.getVoiceFolder(context, voice))) {
            return true;
        }
        File dataDir = VoiceCatalog.getDataDir(context);
        if (dataDir == null || voice.voiceDirLang == null || voice.id == null) {
            return false;
        }
        File languageDir = findLanguageDir(new File(dataDir, "voices"), voice.voiceDirLang);
        File[] folders = languageDir != null ? languageDir.listFiles() : null;
        if (folders == null) {
            return false;
        }
        for (File folder : folders) {
            if (folder == null || !folder.isDirectory() || !VoiceCatalog.isVoiceFolderValid(folder)) {
                continue;
            }
            if (folder.getName().equalsIgnoreCase(voice.id)) {
                return true;
            }
            String name = VoiceCatalog.readVoiceInfoField(new File(folder, "voice.info"), "name", null);
            if (name != null && name.equalsIgnoreCase(voice.id)) {
                return true;
            }
        }
        return false;
    }

    /** The language folder named {@code name}, or one whose name differs only in case. */
    private static File findLanguageDir(File voicesDir, String name) {
        File exact = new File(voicesDir, name);
        if (exact.isDirectory()) {
            return exact;
        }
        File[] folders = voicesDir.listFiles();
        if (folders != null) {
            for (File folder : folders) {
                if (folder != null && folder.isDirectory() && folder.getName().equalsIgnoreCase(name)) {
                    return folder;
                }
            }
        }
        return null;
    }

    /** Moves installed voices to the front, keeping the order within each group. */
    public static void sortInstalledVoicesFirst(Context context, List<VoiceCatalogData.VoiceSpec> voices) {
        if (context == null || voices == null || voices.size() <= 1) {
            return;
        }
        List<VoiceCatalogData.VoiceSpec> installed = new ArrayList<>();
        List<VoiceCatalogData.VoiceSpec> others = new ArrayList<>();
        for (VoiceCatalogData.VoiceSpec voice : voices) {
            if (voice != null) {
                (isVoiceInstalledRobust(context, voice) ? installed : others).add(voice);
            }
        }
        voices.clear();
        voices.addAll(installed);
        voices.addAll(others);
    }

    /** Moves languages with an installed voice to the front, keeping the order within each group. */
    public static void sortLanguagesWithInstalledFirst(Context context, List<VoiceCatalogData.LanguageSpec> languages) {
        if (context == null || languages == null || languages.size() <= 1) {
            return;
        }
        List<VoiceCatalogData.LanguageSpec> withVoices = new ArrayList<>();
        List<VoiceCatalogData.LanguageSpec> others = new ArrayList<>();
        for (VoiceCatalogData.LanguageSpec language : languages) {
            if (language != null) {
                (hasAnyInstalledVoice(context, language) ? withVoices : others).add(language);
            }
        }
        languages.clear();
        languages.addAll(withVoices);
        languages.addAll(others);
    }
}
