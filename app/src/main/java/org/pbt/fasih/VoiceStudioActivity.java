package org.pbt.fasih;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.textfield.TextInputEditText;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Guided zero-config Arabic voice recording studio with real-time quality gatekeeping
 * and on-device C++/NDK speaker adaptation over the bundled Zayd voice.
 */
public class VoiceStudioActivity extends AppCompatActivity {
    private static final String STATE_CURRENT_INDEX = "vs_current_index";
    private static final String STATE_LAST_VOICE_ID = "vs_last_voice_id";
    private static final long ROOM_CHECK_DURATION_MS = 3000L;
    private static final long PREROLL_NORMAL_MS = 250L;
    private static final long PREROLL_TALKBACK_MS = 900L;

    private enum Phase {
        INTRO,
        ROOM_CHECK,
        RECORDER,
        DONE
    }

    private View introCard;
    private View roomCheckCard;
    private View recorderContainer;
    private View doneCard;

    private MaterialCheckBox consentCheckbox;
    private MaterialButton btnStartCheck;
    private TextView roomStatusText;
    private ProgressBar roomProgress;
    private ProgressBar roomLevel;
    private MaterialButton btnRetryRoom;

    private TextView progressText;
    private TextView sentenceBadge;
    private ProgressBar sessionProgress;
    private TextView promptText;
    private ProgressBar liveLevel;
    private TextView gateStatus;
    private MaterialButton btnRecord;
    private MaterialButton btnListen;
    private MaterialButton btnPrev;
    private MaterialButton btnNext;

    private TextView doneSummary;
    private TextInputEditText inputVoiceName;
    private RadioGroup genderGroup;
    private ProgressBar buildProgress;
    private TextView buildStatus;
    private MaterialButton btnBuildVoice;
    private MaterialButton btnTestBuiltVoice;
    private MaterialButton btnUseBuiltVoice;

    private List<VoiceStudioPrompt> prompts;
    private int currentIndex = 0;
    private double baselineNoiseDbfs = Double.NaN;
    private boolean pendingRoomCheckAfterPermission = false;
    private boolean isPlayingTake = false;
    private boolean isPreparingCapture = false;
    private String lastBuiltVoiceId = null;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService storageExecutor = Executors.newSingleThreadExecutor();
    private final VoiceRecorderController recorder = new VoiceRecorderController();
    private Runnable pendingCaptureRunnable;

    private final BroadcastReceiver adaptReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (VoiceAdaptService.ACTION_ADAPT_PROGRESS.equals(action)) {
                int pct = intent.getIntExtra(VoiceAdaptService.EXTRA_PROGRESS, 0);
                String stage = intent.getStringExtra(VoiceAdaptService.EXTRA_STAGE);
                buildProgress.setVisibility(View.VISIBLE);
                buildProgress.setProgress(pct);
                buildStatus.setVisibility(View.VISIBLE);
                buildStatus.setText(mapAdaptStageMessage(stage, pct));
            } else if (VoiceAdaptService.ACTION_ADAPT_DONE.equals(action)) {
                lastBuiltVoiceId = intent.getStringExtra(VoiceAdaptService.EXTRA_VOICE_ID);
                int accepted = intent.getIntExtra(VoiceAdaptService.EXTRA_ACCEPTED, 0);
                double f0Hz = intent.getDoubleExtra(VoiceAdaptService.EXTRA_F0_HZ, 0.0);
                btnBuildVoice.setEnabled(true);
                buildProgress.setProgress(100);
                String msg = getString(
                        R.string.vs_build_success_format,
                        lastBuiltVoiceId,
                        accepted,
                        Math.round(f0Hz));
                buildStatus.setVisibility(View.VISIBLE);
                buildStatus.setTextColor(ContextCompat.getColor(VoiceStudioActivity.this, R.color.primary));
                buildStatus.setText(msg);
                buildStatus.announceForAccessibility(msg);
                btnTestBuiltVoice.setVisibility(View.VISIBLE);
                btnUseBuiltVoice.setVisibility(View.VISIBLE);
            } else if (VoiceAdaptService.ACTION_ADAPT_ERROR.equals(action)) {
                String err = intent.getStringExtra(VoiceAdaptService.EXTRA_ERROR);
                btnBuildVoice.setEnabled(true);
                buildProgress.setVisibility(View.GONE);
                buildStatus.setVisibility(View.VISIBLE);
                buildStatus.setTextColor(ContextCompat.getColor(VoiceStudioActivity.this, R.color.stop_button_bg));
                String display = "DEVICE_TOO_HOT".equals(err)
                        ? getString(R.string.vs_build_err_hot)
                        : getString(R.string.vs_build_err_generic, err != null ? err : "");
                buildStatus.setText(display);
                buildStatus.announceForAccessibility(display);
            }
        }
    };

    private final ActivityResultLauncher<String> micPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    if (pendingRoomCheckAfterPermission) {
                        pendingRoomCheckAfterPermission = false;
                        beginRoomCheck();
                    }
                } else {
                    pendingRoomCheckAfterPermission = false;
                    UiToastHelper.show(this, R.string.vs_mic_permission_required, Toast.LENGTH_LONG);
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_voice_studio);

        MaterialToolbar toolbar = findViewById(R.id.vs_toolbar);
        if (toolbar != null) {
            toolbar.setTitle(R.string.voice_studio_title);
            setSupportActionBar(toolbar);
            toolbar.setNavigationOnClickListener(v -> finish());
            PlayButtonHelper.forceToolbarWhiteTitle(toolbar);
        }

        prompts = VoiceStudioPrompt.loadAll(this);
        baselineNoiseDbfs = VoiceStudioStorage.getBaselineNoiseDbfs(this);
        int savedIndex = savedInstanceState != null ? savedInstanceState.getInt(STATE_CURRENT_INDEX, -1) : -1;
        if (savedInstanceState != null) {
            lastBuiltVoiceId = savedInstanceState.getString(STATE_LAST_VOICE_ID);
        }
        bindViews();
        wireActions();
        registerAdaptReceiver();
        restoreInitialPhase(savedIndex);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_CURRENT_INDEX, currentIndex);
        if (lastBuiltVoiceId != null) {
            outState.putString(STATE_LAST_VOICE_ID, lastBuiltVoiceId);
        }
    }

    private void registerAdaptReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(VoiceAdaptService.ACTION_ADAPT_PROGRESS);
        filter.addAction(VoiceAdaptService.ACTION_ADAPT_DONE);
        filter.addAction(VoiceAdaptService.ACTION_ADAPT_ERROR);
        LocalBroadcastManager.getInstance(this).registerReceiver(adaptReceiver, filter);
    }

    private void bindViews() {
        introCard = findViewById(R.id.vs_intro_card);
        roomCheckCard = findViewById(R.id.vs_room_check_card);
        recorderContainer = findViewById(R.id.vs_recorder_container);
        doneCard = findViewById(R.id.vs_done_card);

        consentCheckbox = findViewById(R.id.vs_consent_checkbox);
        btnStartCheck = findViewById(R.id.vs_btn_start_check);
        roomStatusText = findViewById(R.id.vs_room_status_text);
        roomProgress = findViewById(R.id.vs_room_progress);
        roomLevel = findViewById(R.id.vs_room_level);
        btnRetryRoom = findViewById(R.id.vs_btn_retry_room);

        progressText = findViewById(R.id.vs_progress_text);
        sentenceBadge = findViewById(R.id.vs_sentence_badge);
        sessionProgress = findViewById(R.id.vs_session_progress);
        promptText = findViewById(R.id.vs_prompt_text);
        liveLevel = findViewById(R.id.vs_live_level);
        gateStatus = findViewById(R.id.vs_gate_status);
        btnRecord = findViewById(R.id.vs_btn_record);
        btnListen = findViewById(R.id.vs_btn_listen);
        btnPrev = findViewById(R.id.vs_btn_prev);
        btnNext = findViewById(R.id.vs_btn_next);

        doneSummary = findViewById(R.id.vs_done_summary);
        inputVoiceName = findViewById(R.id.vs_input_voice_name);
        genderGroup = findViewById(R.id.vs_gender_group);
        buildProgress = findViewById(R.id.vs_build_progress);
        buildStatus = findViewById(R.id.vs_build_status);
        btnBuildVoice = findViewById(R.id.vs_btn_build_voice);
        btnTestBuiltVoice = findViewById(R.id.vs_btn_test_built_voice);
        btnUseBuiltVoice = findViewById(R.id.vs_btn_use_built_voice);
    }

    private void wireActions() {
        consentCheckbox.setChecked(VoiceStudioStorage.isConsentAccepted(this));
        btnStartCheck.setEnabled(consentCheckbox.isChecked());
        consentCheckbox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            VoiceStudioStorage.setConsentAccepted(this, isChecked);
            btnStartCheck.setEnabled(isChecked);
        });

        btnStartCheck.setOnClickListener(v -> startCheckWithPermission());
        btnRetryRoom.setOnClickListener(v -> startCheckWithPermission());

        btnRecord.setOnClickListener(v -> {
            if (isPreparingCapture || recorder.isCapturing()) {
                cancelOrStopSentenceCapture();
            } else {
                startSentenceCapture();
            }
        });

        btnListen.setOnClickListener(v -> togglePlayback());
        btnPrev.setOnClickListener(v -> movePrompt(-1));
        btnNext.setOnClickListener(v -> movePrompt(1));

        findViewById(R.id.vs_btn_recheck_room).setOnClickListener(v -> {
            stopActiveAudio();
            startCheckWithPermission();
        });
        findViewById(R.id.vs_btn_reset_all).setOnClickListener(v -> confirmDeleteAll());
        findViewById(R.id.vs_btn_done_delete).setOnClickListener(v -> confirmDeleteAll());
        findViewById(R.id.vs_btn_review).setOnClickListener(v -> {
            currentIndex = 0;
            showPhase(Phase.RECORDER);
            bindCurrentPrompt(getString(R.string.vs_status_ready));
        });

        btnBuildVoice.setOnClickListener(v -> startOnDeviceBuild());
        btnTestBuiltVoice.setOnClickListener(v -> playBuiltVoiceSample());
        btnUseBuiltVoice.setOnClickListener(v -> {
            if (lastBuiltVoiceId != null) {
                VoiceSelectorHelper.saveDefaultVoice(this, true, lastBuiltVoiceId);
                UiToastHelper.show(this, R.string.voice_set_default_toast, Toast.LENGTH_SHORT);
            }
        });
    }

    private void startOnDeviceBuild() {
        String rawName = inputVoiceName.getText() != null ? inputVoiceName.getText().toString() : "MyVoice";
        String voiceId = VoiceAdaptRunner.sanitizeVoiceId(rawName);
        if (inputVoiceName.getText() == null || !voiceId.equals(rawName.trim())) {
            inputVoiceName.setText(voiceId);
        }
        String gender = (genderGroup.getCheckedRadioButtonId() == R.id.vs_radio_female) ? "female" : "male";

        btnBuildVoice.setEnabled(false);
        btnTestBuiltVoice.setVisibility(View.GONE);
        btnUseBuiltVoice.setVisibility(View.GONE);
        buildProgress.setVisibility(View.VISIBLE);
        buildProgress.setProgress(0);
        buildStatus.setVisibility(View.VISIBLE);
        buildStatus.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
        buildStatus.setText(R.string.vs_notif_building);

        VoiceAdaptService.startAdapt(this, voiceId, gender);
    }

    private void playBuiltVoiceSample() {
        if (lastBuiltVoiceId == null) return;
        btnTestBuiltVoice.setEnabled(false);
        final String targetId = lastBuiltVoiceId;
        storageExecutor.execute(() -> {
            TTSEngine eng = null;
            AudioTrack track = null;
            try {
                List<String> paths = VoiceCatalog.buildDynamicResourcePaths(this);
                eng = new TTSEngine("", Config.getDir(this).getAbsolutePath(), paths, "", CoreLogger.instance);
                SynthesisParameters sp = new SynthesisParameters();
                sp.setVoiceProfile(targetId);

                final int minBuf = AudioTrack.getMinBufferSize(
                        24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                final AudioTrack at = new AudioTrack(
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        new AudioFormat.Builder()
                                .setSampleRate(24000)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .build(),
                        Math.max(minBuf, 4096),
                        AudioTrack.MODE_STREAM,
                        AudioManager.AUDIO_SESSION_ID_GENERATE);
                track = at;
                at.play();

                String sample = FasihPrepHelper.pausalEnding(FasihPrepHelper.markWasl(
                        "السَّلَامُ عَلَيْكُمْ، هَذَا هُوَ صَوْتِي الْجَدِيدُ فِي تَطْبِيقِ فَصِيحْ."));
                eng.speak(sample, sp, new TTSClient() {
                    @Override
                    public boolean playSpeech(short[] samples) {
                        if (samples != null && samples.length > 0) {
                            at.write(samples, 0, samples.length);
                        }
                        return !isDestroyed() && !isFinishing();
                    }

                    @Override
                    public boolean setSampleRate(int sampleRate) {
                        return true;
                    }
                });
            } catch (Throwable t) {
                UiToastHelper.show(this, R.string.err_speech_start_failed, Toast.LENGTH_SHORT);
            } finally {
                if (track != null) {
                    try {
                        track.stop();
                        track.release();
                    } catch (Throwable ignored) {
                    }
                }
                if (eng != null) {
                    try {
                        eng.shutdown();
                    } catch (Throwable ignored) {
                    }
                }
                mainHandler.post(() -> btnTestBuiltVoice.setEnabled(true));
            }
        });
    }

    private String mapAdaptStageMessage(String stage, int pct) {
        if ("preparing_assets".equals(stage) || "loading_base_voice".equals(stage)) {
            return getString(R.string.vs_stage_prepare, pct);
        }
        if ("extracting_labels".equals(stage)) {
            return getString(R.string.vs_stage_labels, pct);
        }
        if ("aligning".equals(stage)) {
            return getString(R.string.vs_stage_align, pct);
        }
        if ("adapting_cmllr".equals(stage) || "adapting_map".equals(stage)) {
            return getString(R.string.vs_stage_adapt, pct);
        }
        if ("writing_voice".equals(stage) || "verifying_voice".equals(stage)) {
            return getString(R.string.vs_stage_verify, pct);
        }
        return getString(R.string.vs_notif_building_pct, pct);
    }

    private void restoreInitialPhase(int savedIndex) {
        int completed = VoiceStudioStorage.countCompleted(this, prompts);
        if (completed >= prompts.size()) {
            showDonePhase();
        } else if (VoiceStudioStorage.isConsentAccepted(this) && !Double.isNaN(baselineNoiseDbfs)
                && hasMicPermission()) {
            currentIndex = (savedIndex >= 0 && savedIndex < prompts.size())
                    ? savedIndex
                    : VoiceStudioStorage.findFirstUnrecordedIndex(this, prompts);
            showPhase(Phase.RECORDER);
            bindCurrentPrompt(getString(R.string.vs_status_ready));
        } else {
            showPhase(Phase.INTRO);
        }
    }

    private void showPhase(Phase phase) {
        introCard.setVisibility(phase == Phase.INTRO ? View.VISIBLE : View.GONE);
        roomCheckCard.setVisibility(phase == Phase.ROOM_CHECK ? View.VISIBLE : View.GONE);
        recorderContainer.setVisibility(phase == Phase.RECORDER ? View.VISIBLE : View.GONE);
        doneCard.setVisibility(phase == Phase.DONE ? View.VISIBLE : View.GONE);
    }

    private boolean hasMicPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void startCheckWithPermission() {
        if (!VoiceStudioStorage.hasEnoughFreeSpace(this)) {
            UiToastHelper.show(this, R.string.vs_err_low_storage, Toast.LENGTH_LONG);
            return;
        }
        if (!hasMicPermission()) {
            pendingRoomCheckAfterPermission = true;
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
            return;
        }
        beginRoomCheck();
    }

    private void beginRoomCheck() {
        stopActiveAudio();
        showPhase(Phase.ROOM_CHECK);
        btnRetryRoom.setVisibility(View.GONE);
        roomProgress.setProgress(0);
        roomLevel.setProgress(0);
        roomStatusText.setText(R.string.vs_room_check_instructions);
        roomStatusText.announceForAccessibility(getString(R.string.vs_room_check_instructions));

        scheduleAfterPreroll(() -> recorder.startCapture(ROOM_CHECK_DURATION_MS,
                new VoiceRecorderController.CaptureListener() {
                    @Override
                    public void onLevelChanged(float normalizedLevel, long elapsedMs) {
                        int pct = (int) Math.min(100L, (elapsedMs * 100L) / ROOM_CHECK_DURATION_MS);
                        roomProgress.setProgress(pct);
                        roomLevel.setProgress(Math.round(normalizedLevel * 100f));
                    }

                    @Override
                    public void onCaptureComplete(short[] samples, boolean reachedMaxDuration) {
                        roomProgress.setProgress(100);
                        VoiceQualityGate.RoomCheckResult res = VoiceQualityGate.evaluateRoomNoise(samples);
                        if (res.passed) {
                            baselineNoiseDbfs = res.medianNoiseDbfs;
                            VoiceStudioStorage.setBaselineNoiseDbfs(VoiceStudioActivity.this, baselineNoiseDbfs);
                            currentIndex = VoiceStudioStorage.findFirstUnrecordedIndex(VoiceStudioActivity.this, prompts);
                            showPhase(Phase.RECORDER);
                            bindCurrentPrompt(getString(R.string.vs_room_passed));
                            gateStatus.announceForAccessibility(getString(R.string.vs_room_passed));
                        } else {
                            int msgRes = res.reason == VoiceQualityGate.FailureReason.MIC_DEAD
                                    ? R.string.vs_fail_mic_dead
                                    : R.string.vs_room_too_noisy;
                            roomStatusText.setText(msgRes);
                            roomStatusText.announceForAccessibility(getString(msgRes));
                            btnRetryRoom.setVisibility(View.VISIBLE);
                        }
                    }

                    @Override
                    public void onCaptureError(String detail) {
                        roomStatusText.setText(R.string.vs_err_recorder_init);
                        btnRetryRoom.setVisibility(View.VISIBLE);
                    }
                }));
    }

    private void startSentenceCapture() {
        if (!hasMicPermission()) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
            return;
        }
        if (!VoiceStudioStorage.hasEnoughFreeSpace(this)) {
            setGateStatus(getString(R.string.vs_err_low_storage), true);
            return;
        }
        recorder.stopPlayback();
        isPlayingTake = false;
        updateListenButton();

        isPreparingCapture = true;
        updateRecordButtonVisual(true);
        setNavigationEnabled(false);
        liveLevel.setProgress(0);
        setGateStatus(getString(R.string.vs_status_preparing), false);
        btnRecord.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);

        scheduleAfterPreroll(() -> {
            isPreparingCapture = false;
            setGateStatus(getString(R.string.vs_status_recording), false);
            recorder.startCapture(VoiceQualityGate.MAX_SENTENCE_MS,
                    new VoiceRecorderController.CaptureListener() {
                        @Override
                        public void onLevelChanged(float normalizedLevel, long elapsedMs) {
                            liveLevel.setProgress(Math.round(normalizedLevel * 100f));
                        }

                        @Override
                        public void onCaptureComplete(short[] samples, boolean reachedMaxDuration) {
                            liveLevel.setProgress(0);
                            if (reachedMaxDuration) {
                                onTakeRejected(VoiceQualityGate.FailureReason.TOO_LONG);
                                return;
                            }
                            processCapturedSentence(samples);
                        }

                        @Override
                        public void onCaptureError(String detail) {
                            liveLevel.setProgress(0);
                            updateRecordButtonVisual(false);
                            setNavigationEnabled(true);
                            setGateStatus(getString(R.string.vs_err_recorder_init), true);
                        }
                    });
        });
    }

    private void cancelOrStopSentenceCapture() {
        if (isPreparingCapture) {
            cancelPendingPreroll();
            isPreparingCapture = false;
            updateRecordButtonVisual(false);
            setNavigationEnabled(true);
            setGateStatus(getString(R.string.vs_status_ready), false);
            return;
        }
        recorder.stopCapture();
        btnRecord.setEnabled(false);
        setGateStatus(getString(R.string.vs_status_checking), false);
    }

    private void processCapturedSentence(final short[] rawSamples) {
        final VoiceStudioPrompt prompt = prompts.get(currentIndex);
        storageExecutor.execute(() -> {
            VoiceQualityGate.TakeResult result = VoiceQualityGate.evaluateTake(rawSamples, baselineNoiseDbfs);
            if (!result.passed) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    onTakeRejected(result.reason);
                });
                return;
            }
            short[] trimmed = VoiceQualityGate.trimSilence(rawSamples);
            try {
                VoiceStudioStorage.saveTake(VoiceStudioActivity.this, prompt, trimmed, prompts);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    onTakeAccepted();
                });
            } catch (IOException e) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    updateRecordButtonVisual(false);
                    setNavigationEnabled(true);
                    setGateStatus(getString(R.string.vs_err_save_failed), true);
                });
            }
        });
    }

    private void onTakeRejected(VoiceQualityGate.FailureReason reason) {
        updateRecordButtonVisual(false);
        setNavigationEnabled(true);
        int msgRes;
        switch (reason) {
            case TOO_SHORT:
                msgRes = R.string.vs_fail_too_short;
                break;
            case TOO_LONG:
                msgRes = R.string.vs_fail_too_long;
                break;
            case CLIPPING:
                msgRes = R.string.vs_fail_clipping;
                break;
            case TOO_QUIET:
                msgRes = R.string.vs_fail_too_quiet;
                break;
            case TOO_LOUD:
                msgRes = R.string.vs_fail_too_loud;
                break;
            case ENVIRONMENT_CHANGED:
                msgRes = R.string.vs_fail_env_changed;
                break;
            case MIC_DEAD:
                msgRes = R.string.vs_fail_mic_dead;
                break;
            case NOISY_BACKGROUND:
            default:
                msgRes = R.string.vs_fail_noisy;
                break;
        }
        String msg = getString(msgRes);
        setGateStatus(msg, true);
        gateStatus.announceForAccessibility(msg);
    }

    private void onTakeAccepted() {
        updateRecordButtonVisual(false);
        setNavigationEnabled(true);
        int completed = VoiceStudioStorage.countCompleted(this, prompts);
        if (completed >= prompts.size()) {
            showDonePhase();
            return;
        }
        int nextMissing = findNextUnrecordedAfter(currentIndex);
        if (nextMissing >= 0 && nextMissing != currentIndex) {
            currentIndex = nextMissing;
            bindCurrentPrompt(getString(R.string.vs_pass_next_prompt));
            gateStatus.announceForAccessibility(getString(R.string.vs_pass_next_prompt));
        } else {
            bindCurrentPrompt(getString(R.string.vs_pass_saved));
            gateStatus.announceForAccessibility(getString(R.string.vs_pass_saved));
        }
    }

    private int findNextUnrecordedAfter(int fromIndex) {
        for (int i = fromIndex + 1; i < prompts.size(); i++) {
            if (!VoiceStudioStorage.hasRecording(this, prompts.get(i).id)) {
                return i;
            }
        }
        for (int i = 0; i < fromIndex; i++) {
            if (!VoiceStudioStorage.hasRecording(this, prompts.get(i).id)) {
                return i;
            }
        }
        return -1;
    }

    private void bindCurrentPrompt(String statusMessage) {
        VoiceStudioPrompt prompt = prompts.get(currentIndex);
        int completed = VoiceStudioStorage.countCompleted(this, prompts);
        boolean recorded = VoiceStudioStorage.hasRecording(this, prompt.id);

        progressText.setText(getString(R.string.vs_progress_format, currentIndex + 1, prompts.size()));
        sessionProgress.setMax(prompts.size());
        sessionProgress.setProgress(completed);

        sentenceBadge.setText(recorded ? R.string.vs_badge_recorded : R.string.vs_badge_pending);
        sentenceBadge.setTextColor(ContextCompat.getColor(
                this, recorded ? R.color.primary : R.color.on_surface_variant));
        promptText.setText(prompt.text);
        setGateStatus(statusMessage, false);

        btnPrev.setEnabled(currentIndex > 0);
        btnNext.setEnabled(currentIndex < prompts.size() - 1);
        updateListenButton();
        updateRecordButtonVisual(false);
    }

    private void movePrompt(int delta) {
        int target = currentIndex + delta;
        if (target < 0 || target >= prompts.size()) {
            return;
        }
        recorder.stopPlayback();
        isPlayingTake = false;
        currentIndex = target;
        bindCurrentPrompt(getString(R.string.vs_status_ready));
    }

    private void togglePlayback() {
        if (isPlayingTake) {
            recorder.stopPlayback();
            isPlayingTake = false;
            updateListenButton();
            return;
        }
        File wav = VoiceStudioStorage.getWavFile(this, prompts.get(currentIndex).id);
        if (!wav.isFile()) {
            return;
        }
        recorder.startPlayback(wav, new VoiceRecorderController.PlaybackListener() {
            @Override
            public void onPlaybackStarted() {
                isPlayingTake = true;
                updateListenButton();
            }

            @Override
            public void onPlaybackFinished() {
                isPlayingTake = false;
                updateListenButton();
            }
        });
    }

    private void showDonePhase() {
        showPhase(Phase.DONE);
        double totalSeconds = VoiceStudioStorage.getTotalDurationSeconds(this, prompts);
        String summary = getString(
                R.string.vs_done_summary_format,
                prompts.size(),
                String.format(Locale.getDefault(), "%.1f", totalSeconds),
                VoiceStudioStorage.getRootDir(this).getAbsolutePath());
        doneSummary.setText(summary);
        doneSummary.announceForAccessibility(getString(R.string.vs_done_title));
        syncBuildUiState();
    }

    private void syncBuildUiState() {
        if (VoiceAdaptService.isAdaptRunning()) {
            btnBuildVoice.setEnabled(false);
            btnTestBuiltVoice.setVisibility(View.GONE);
            btnUseBuiltVoice.setVisibility(View.GONE);
            buildProgress.setVisibility(View.VISIBLE);
            buildProgress.setProgress(VoiceAdaptService.getLastProgress());
            buildStatus.setVisibility(View.VISIBLE);
            buildStatus.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
            buildStatus.setText(mapAdaptStageMessage(
                    VoiceAdaptService.getLastStage(), VoiceAdaptService.getLastProgress()));
            return;
        }
        String candidateId = lastBuiltVoiceId != null ? lastBuiltVoiceId : VoiceAdaptService.getLastVoiceId();
        File dataDir = VoiceCatalog.getDataDir(this);
        if (candidateId != null && dataDir != null
                && VoiceCatalog.isVoiceFolderValid(new File(dataDir, "voices/Arabic/" + candidateId))) {
            lastBuiltVoiceId = candidateId;
            btnBuildVoice.setEnabled(true);
            buildProgress.setVisibility(View.VISIBLE);
            buildProgress.setProgress(100);
            btnTestBuiltVoice.setVisibility(View.VISIBLE);
            btnUseBuiltVoice.setVisibility(View.VISIBLE);
            if (VoiceAdaptService.getLastVoiceId() != null
                    && candidateId.equals(VoiceAdaptService.getLastVoiceId())) {
                buildStatus.setVisibility(View.VISIBLE);
                buildStatus.setTextColor(ContextCompat.getColor(this, R.color.primary));
                buildStatus.setText(getString(
                        R.string.vs_build_success_format,
                        candidateId,
                        VoiceAdaptService.getLastAccepted(),
                        Math.round(VoiceAdaptService.getLastF0Hz())));
            }
            return;
        }
        String err = VoiceAdaptService.getLastError();
        if (err != null) {
            btnBuildVoice.setEnabled(true);
            buildProgress.setVisibility(View.GONE);
            buildStatus.setVisibility(View.VISIBLE);
            buildStatus.setTextColor(ContextCompat.getColor(this, R.color.stop_button_bg));
            buildStatus.setText("DEVICE_TOO_HOT".equals(err)
                    ? getString(R.string.vs_build_err_hot)
                    : getString(R.string.vs_build_err_generic, err));
        }
    }

    private void confirmDeleteAll() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.vs_delete_dialog_title)
                .setMessage(R.string.vs_delete_dialog_msg)
                .setPositiveButton(R.string.dict_delete, (dialog, which) -> {
                    stopActiveAudio();
                    VoiceStudioStorage.deleteAll(this);
                    VoiceAdaptService.clearLastStatus();
                    baselineNoiseDbfs = Double.NaN;
                    currentIndex = 0;
                    lastBuiltVoiceId = null;
                    btnTestBuiltVoice.setVisibility(View.GONE);
                    btnUseBuiltVoice.setVisibility(View.GONE);
                    buildProgress.setVisibility(View.GONE);
                    buildStatus.setVisibility(View.GONE);
                    showPhase(Phase.INTRO);
                    UiToastHelper.show(this, R.string.vs_deleted_toast, Toast.LENGTH_SHORT);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void scheduleAfterPreroll(Runnable action) {
        cancelPendingPreroll();
        AccessibilityManager am = (AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
        boolean talkbackActive = am != null && am.isTouchExplorationEnabled();
        long delayMs = talkbackActive ? PREROLL_TALKBACK_MS : PREROLL_NORMAL_MS;
        pendingCaptureRunnable = action;
        mainHandler.postDelayed(action, delayMs);
    }

    private void cancelPendingPreroll() {
        if (pendingCaptureRunnable != null) {
            mainHandler.removeCallbacks(pendingCaptureRunnable);
            pendingCaptureRunnable = null;
        }
    }

    private void setNavigationEnabled(boolean enabled) {
        btnPrev.setEnabled(enabled && currentIndex > 0);
        btnNext.setEnabled(enabled && currentIndex < prompts.size() - 1);
        btnListen.setEnabled(enabled && VoiceStudioStorage.hasRecording(this, prompts.get(currentIndex).id));
        findViewById(R.id.vs_btn_recheck_room).setEnabled(enabled);
        findViewById(R.id.vs_btn_reset_all).setEnabled(enabled);
    }

    private void updateListenButton() {
        boolean hasFile = VoiceStudioStorage.hasRecording(this, prompts.get(currentIndex).id);
        btnListen.setEnabled(hasFile && !recorder.isCapturing() && !isPreparingCapture);
        btnListen.setText(isPlayingTake ? R.string.stop : R.string.vs_btn_listen_take);
        btnListen.setIconResource(isPlayingTake ? R.drawable.ic_stop : R.drawable.ic_play);
    }

    private void updateRecordButtonVisual(boolean recording) {
        btnRecord.setEnabled(true);
        btnRecord.setText(recording ? R.string.vs_btn_record_stop : R.string.vs_btn_record_start);
        int bg = ContextCompat.getColor(this, recording ? R.color.stop_button_bg : R.color.primary);
        int fg = ContextCompat.getColor(this, recording ? R.color.stop_button_on : R.color.on_primary);
        btnRecord.setBackgroundTintList(ColorStateList.valueOf(bg));
        btnRecord.setTextColor(fg);
    }

    private void setGateStatus(String message, boolean isError) {
        gateStatus.setText(message);
        gateStatus.setTextColor(ContextCompat.getColor(
                this, isError ? R.color.stop_button_bg : R.color.on_surface));
    }

    private void stopActiveAudio() {
        cancelPendingPreroll();
        isPreparingCapture = false;
        isPlayingTake = false;
        recorder.stopCapture();
        recorder.stopPlayback();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (isPreparingCapture || recorder.isCapturing() || isPlayingTake) {
            stopActiveAudio();
            if (recorderContainer.getVisibility() == View.VISIBLE) {
                updateRecordButtonVisual(false);
                setNavigationEnabled(true);
                setGateStatus(getString(R.string.vs_status_ready), false);
            } else if (roomCheckCard.getVisibility() == View.VISIBLE) {
                btnRetryRoom.setVisibility(View.VISIBLE);
            }
        }
    }

    @Override
    protected void onDestroy() {
        try {
            LocalBroadcastManager.getInstance(this).unregisterReceiver(adaptReceiver);
        } catch (Throwable ignored) {
        }
        stopActiveAudio();
        recorder.release();
        storageExecutor.shutdownNow();
        super.onDestroy();
    }
}
