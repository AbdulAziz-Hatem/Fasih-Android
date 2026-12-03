package org.pbt.fasih;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.Spinner;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;

/** Binds the "text preprocessing settings" screen: diacritization, its model, pause sukoon, phone numbers. */
public final class PreprocessingSettingsHelper {

    private PreprocessingSettingsHelper() {
    }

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

        CompoundButton diacritize = activity.findViewById(R.id.switch_diacritize_arabic);
        if (diacritize != null) {
            diacritize.setChecked(prefs.getBoolean("diacritize_arabic", true));
            diacritize.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton button, boolean checked) {
                    prefs.edit().putBoolean("diacritize_arabic", checked).apply();
                    updateUi(activity);
                    notifyChange(activity);
                }
            });
        }

        Spinner modelSpinner = activity.findViewById(R.id.spinner_diacritizer_model);
        if (modelSpinner != null) {
            DiacritizerModelHelper.setupModelSpinner(activity, modelSpinner, R.string.diacritizer_model_rawi, R.string.diacritizer_model_barq);
        }

        CompoundButton pauseSukoon = activity.findViewById(R.id.switch_pause_sukoon);
        if (pauseSukoon != null) {
            pauseSukoon.setChecked(prefs.getBoolean("pause_sukoon", true));
            pauseSukoon.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton button, boolean checked) {
                    prefs.edit().putBoolean("pause_sukoon", checked).apply();
                    notifyChange(activity);
                }
            });
        }

        setupPhoneNumberCard(activity, prefs);
        updateUi(activity);
    }

    private static void setupPhoneNumberCard(final Activity activity, final SharedPreferences prefs) {
        String[] labels = {
                activity.getString(R.string.phone_numbers_digits),
                activity.getString(R.string.phone_numbers_pairs),
                activity.getString(R.string.phone_numbers_groups),
                activity.getString(R.string.phone_numbers_plain)
        };
        ChoiceCard.bind(activity, R.id.card_phone_numbers, R.id.tv_phone_numbers_label,
                R.string.phone_numbers_title, PhoneNumberHelper.PREF_STYLE, PhoneNumberHelper.STYLES, labels,
                PhoneNumberHelper.STYLE_DIGITS, () -> notifyChange(activity));
    }

    /** The model and pause-sukoon cards are shown only while diacritization is on. */
    public static void updateUi(Activity activity) {
        if (activity == null) {
            return;
        }
        int visibility = PreferenceManager.getDefaultSharedPreferences(activity).getBoolean("diacritize_arabic", true)
                ? View.VISIBLE : View.GONE;
        View modelCard = activity.findViewById(R.id.card_diacritizer_model);
        if (modelCard != null) {
            modelCard.setVisibility(visibility);
        }
        View sukoonCard = activity.findViewById(R.id.card_pause_sukoon);
        if (sukoonCard != null) {
            sukoonCard.setVisibility(visibility);
        }
    }
}
