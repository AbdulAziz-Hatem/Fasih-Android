package org.pbt.fasih;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import androidx.appcompat.app.AppCompatActivity;

public class VoiceDownloadActivity extends AppCompatActivity implements VoiceDownloadService.Listener {
    public static final String EXTRA_ATTACH_ONLY = "extra_attach_only";
    public static final String EXTRA_IS_UPDATE = "extra_is_update";
    public static final String EXTRA_LANG_ID = "extra_lang_id";
    public static final String EXTRA_VOICE_ID = "extra_voice_id";
    private static final int REQ_POST_NOTIFICATIONS = 9001;

    private ProgressBar progressBar;
    private TextView statusText;
    private boolean installingShown;
    private MaterialButton btnBackground;
    private MaterialButton btnCancel;
    private String voiceId;
    private boolean isUpdate = false;
    private boolean finished = false;
    private boolean promotedToBackground = false;
    private int lastUiPct = -1;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_voice_download);

        Intent intent = getIntent();
        String langId = intent != null ? intent.getStringExtra(EXTRA_LANG_ID) : "Arabic";
        if (langId == null || langId.isEmpty()) {
            langId = "Arabic";
        }
        String reqVoiceId = intent != null ? intent.getStringExtra(EXTRA_VOICE_ID) : null;
        this.isUpdate = intent != null && intent.getBooleanExtra(EXTRA_IS_UPDATE, false);

        VoiceCatalogData.LanguageSpec langSpec = VoiceCatalog.findLanguage(this, langId);
        VoiceCatalogData.VoiceSpec voiceSpec = null;
        if (langSpec != null && langSpec.voices != null && reqVoiceId != null) {
            for (int i = 0; i < langSpec.voices.size(); i++) {
                VoiceCatalogData.VoiceSpec vs = langSpec.voices.get(i);
                if (vs.id.equalsIgnoreCase(reqVoiceId)) {
                    voiceSpec = vs;
                    break;
                }
            }
        }
        if (langSpec == null || voiceSpec == null) {
            Toast.makeText(this, R.string.voice_download_failed, Toast.LENGTH_SHORT).show();
            this.finished = true;
            finish();
            return;
        }

        boolean attachOnly = intent != null && intent.getBooleanExtra(EXTRA_ATTACH_ONLY, false);
        if (attachOnly && VoiceDownloadService.getActiveTask(voiceSpec.id) == null) {
            this.finished = true;
            finish();
            return;
        }
        VoiceDownloadService.TaskInfo task = VoiceDownloadService.startOrAttach(this, langSpec, voiceSpec, this.isUpdate);
        if (task == null) {
            Toast.makeText(this, R.string.voice_download_failed, Toast.LENGTH_SHORT).show();
            this.finished = true;
            finish();
            return;
        }
        this.voiceId = task.voiceId;
        this.isUpdate = task.isUpdate;

        String title = getString(
                this.isUpdate ? R.string.voice_updating_title : R.string.voice_downloading_title,
                task.displayName);
        setTitle(title);
        MaterialToolbar toolbar = (MaterialToolbar) findViewById(R.id.vm_toolbar);
        if (toolbar != null) {
            toolbar.setTitle(title);
            setSupportActionBar(toolbar);
            toolbar.setNavigationOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    handleBackNavigation();
                }
            });
            PlayButtonHelper.forceToolbarWhiteTitle(toolbar);
        }

        this.statusText = (TextView) findViewById(R.id.vm_dl_status);
        this.progressBar = (ProgressBar) findViewById(R.id.vm_dl_progress);
        if (this.progressBar != null) {
            this.progressBar.setMax(100);
            this.progressBar.setProgress(task.progress);
            this.lastUiPct = task.progress;
        }
        showTaskState(task);

        this.btnBackground = (MaterialButton) findViewById(R.id.vm_dl_background);
        if (this.btnBackground != null) {
            if (task.backgrounded) {
                this.btnBackground.setVisibility(View.GONE);
            } else {
                this.btnBackground.setVisibility(View.VISIBLE);
                this.btnBackground.setText(this.isUpdate ? R.string.update_in_background_btn : R.string.download_in_background_btn);
                this.btnBackground.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        onBackgroundClicked();
                    }
                });
            }
        }

        this.btnCancel = (MaterialButton) findViewById(R.id.vm_dl_cancel);
        if (this.btnCancel != null) {
            if (this.isUpdate) {
                this.btnCancel.setText(R.string.cancel_update_btn);
            }
            this.btnCancel.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    cancelAndExit();
                }
            });
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (this.finished || this.voiceId == null) {
            return;
        }
        VoiceDownloadService.addListener(this);
        VoiceDownloadService.TaskInfo active = VoiceDownloadService.getActiveTask(this.voiceId);
        if (active == null) {
            this.finished = true;
            finish();
            return;
        }
        if (this.progressBar != null && active.progress != this.lastUiPct) {
            this.lastUiPct = active.progress;
            this.progressBar.setProgress(active.progress);
        }
        showTaskState(active);
        if (this.btnBackground != null && active.backgrounded) {
            this.btnBackground.setVisibility(View.GONE);
        }
    }

    @Override
    public void onPause() {
        VoiceDownloadService.removeListener(this);
        super.onPause();
    }

    @Override
    public void onDestroy() {
        VoiceDownloadService.removeListener(this);
        if (isFinishing() && !isChangingConfigurations() && !this.promotedToBackground && !this.finished && this.voiceId != null) {
            VoiceDownloadService.TaskInfo active = VoiceDownloadService.getActiveTask(this.voiceId);
            if (active != null && !active.backgrounded) {
                this.finished = true;
                VoiceDownloadService.cancelDownload(this, this.voiceId);
            }
        }
        super.onDestroy();
    }

    private void onBackgroundClicked() {
        if (this.finished || this.voiceId == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_POST_NOTIFICATIONS);
            return;
        }
        promoteToBackgroundAndClose();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS && !this.finished) {
            promoteToBackgroundAndClose();
        }
    }

    private void promoteToBackgroundAndClose() {
        if (this.finished || this.voiceId == null) {
            return;
        }
        this.promotedToBackground = true;
        VoiceDownloadService.promoteToBackground(this, this.voiceId);
        this.finished = true;
        finish();
    }

    private void handleBackNavigation() {
        if (this.finished) {
            return;
        }
        if (this.voiceId != null) {
            VoiceDownloadService.TaskInfo active = VoiceDownloadService.getActiveTask(this.voiceId);
            if (active != null && active.backgrounded) {
                this.finished = true;
                finish();
                return;
            }
        }
        cancelAndExit();
    }

    private void cancelAndExit() {
        if (this.finished) {
            return;
        }
        this.finished = true;
        if (this.voiceId != null) {
            VoiceDownloadService.cancelDownload(this, this.voiceId);
        }
        Toast.makeText(this, this.isUpdate ? R.string.voice_update_cancelled : R.string.voice_download_cancelled, Toast.LENGTH_SHORT).show();
        finish();
    }

    @Override
    public boolean onSupportNavigateUp() {
        handleBackNavigation();
        return true;
    }

    @Override
    public void onBackPressed() {
        handleBackNavigation();
    }

    @Override
    public void onDownloadStateChanged(final VoiceDownloadService.TaskInfo task) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    onDownloadStateChanged(task);
                }
            });
            return;
        }
        if (this.finished || isFinishing() || isDestroyed() || task == null || this.voiceId == null) {
            return;
        }
        if (!this.voiceId.equalsIgnoreCase(task.voiceId)) {
            return;
        }
        if (task.cancelledFlag) {
            this.finished = true;
            Toast.makeText(this, this.isUpdate ? R.string.voice_update_cancelled : R.string.voice_download_cancelled, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (task.finished) {
            this.finished = true;
            if (task.success) {
                Toast.makeText(this, this.isUpdate ? R.string.voice_update_success : R.string.voice_download_success, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, VoiceDownloadService.failureMessage(this, task), Toast.LENGTH_LONG).show();
            }
            finish();
            return;
        }
        showTaskState(task);
        if (this.btnBackground != null && task.backgrounded) {
            this.btnBackground.setVisibility(View.GONE);
        }
        if (this.progressBar != null && task.progress != this.lastUiPct) {
            this.lastUiPct = task.progress;
            this.progressBar.setProgress(task.progress);
        }
    }

    /** Bytes downloaded so far, then "installing" once the download is complete. */
    private void showTaskState(VoiceDownloadService.TaskInfo task) {
        if (task.installing) {
            if (!this.installingShown) {
                this.installingShown = true;
                String title = getString(this.isUpdate ? R.string.voice_installing_update : R.string.voice_installing);
                setTitle(title);
                MaterialToolbar toolbar = (MaterialToolbar) findViewById(R.id.vm_toolbar);
                if (toolbar != null) {
                    toolbar.setTitle(title);
                }
                if (this.statusText != null) {
                    this.statusText.setText(title);
                    this.statusText.announceForAccessibility(title);
                }
                if (this.progressBar != null) {
                    this.progressBar.setIndeterminate(true);
                }
            }
            return;
        }
        if (this.statusText != null && task.downloadedBytes > 0L) {
            this.statusText.setText(VoiceDownloadService.formatDownloadedBytes(this, task));
        }
    }
}
