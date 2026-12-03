package org.pbt.fasih;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

/** The secondary (non-Arabic) voice settings screen, shown when that voice has its own settings. */
public final class SecondarySettingsHelper {

    private SecondarySettingsHelper() {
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
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        Runnable changed = () -> notifyChange(activity);
        PunctuationLevelSetting.bind(activity, SymbolReadingHelper.PREF_SECONDARY_LEVEL, changed);
        SettingsBinder.bindSlider(activity, R.id.seek_speed, prefs, "sec_speech_rate", 50, "language.eng.rate", 50, changed);
        SettingsBinder.bindSlider(activity, R.id.seek_pitch, prefs, "sec_speech_pitch", 50, "language.eng.pitch", 50, changed);
        SettingsBinder.bindSlider(activity, R.id.seek_volume, prefs, "sec_speech_volume", 100, "language.eng.volume", 0, changed);
        SettingsBinder.bindSlider(activity, R.id.seek_high_pass, prefs, "sec_high_pass_filter", 0, null, 0, changed);
        SettingsBinder.bindSwitch(activity, R.id.switch_use_48khz, prefs, "sec_use_48khz", false, changed);
        SettingsBinder.bindSwitch(activity, R.id.switch_boost_volume, prefs, "sec_boost_volume", false, changed);
        SettingsBinder.bindScreenReaderControl(activity, R.id.switch_sec_allow_screen_reader_rate_pitch, prefs,
                "sec_allow_screen_reader_rate_pitch", changed);
        FasihQualityHelper.setupSecondarySettingsCard(activity);
    }
}
