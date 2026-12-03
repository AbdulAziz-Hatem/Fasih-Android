package org.pbt.fasih;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.view.View;
import android.view.ViewParent;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.google.android.material.appbar.MaterialToolbar;

/** The audio and bilingual part of the general settings screen. */
public final class SettingsActivityHelper {

    private SettingsActivityHelper() {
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

    /**
     * "Bilingual speech" is shown only when a secondary voice is installed, and "separate settings
     * for the secondary voice" only while bilingual speech is on.
     */
    public static void updateSecondaryVisibility(Activity activity) {
        if (activity == null) {
            return;
        }
        boolean hasSecondary = !VoiceCatalog.getInstalledSecondaryVoices(activity).isEmpty();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        boolean bilingual = hasSecondary && prefs.getBoolean("use_bilingual", true);
        setRowVisible(activity, R.id.switch_use_bilingual, hasSecondary);
        setRowVisible(activity, R.id.switch_separate_secondary, bilingual);
    }

    /** Shows or hides the row (the switch's parent) that holds {@code switchId}. */
    private static void setRowVisible(Activity activity, int switchId, boolean visible) {
        View toggle = activity.findViewById(switchId);
        ViewParent row = toggle != null ? toggle.getParent() : null;
        if (row instanceof View) {
            ((View) row).setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    public static void setup(final Activity activity) {
        if (activity == null) {
            return;
        }
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        Runnable changed = () -> notifyChange(activity);
        Runnable layoutChanged = () -> {
            GeneralSettingsHelper.updateToolbar(activity);
            notifyChange(activity);
        };
        SettingsBinder.bindSlider(activity, R.id.seek_high_pass, prefs, "high_pass_filter", 0, null, 0, changed);
        SettingsBinder.bindSwitch(activity, R.id.switch_use_bilingual, prefs, "use_bilingual", true, () -> {
            ArabicTextNormalizer.useBilingual = prefs.getBoolean("use_bilingual", true);
            layoutChanged.run();
        });
        SettingsBinder.bindSwitch(activity, R.id.switch_separate_secondary, prefs, "separate_secondary_settings", false,
                layoutChanged);
        MaterialToolbar toolbar = activity.findViewById(R.id.settings_toolbar);
        if (toolbar != null) {
            toolbar.setTitle(GeneralSettingsHelper.isSeparateSecondaryActive(activity)
                    ? R.string.primary_voice_settings : R.string.general_settings);
        }
        SettingsBinder.bindSwitch(activity, R.id.switch_use_48khz, prefs, "use_48khz", false, changed);
        SettingsBinder.bindSwitch(activity, R.id.switch_boost_volume, prefs, "boost_volume", false, changed);
        updateSecondaryVisibility(activity);
    }
}
