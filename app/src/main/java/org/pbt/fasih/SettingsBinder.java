package org.pbt.fasih;

import android.app.Activity;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.SeekBar;

/** Binds settings-screen controls to preferences; shared by the general and secondary voice screens. */
final class SettingsBinder {

    private SettingsBinder() {
    }

    /**
     * Binds a slider to {@code intKey}. When {@code engineKey} is set, the value plus
     * {@code engineOffset} is also stored there as text for the engine. Only changes made by the
     * user are saved.
     */
    static void bindSlider(final Activity activity, int viewId, final SharedPreferences prefs, final String intKey,
                           int defaultValue, final String engineKey, final int engineOffset, final Runnable onChange) {
        SeekBar slider = activity.findViewById(viewId);
        if (slider == null) {
            return;
        }
        slider.setProgress(prefs.getInt(intKey, defaultValue));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                SharedPreferences.Editor editor = prefs.edit().putInt(intKey, value);
                if (engineKey != null) {
                    editor.putString(engineKey, String.valueOf(value + engineOffset));
                }
                editor.apply();
                onChange.run();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
    }

    /** Binds a switch to a boolean preference. */
    static void bindSwitch(Activity activity, int viewId, final SharedPreferences prefs, final String key,
                           boolean defaultValue, final Runnable onChange) {
        CompoundButton toggle = activity.findViewById(viewId);
        if (toggle == null) {
            return;
        }
        toggle.setChecked(prefs.getBoolean(key, defaultValue));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            prefs.edit().putBoolean(key, checked).apply();
            onChange.run();
        });
    }

    /**
     * Binds the "allow screen readers to control speech rate and pitch" switch: while it is on,
     * the app's own speed and pitch sliders are hidden.
     */
    static void bindScreenReaderControl(final Activity activity, int viewId, final SharedPreferences prefs,
                                        final String key, final Runnable onChange) {
        CompoundButton toggle = activity.findViewById(viewId);
        if (toggle == null) {
            return;
        }
        boolean allowed = prefs.getBoolean(key, true);
        toggle.setChecked(allowed);
        showRateAndPitch(activity, !allowed);
        toggle.setOnCheckedChangeListener((button, checked) -> {
            prefs.edit().putBoolean(key, checked).apply();
            showRateAndPitch(activity, !checked);
            onChange.run();
        });
    }

    private static void showRateAndPitch(Activity activity, boolean visible) {
        int visibility = visible ? View.VISIBLE : View.GONE;
        View speed = activity.findViewById(R.id.card_seek_speed);
        if (speed != null) {
            speed.setVisibility(visibility);
        }
        View pitch = activity.findViewById(R.id.card_seek_pitch);
        if (pitch != null) {
            pitch.setVisibility(visibility);
        }
    }
}
