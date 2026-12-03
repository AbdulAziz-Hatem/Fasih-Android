package org.pbt.fasih;

import android.os.Bundle;
import android.view.View;
import com.google.android.material.appbar.MaterialToolbar;
import androidx.appcompat.app.AppCompatActivity;

public class VoiceCustomizationActivity extends AppCompatActivity {
    @Override
    public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setContentView(R.layout.activity_voice_customization);
        MaterialToolbar materialToolbar = (MaterialToolbar) findViewById(R.id.settings_toolbar);
        if (materialToolbar != null) {
            setSupportActionBar(materialToolbar);
            materialToolbar.setTitle(R.string.voice_customization_settings);
            materialToolbar.setNavigationOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    VoiceCustomizationActivity.this.finish();
                }
            });
        }
        VoiceCustomizationHelper.setup(this);
    }

    @Override
    public void onResume() {
        super.onResume();
        VoiceCustomizationHelper.updateUi(this);
    }
}
