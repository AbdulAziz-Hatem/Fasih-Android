package org.pbt.fasih;

import android.os.Bundle;
import android.view.View;
import com.google.android.material.appbar.MaterialToolbar;
import androidx.appcompat.app.AppCompatActivity;

public class GeneralSettingsActivity extends AppCompatActivity {
    @Override
    public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setContentView(R.layout.activity_general_settings);
        MaterialToolbar materialToolbar = (MaterialToolbar) findViewById(R.id.settings_toolbar);
        if (materialToolbar != null) {
            setSupportActionBar(materialToolbar);
            materialToolbar.setNavigationOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    GeneralSettingsActivity.this.finish();
                }
            });
        }
        GeneralSettingsHelper.setup(this);
    }

    @Override
    public void onResume() {
        super.onResume();
        GeneralSettingsHelper.updateToolbar(this);
    }
}
