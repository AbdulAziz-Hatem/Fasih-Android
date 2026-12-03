package org.pbt.fasih;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.view.View;
import android.widget.TextView;
import com.google.android.material.appbar.MaterialToolbar;

/** The general (or, when the secondary voice has its own settings, primary voice) settings screen. */
public final class GeneralSettingsHelper {

    private GeneralSettingsHelper() {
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
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        Runnable changed = () -> notifyChange(activity);
        PunctuationLevelSetting.bind(activity, SymbolReadingHelper.PREF_LEVEL, changed);
        updateToolbar(activity);
        SettingsBinder.bindSlider(activity, R.id.seek_speed, prefs, "language.ara.rate_int", 50, "language.ara.rate", 50, changed);
        SettingsBinder.bindSlider(activity, R.id.seek_pitch, prefs, "language.ara.pitch_int", 50, "language.ara.pitch", 50, changed);
        SettingsBinder.bindSlider(activity, R.id.seek_volume, prefs, "language.ara.volume_int", 100, "language.ara.volume", 0, changed);
        SettingsBinder.bindSwitch(activity, R.id.switch_pause_sukoon, prefs, "pause_sukoon", true, changed);
        SettingsBinder.bindSwitch(activity, R.id.switch_read_emojis, prefs, DictionaryManager.PREF_READ_EMOJIS, true, changed);
        SettingsBinder.bindScreenReaderControl(activity, R.id.switch_allow_screen_reader_rate_pitch, prefs,
                "allow_screen_reader_rate_pitch", changed);
        ConsonantRepairHelper.setupCard(activity);
        SettingsActivityHelper.setup(activity);
        // Turning automatic checks back on checks again on the next start instead of waiting a day.
        SettingsBinder.bindSwitch(activity, R.id.switch_auto_check_updates, prefs, UpdateHelper.PREF_AUTO_CHECK_UPDATES, true,
                () -> {
                    if (prefs.getBoolean(UpdateHelper.PREF_AUTO_CHECK_UPDATES, true)) {
                        prefs.edit().remove(UpdateHelper.PREF_LAST_AUTO_CHECK_MS).apply();
                    }
                });
    }

    public static boolean isSeparateSecondaryActive(Activity activity) {
        if (activity == null || VoiceCatalog.getInstalledSecondaryVoices(activity).isEmpty()) {
            return false;
        }
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        return prefs.getBoolean("use_bilingual", true) && prefs.getBoolean("separate_secondary_settings", false);
    }

    public static void updateToolbar(Activity activity) {
        if (activity == null) {
            return;
        }
        boolean separate = isSeparateSecondaryActive(activity);
        MaterialToolbar toolbar = activity.findViewById(R.id.settings_toolbar);
        if (toolbar != null) {
            toolbar.setTitle(separate ? R.string.primary_voice_settings : R.string.general_settings);
        }
        ConsonantRepairHelper.updateCard(activity);
        SettingsActivityHelper.updateSecondaryVisibility(activity);
    }

    public static void updateSettingsActivityUi(Activity activity) {
        if (activity == null) {
            return;
        }
        boolean separate = isSeparateSecondaryActive(activity);
        TextView title = activity.findViewById(R.id.tv_general_settings_title);
        if (title != null) {
            title.setText(separate ? R.string.primary_voice_settings : R.string.general_settings);
        }
        View secondaryCard = activity.findViewById(R.id.card_secondary_settings);
        if (secondaryCard != null) {
            secondaryCard.setVisibility(separate ? View.VISIBLE : View.GONE);
        }
    }
}
