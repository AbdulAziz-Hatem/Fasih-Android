package org.pbt.fasih;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Chooses the primary (Arabic) and secondary voices and binds the voice pickers of the main screen.
 *
 * <p>The user's default primary voice is stored in {@link #PREF_PRIMARY_VOICE}. Apps that pick a voice
 * themselves through {@link TextToSpeech#setVoice} get that voice for their own requests only; the
 * default never changes because of another app.
 */
public final class VoiceSelectorHelper {
    private static final String DEFAULT_PRIMARY = "Zayd";
    private static final String DEFAULT_SECONDARY = "Bdl";
    private static final String PREF_PRIMARY_VOICE = "selected_voice";
    private static final String PREF_SECONDARY_VOICE = "selected_secondary_voice";
    /** Voices that another app selected explicitly (not the default handed out by setLanguage). */
    private static final String PREF_EXTERNAL_CHOICES = "external_voice_choices";

    private static WeakReference<TextToSpeech> lastTts = new WeakReference<>(null);

    /** Primary voice of the request being spoken, when an app chose it explicitly; otherwise null. */
    private static volatile String requestPrimaryVoice;

    private VoiceSelectorHelper() {
    }

    public static final class SecondaryVoiceEntry {
        public final String engineName;
        public final String displayName;

        SecondaryVoiceEntry(String engineName, String displayName) {
            this.engineName = engineName;
            this.displayName = displayName;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Voice resolution
    // ---------------------------------------------------------------------------------------------

    private static List<SecondaryVoiceEntry> getInstalledSecondaryVoices(Context context) {
        List<SecondaryVoiceEntry> entries = new ArrayList<>();
        if (VoiceCatalog.getDataDir(context) == null) {
            entries.add(new SecondaryVoiceEntry(DEFAULT_SECONDARY, "BDL (English)"));
            return entries;
        }
        for (VoiceCatalog.InstalledVoice voice : VoiceCatalog.getInstalledSecondaryVoices(context)) {
            entries.add(new SecondaryVoiceEntry(voice.engineName, voice.displayName));
        }
        return entries;
    }

    public static String resolveSecondaryVoice(Context context) {
        if (context == null) {
            return DEFAULT_SECONDARY;
        }
        try {
            List<SecondaryVoiceEntry> installed = getInstalledSecondaryVoices(context);
            if (installed.isEmpty()) {
                return "";
            }
            String saved = PreferenceManager.getDefaultSharedPreferences(context)
                    .getString(PREF_SECONDARY_VOICE, DEFAULT_SECONDARY);
            if (saved != null && !saved.trim().isEmpty()) {
                for (SecondaryVoiceEntry entry : installed) {
                    if (entry.engineName.equalsIgnoreCase(saved.trim())) {
                        return entry.engineName;
                    }
                }
            }
            for (SecondaryVoiceEntry entry : installed) {
                if (DEFAULT_SECONDARY.equalsIgnoreCase(entry.engineName)) {
                    return entry.engineName;
                }
            }
            return installed.get(0).engineName;
        } catch (Throwable t) {
            return DEFAULT_SECONDARY;
        }
    }

    /** Engine name of the installed Arabic voice that {@code name} refers to, or null. */
    private static String matchInstalledArabic(List<VoiceCatalog.InstalledVoice> installed, String name) {
        if (name == null || installed == null) {
            return null;
        }
        String wanted = name.trim();
        if (wanted.isEmpty()) {
            return null;
        }
        for (VoiceCatalog.InstalledVoice voice : installed) {
            if (voice.isNamed(wanted)) {
                return voice.engineName;
            }
        }
        for (VoiceCatalogData.VoiceSpec spec : VoiceCatalogData.getDefaultArabicVoices()) {
            if (spec.id.equalsIgnoreCase(wanted) || spec.nameAr.equals(wanted) || spec.nameEn.equalsIgnoreCase(wanted)) {
                for (VoiceCatalog.InstalledVoice voice : installed) {
                    if (voice.engineName.equalsIgnoreCase(spec.id) || voice.folderId.equalsIgnoreCase(spec.id)) {
                        return voice.engineName;
                    }
                }
            }
        }
        return null;
    }

    private static String matchKnownArabicFallback(String name) {
        if (name == null || name.trim().isEmpty()) {
            return null;
        }
        String wanted = name.trim();
        for (VoiceCatalogData.VoiceSpec spec : VoiceCatalogData.getDefaultArabicVoices()) {
            if (spec.id.equalsIgnoreCase(wanted) || spec.nameAr.equals(wanted) || spec.nameEn.equalsIgnoreCase(wanted)) {
                return spec.id;
            }
        }
        return null;
    }

    /** The user's default primary voice, as chosen in Fasih (never affected by other apps). */
    public static String getDefaultPrimaryVoice(Context context) {
        if (context != null) {
            try {
                List<VoiceCatalog.InstalledVoice> installed = VoiceCatalog.getInstalledArabicVoices(context);
                if (!installed.isEmpty()) {
                    String saved = PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_PRIMARY_VOICE, null);
                    String match = matchInstalledArabic(installed, saved);
                    return match != null ? match : installed.get(0).engineName;
                }
            } catch (Throwable ignored) {
            }
        }
        return DEFAULT_PRIMARY;
    }

    /**
     * The primary voice to speak with. {@code requested} is the voice name carried by a synthesis
     * request; it wins only when an app selected it explicitly (see {@link #recordLoadedVoice}).
     * Apps that only called setLanguage carry the default name of that moment, so the user's current
     * default is used for them even after it changes. With a null name this returns the voice of the
     * request being spoken, if any, else the default.
     */
    public static String resolveVoice(Context context, String requested) {
        if (requested == null) {
            String current = requestPrimaryVoice;
            if (current != null) {
                return current;
            }
        }
        if (context != null) {
            try {
                List<VoiceCatalog.InstalledVoice> installed = VoiceCatalog.getInstalledArabicVoices(context);
                if (!installed.isEmpty()) {
                    String explicit = matchInstalledArabic(installed, requested);
                    if (explicit != null && isExternalChoice(context, explicit)) {
                        return explicit;
                    }
                    return getDefaultPrimaryVoice(context);
                }
            } catch (Throwable ignored) {
            }
        }
        String fallback = matchKnownArabicFallback(requested);
        return fallback != null ? fallback : DEFAULT_PRIMARY;
    }

    /**
     * The installed non-Arabic voice that {@code requested} names, or null. Fasih's default voice
     * for every language is Arabic, so a request names a non-Arabic voice only when the app chose it.
     */
    public static String requestedSecondaryVoice(Context context, String requested) {
        if (context == null || requested == null || requested.trim().isEmpty()) {
            return null;
        }
        String wanted = requested.trim();
        try {
            for (VoiceCatalog.InstalledVoice voice : VoiceCatalog.getInstalledSecondaryVoices(context)) {
                if (voice.isNamed(wanted)) {
                    return voice.engineName;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Called from onLoadVoice. setLanguage loads the current default; setVoice loads the voice the app
     * chose. A loaded voice other than the default is therefore an explicit choice by that app.
     */
    public static void recordLoadedVoice(Context context, String name) {
        if (context == null || name == null) {
            return;
        }
        try {
            String voice = matchInstalledArabic(VoiceCatalog.getInstalledArabicVoices(context), name);
            if (voice == null || voice.equalsIgnoreCase(getDefaultPrimaryVoice(context))) {
                return;
            }
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            Set<String> choices = new HashSet<>(prefs.getStringSet(PREF_EXTERNAL_CHOICES, new HashSet<String>()));
            if (choices.add(voice.toLowerCase(java.util.Locale.ROOT))) {
                prefs.edit().putStringSet(PREF_EXTERNAL_CHOICES, choices).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isExternalChoice(Context context, String voice) {
        Set<String> choices = PreferenceManager.getDefaultSharedPreferences(context)
                .getStringSet(PREF_EXTERNAL_CHOICES, null);
        return choices != null && choices.contains(voice.toLowerCase(java.util.Locale.ROOT));
    }

    /** Sets (or clears with null) the primary voice for the request that is being spoken. */
    public static void setRequestPrimaryVoice(String voice) {
        requestPrimaryVoice = voice;
    }

    // ---------------------------------------------------------------------------------------------
    // Voice pickers on the main screen
    // ---------------------------------------------------------------------------------------------

    public static void updateSecondaryVisibility(Activity activity) {
        if (activity == null) {
            return;
        }
        Spinner primarySpinner = activity.findViewById(R.id.voice);
        if (primarySpinner != null) {
            bindPrimarySpinner(activity, primarySpinner, lastTts.get());
        }
        bindSecondarySpinner(activity);
        updateSecondaryLayout(activity, primarySpinner);
    }

    public static void setup(Activity activity, Spinner primarySpinner, TextToSpeech tts) {
        if (activity == null || primarySpinner == null) {
            return;
        }
        if (tts != null) {
            lastTts = new WeakReference<>(tts);
        }
        bindPrimarySpinner(activity, primarySpinner, tts);
        bindSecondarySpinner(activity);
        updateSecondaryLayout(activity, primarySpinner);
    }

    public static void onTtsReady(final Activity activity, final TextToSpeech tts) {
        if (activity == null) {
            return;
        }
        if (tts != null) {
            lastTts = new WeakReference<>(tts);
        }
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                if (activity.isFinishing()) {
                    return;
                }
                Spinner primarySpinner = activity.findViewById(R.id.voice);
                if (primarySpinner != null) {
                    setup(activity, primarySpinner, tts);
                }
                if (tts != null) {
                    updateVoice(tts, activity);
                }
            }
        });
    }

    private static void updateSecondaryLayout(Activity activity, Spinner primarySpinner) {
        boolean showSecondary = BilingualHelper.isBilingual(activity) && !getInstalledSecondaryVoices(activity).isEmpty();
        View secondaryLayout = activity.findViewById(R.id.layout_secondary_voice);
        if (secondaryLayout != null) {
            secondaryLayout.setVisibility(showSecondary ? View.VISIBLE : View.GONE);
        }
        int titleRes = showSecondary ? R.string.select_primary_voice_title : R.string.select_voice_title;
        TextView label = activity.findViewById(R.id.tv_primary_voice_label);
        if (label != null) {
            label.setText(titleRes);
        }
        if (primarySpinner != null) {
            primarySpinner.setContentDescription(activity.getString(titleRes));
        }
    }

    private static void bindPrimarySpinner(final Activity activity, Spinner spinner, final TextToSpeech tts) {
        final List<VoiceCatalog.InstalledVoice> installed = VoiceCatalog.getInstalledArabicVoices(activity);
        if (installed.isEmpty()) {
            return;
        }
        String[] names = new String[installed.size()];
        for (int i = 0; i < installed.size(); i++) {
            names[i] = installed.get(i).displayName;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setOnItemSelectedListener(null);
        spinner.setAdapter(adapter);

        String current = getDefaultPrimaryVoice(activity);
        int selected = 0;
        for (int i = 0; i < installed.size(); i++) {
            if (installed.get(i).engineName.equalsIgnoreCase(current)) {
                selected = i;
                break;
            }
        }
        spinner.setSelection(selected, false);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= installed.size()) {
                    return;
                }
                saveChoice(activity, PREF_PRIMARY_VOICE, installed.get(position).engineName);
                if (tts != null) {
                    updateVoice(tts, activity);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private static void bindSecondarySpinner(final Activity activity) {
        Spinner spinner = activity.findViewById(R.id.spinner_secondary_voice);
        if (spinner == null) {
            return;
        }
        final List<SecondaryVoiceEntry> installed = getInstalledSecondaryVoices(activity);
        String[] names = new String[installed.size()];
        for (int i = 0; i < installed.size(); i++) {
            names[i] = installed.get(i).displayName;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setOnItemSelectedListener(null);
        spinner.setAdapter(adapter);
        if (installed.isEmpty()) {
            return;
        }
        String current = resolveSecondaryVoice(activity);
        int selected = 0;
        for (int i = 0; i < installed.size(); i++) {
            if (installed.get(i).engineName.equalsIgnoreCase(current)) {
                selected = i;
                break;
            }
        }
        spinner.setSelection(selected, false);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < installed.size()) {
                    saveChoice(activity, PREF_SECONDARY_VOICE, installed.get(position).engineName);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    /** Makes {@code voice} the default primary (Arabic) or secondary voice, as the pickers do. */
    public static void saveDefaultVoice(Context context, boolean primary, String voice) {
        if (context != null && voice != null) {
            saveChoice(context, primary ? PREF_PRIMARY_VOICE : PREF_SECONDARY_VOICE, voice);
        }
    }

    /** Stores a picker choice and tells the speech service when it actually changed. */
    private static void saveChoice(Context context, String key, String voice) {
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            if (!voice.equalsIgnoreCase(prefs.getString(key, ""))) {
                SharedPreferences.Editor editor = prefs.edit().putString(key, voice);
                if (PREF_PRIMARY_VOICE.equals(key)) {
                    // The new default is no longer "another app's choice": a screen reader that cached it
                    // through setLanguage must follow the next default the user picks.
                    Set<String> choices = new HashSet<>(prefs.getStringSet(PREF_EXTERNAL_CHOICES, new HashSet<String>()));
                    if (choices.remove(voice.toLowerCase(java.util.Locale.ROOT))) {
                        editor.putStringSet(PREF_EXTERNAL_CHOICES, choices);
                    }
                }
                editor.apply();
                LocalBroadcastManager.getInstance(context).sendBroadcast(new Intent(RHVoiceService.ACTION_CONFIG_CHANGE));
            }
        } catch (Throwable ignored) {
        }
    }

    /** Points the main screen's own TextToSpeech instance at the default primary voice. */
    public static void updateVoice(TextToSpeech tts, Context context) {
        if (tts == null || context == null) {
            return;
        }
        try {
            String wanted = getDefaultPrimaryVoice(context);
            Set<Voice> voices = tts.getVoices();
            if (voices == null) {
                return;
            }
            for (Voice voice : voices) {
                if (wanted.equalsIgnoreCase(voice.getName())) {
                    tts.setVoice(voice);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
