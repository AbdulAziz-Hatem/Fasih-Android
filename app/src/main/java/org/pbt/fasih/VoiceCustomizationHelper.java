package org.pbt.fasih;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Voice customization: the voices preferred for numbers and emojis, the app's own rate and pitch
 * limits, and the validation of user dictionary entries.
 */
public final class VoiceCustomizationHelper {
    private static final String CONTEXT_AUTO = "context_auto";
    private static final String PREF_NUMBERS_VOICE = "voice_for_numbers";
    private static final String PREF_EMOJIS_VOICE = "voice_for_emojis";

    /** One choice of the voice pickers: a voice (engine name) or reading by context. */
    private static final class VoiceOption {
        final String key;
        final String label;

        VoiceOption(String key, String label) {
            this.key = key;
            this.label = label;
        }
    }

    private VoiceCustomizationHelper() {
    }

    /** Kept for callers; the settings are read when needed. */
    public static void syncSettings(Context context) {
    }

    private static boolean screenReaderControlsRateAndPitch(Context context) {
        if (context != null) {
            try {
                return PreferenceManager.getDefaultSharedPreferences(context).getBoolean("allow_screen_reader_rate_pitch", true);
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    /** The screen reader's rate when it controls the rate, else the app's; limited to 0.2–8. */
    public static double calculatePrimaryRate(Context context, double appRate, double requestRate) {
        double rate = screenReaderControlsRateAndPitch(context) ? requestRate : appRate;
        return Math.min(8.0, Math.max(0.2, rate));
    }

    /** The screen reader's pitch when it controls the pitch, else the app's; limited to 0.3–2.5. */
    public static double calculatePrimaryPitch(Context context, double appPitch, double requestPitch) {
        double pitch = screenReaderControlsRateAndPitch(context) ? requestPitch : appPitch;
        return Math.min(2.5, Math.max(0.3, pitch));
    }

    public static String formatNumber(String number) {
        if (number == null || number.isEmpty()) {
            return number;
        }
        return LeadingZeroHelper.formatCardinalPreservingLeadingZeros(ArabicTextNormalizer.foldDigits(number));
    }

    public static String formatEnglishDigitsIfNeeded(String text) {
        return text == null ? null : ArabicTextNormalizer.foldDigits(text);
    }

    /** Adds a dictionary entry after checking it; shows why when it is refused. */
    public static boolean tryAddEntry(Context context, DictionaryManager.UserDict dict, String original, String replacement) {
        String from = original != null ? original.trim() : "";
        String to = replacement != null ? replacement.trim() : "";
        if (!isValidEntry(context, dict, from, to, -1)) {
            return false;
        }
        if (dict != null) {
            dict.add(from, to);
        }
        return true;
    }

    /** Changes entry {@code index} after checking it; shows why when it is refused. */
    public static boolean tryUpdateEntry(Context context, DictionaryManager.UserDict dict, int index,
                                         String original, String replacement) {
        String from = original != null ? original.trim() : "";
        String to = replacement != null ? replacement.trim() : "";
        if (!isValidEntry(context, dict, from, to, index)) {
            return false;
        }
        if (dict != null) {
            dict.update(index, from, to);
        }
        return true;
    }

    /**
     * Both fields filled, the replacement different from the term, and no other entry (other than
     * {@code skipIndex}) for the same term, written the same way or differing only in diacritics.
     */
    private static boolean isValidEntry(Context context, DictionaryManager.UserDict dict, String from, String to,
                                        int skipIndex) {
        if (from.isEmpty() || to.isEmpty()) {
            toast(context, R.string.dict_err_empty_fields);
            return false;
        }
        if (from.equals(to)) {
            toast(context, R.string.dict_err_same_text);
            return false;
        }
        List<DictionaryManager.UserEntry> entries = dict != null ? dict.getAll() : null;
        if (entries == null) {
            return true;
        }
        String normalized = UserDictEngine.normalizeForDuplicateCheck(from);
        for (int i = 0; i < entries.size(); i++) {
            DictionaryManager.UserEntry entry = entries.get(i);
            if (i == skipIndex || entry == null) {
                continue;
            }
            boolean duplicate = from.equals(entry.getOriginal())
                    || (!normalized.isEmpty() && normalized.equals(UserDictEngine.normalizeForDuplicateCheck(entry.getOriginal())));
            if (duplicate) {
                toast(context, R.string.dict_err_duplicate);
                return false;
            }
        }
        return true;
    }

    private static void toast(Context context, int message) {
        if (context != null) {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
        }
    }

    /** "By context" first, then every installed voice. */
    private static List<VoiceOption> buildVoiceOptions(Context context) {
        List<VoiceOption> options = new ArrayList<>();
        options.add(new VoiceOption(CONTEXT_AUTO, context != null
                ? context.getString(R.string.voice_context_auto) : "Read according to text context (default)"));
        if (context != null) {
            for (VoiceCatalog.InstalledVoice voice : VoiceCatalog.getInstalledAllVoices(context)) {
                options.add(new VoiceOption(voice.engineName, voice.displayWithLanguage));
            }
        }
        return options;
    }

    /** The label of a stored choice; an unknown or missing voice shows as "by context". */
    public static String getDisplayName(Context context, String key) {
        List<VoiceOption> options = buildVoiceOptions(context);
        if (key != null && !CONTEXT_AUTO.equalsIgnoreCase(key)) {
            for (int i = 1; i < options.size(); i++) {
                if (options.get(i).key.equalsIgnoreCase(key)) {
                    return options.get(i).label;
                }
            }
        }
        return options.get(0).label;
    }

    public static String getDisplayName(String key) {
        return getDisplayName(null, key);
    }

    /** Tells the speech service that a setting changed. */
    public static void notifyChange(Activity activity) {
        if (activity == null) {
            return;
        }
        try {
            LocalBroadcastManager.getInstance(activity).sendBroadcast(new Intent(RHVoiceService.ACTION_CONFIG_CHANGE));
        } catch (Throwable ignored) {
        }
    }

    public static void setup(final Activity activity) {
        if (activity == null) {
            return;
        }
        View numbers = activity.findViewById(R.id.card_numbers_voice);
        if (numbers != null) {
            numbers.setOnClickListener(v -> showNumbersDialog(activity));
        }
        View emojis = activity.findViewById(R.id.card_emojis_voice);
        if (emojis != null) {
            emojis.setOnClickListener(v -> showEmojisDialog(activity));
        }
        updateUi(activity);
    }

    private static View buildNoteHeader(Activity activity, int title, int body) {
        View header = LayoutInflater.from(activity).inflate(R.layout.dialog_note_header, null);
        TextView titleView = header.findViewById(R.id.tv_dialog_note_title);
        if (titleView != null) {
            titleView.setText(title);
        }
        TextView bodyView = header.findViewById(R.id.tv_dialog_note_body);
        if (bodyView != null) {
            bodyView.setText(body);
        }
        return header;
    }

    /** The voice for emojis; its title explains the screen reader setting this needs. */
    public static void showEmojisDialog(Activity activity) {
        if (activity == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setCustomTitle(buildNoteHeader(activity, R.string.emojis_voice_title, R.string.emoji_voice_dialog_note));
        showVoiceChoice(activity, builder, PREF_EMOJIS_VOICE);
    }

    public static void showNumbersDialog(Activity activity) {
        if (activity == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle(R.string.numbers_voice_title);
        showVoiceChoice(activity, builder, PREF_NUMBERS_VOICE);
    }

    private static void showVoiceChoice(final Activity activity, AlertDialog.Builder builder, final String prefKey) {
        final List<VoiceOption> options = buildVoiceOptions(activity);
        String current = PreferenceManager.getDefaultSharedPreferences(activity).getString(prefKey, CONTEXT_AUTO);
        CharSequence[] labels = new CharSequence[options.size()];
        int selected = 0;
        for (int i = 0; i < options.size(); i++) {
            labels[i] = options.get(i).label;
            if (options.get(i).key.equalsIgnoreCase(current)) {
                selected = i;
            }
        }
        builder.setSingleChoiceItems(labels, selected, (dialog, which) -> {
            if (which >= 0 && which < options.size()) {
                PreferenceManager.getDefaultSharedPreferences(activity).edit()
                        .putString(prefKey, options.get(which).key).apply();
                updateUi(activity);
                notifyChange(activity);
            }
            if (dialog != null) {
                dialog.dismiss();
            }
        });
        builder.setNegativeButton(android.R.string.cancel, null);
        builder.show();
    }

    /** Shows the current choices; the emoji voice only while emojis are read. */
    public static void updateUi(Activity activity) {
        if (activity == null) {
            return;
        }
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        View emojisCard = activity.findViewById(R.id.card_emojis_voice);
        if (emojisCard != null) {
            emojisCard.setVisibility(prefs.getBoolean(DictionaryManager.PREF_READ_EMOJIS, true) ? View.VISIBLE : View.GONE);
        }
        TextView numbersTitle = activity.findViewById(R.id.tv_numbers_voice_title);
        if (numbersTitle != null) {
            numbersTitle.setText(activity.getString(R.string.numbers_voice_title) + ": "
                    + getDisplayName(activity, prefs.getString(PREF_NUMBERS_VOICE, CONTEXT_AUTO)));
        }
        TextView emojisTitle = activity.findViewById(R.id.tv_emojis_voice_title);
        if (emojisTitle != null) {
            emojisTitle.setText(activity.getString(R.string.emojis_voice_title) + ": "
                    + getDisplayName(activity, prefs.getString(PREF_EMOJIS_VOICE, CONTEXT_AUTO)));
        }
    }
}
