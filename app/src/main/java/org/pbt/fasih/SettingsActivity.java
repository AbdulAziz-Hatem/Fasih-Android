package org.pbt.fasih;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;

/** Settings hub: links to the system TTS settings and to every settings section of the app. */
public class SettingsActivity extends AppCompatActivity implements View.OnClickListener {

    private static final int[] CLICKABLE_IDS = {
            R.id.btn_enable_engine,
            R.id.btn_general_settings,
            R.id.btn_voice_customization,
            R.id.btn_preprocessing_settings,
            R.id.card_secondary_settings,
            R.id.btn_secondary_settings,
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        MaterialToolbar toolbar = findViewById(R.id.settings_toolbar);
        if (toolbar != null) {
            setSupportActionBar(toolbar);
            toolbar.setNavigationOnClickListener(v -> finish());
        }

        for (int id : CLICKABLE_IDS) {
            View view = findViewById(id);
            if (view != null) {
                view.setOnClickListener(this);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        GeneralSettingsHelper.updateSettingsActivityUi(this);
    }

    @Override
    public void onClick(View view) {
        if (view == null) {
            return;
        }
        int id = view.getId();
        if (id == R.id.btn_enable_engine) {
            openTtsSettings();
        } else if (id == R.id.btn_general_settings) {
            startActivity(new Intent(this, GeneralSettingsActivity.class));
        } else if (id == R.id.btn_voice_customization) {
            startActivity(new Intent(this, VoiceCustomizationActivity.class));
        } else if (id == R.id.btn_preprocessing_settings) {
            startActivity(new Intent(this, PreprocessingSettingsActivity.class));
        } else if (id == R.id.card_secondary_settings || id == R.id.btn_secondary_settings) {
            startActivity(new Intent(this, SecondaryVoiceSettingsActivity.class));
        }
    }

    private void openTtsSettings() {
        try {
            Intent intent = new Intent("com.android.settings.TTS_SETTINGS");
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            try {
                Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception ignored) {
            }
        }
    }

    public static void show(Context context) {
        Intent intent = new Intent(context, SettingsActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }
}
