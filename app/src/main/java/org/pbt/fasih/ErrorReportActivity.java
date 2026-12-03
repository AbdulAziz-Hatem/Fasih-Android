package org.pbt.fasih;

import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

/**
 * Opened from the error notification: an invisible screen that only hosts the error dialog
 * (shown by {@link CrashReporter} when the screen resumes) and closes with it.
 */
public class ErrorReportActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void onPostResume() {
        super.onPostResume();
        // No report waiting (it was already shown from another screen): nothing to host.
        getWindow().getDecorView().post(() -> {
            if (!ErrorReportHelper.isDialogShowing() && !isFinishing()) {
                finish();
            }
        });
    }
}
