package org.pbt.fasih;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.preference.PreferenceManager;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;

/**
 * "Advanced settings" of the primary voice, or of the secondary voice when it has its own
 * settings: clarity, breathiness, the modulation postfilter and (primary only) consonant repair.
 * Not available for premium voices.
 */
public class AdvancedSettingsActivity extends AppCompatActivity {
    private static final String[] BREATH_VALUES = {FasihQualityHelper.DEFAULT_BREATHINESS, "b6", "b12", "b20"};

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_advanced_settings);
        Intent intent = getIntent();
        boolean secondary = intent != null && intent.getBooleanExtra(FasihQualityHelper.EXTRA_SECONDARY_MODE, false);
        if (secondary ? UnitsPackageHelper.isSecondaryUnitVoice(this) : UnitsPackageHelper.isPrimaryUnitVoice(this)) {
            finish();
            return;
        }
        boolean showRepair = !secondary && (intent == null || intent.getBooleanExtra(FasihQualityHelper.EXTRA_SHOW_REPAIR, true));
        final String clarityKey = secondary ? FasihQualityHelper.PREF_SEC_CLARITY : FasihQualityHelper.PREF_CLARITY;
        final String breathinessKey = secondary ? FasihQualityHelper.PREF_SEC_BREATHINESS : FasihQualityHelper.PREF_BREATHINESS;
        final String modulationKey = secondary ? FasihQualityHelper.PREF_SEC_MODULATION : FasihQualityHelper.PREF_MODULATION;

        MaterialToolbar toolbar = findViewById(R.id.settings_toolbar);
        if (toolbar != null) {
            setSupportActionBar(toolbar);
            toolbar.setTitle(R.string.advanced_settings_title);
            toolbar.setNavigationOnClickListener(v -> finish());
        }
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);

        SeekBar clarity = findViewById(R.id.seek_clarity);
        if (clarity != null) {
            clarity.setProgress(Math.max(0, Math.min(100, prefs.getInt(clarityKey, 50))));
            clarity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                    if (fromUser) {
                        prefs.edit().putInt(clarityKey, value).apply();
                        FasihQualityHelper.scheduleApply(AdvancedSettingsActivity.this);
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                }
            });
        }

        final TextView breathinessValue = findViewById(R.id.tv_breathiness_value);
        if (breathinessValue != null) {
            breathinessValue.setText(FasihQualityHelper.getBreathinessLabel(this,
                    prefs.getString(breathinessKey, FasihQualityHelper.DEFAULT_BREATHINESS)));
        }
        View breathinessCard = findViewById(R.id.card_breathiness);
        if (breathinessCard != null) {
            breathinessCard.setOnClickListener(v -> showBreathinessDialog(prefs, breathinessKey, breathinessValue));
        }

        CompoundButton modulation = findViewById(R.id.switch_modulation_postfilter);
        if (modulation != null) {
            modulation.setChecked(prefs.getBoolean(modulationKey, true));
            modulation.setOnCheckedChangeListener((button, checked) -> {
                prefs.edit().putBoolean(modulationKey, checked).apply();
                FasihQualityHelper.scheduleApply(this);
            });
        }

        View repairCard = findViewById(R.id.card_consonant_repair);
        if (repairCard != null) {
            repairCard.setVisibility(showRepair ? View.VISIBLE : View.GONE);
        }
        CompoundButton repair = findViewById(R.id.switch_consonant_repair);
        if (repair != null) {
            if (showRepair) {
                repair.setChecked(prefs.getBoolean("consonant_repair", false));
                repair.setOnCheckedChangeListener((button, checked) -> {
                    prefs.edit().putBoolean("consonant_repair", checked).apply();
                    FasihQualityHelper.scheduleApply(this);
                });
            } else {
                repair.setOnCheckedChangeListener(null);
            }
        }
    }

    /** Lets the user pick the breathiness level. */
    public void showBreathinessDialog(final SharedPreferences prefs, final String key, final TextView valueView) {
        String current = prefs.getString(key, FasihQualityHelper.DEFAULT_BREATHINESS);
        int selected = 0;
        for (int i = 0; i < BREATH_VALUES.length; i++) {
            if (BREATH_VALUES[i].equals(current)) {
                selected = i;
                break;
            }
        }
        final String[] labels = {
                getString(R.string.breathiness_b0), getString(R.string.breathiness_b6),
                getString(R.string.breathiness_b12), getString(R.string.breathiness_b20)
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.breathiness_title)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    if (which >= 0 && which < BREATH_VALUES.length) {
                        prefs.edit().putString(key, BREATH_VALUES[which]).apply();
                        if (valueView != null) {
                            valueView.setText(labels[which]);
                        }
                        FasihQualityHelper.scheduleApply(this);
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
