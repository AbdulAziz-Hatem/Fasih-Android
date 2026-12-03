package org.pbt.fasih;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import com.google.android.material.appbar.MaterialToolbar;
import androidx.appcompat.app.AppCompatActivity;
import java.util.ArrayList;
import java.util.List;

public class VoicesListActivity extends AppCompatActivity implements VoiceManagerHelper.SampleStateListener, VoiceDownloadService.Listener {
    public static final String EXTRA_LANG_ID = "extra_lang_id";
    private static final String STATE_FILTER_MODE = "state_filter_mode";

    private VoiceAdapter adapter;
    private final List<VoiceCatalogData.VoiceSpec> allVoices = new ArrayList<>();
    private volatile boolean destroyed = false;
    private TextView emptyFilterView;
    private TextView filterButton;
    private int filterMode = VoiceListHelper.FILTER_ALL;
    private String langId;
    private VoiceCatalogData.LanguageSpec languageSpec;
    private ListView listView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private VoiceManagerHelper.VoiceSampleController sampleController;
    private final List<VoiceCatalogData.VoiceSpec> voices = new ArrayList<>();

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_voices_list);

        if (savedInstanceState != null) {
            int savedFilter = savedInstanceState.getInt(STATE_FILTER_MODE, VoiceListHelper.FILTER_ALL);
            if (savedFilter >= VoiceListHelper.FILTER_ALL && savedFilter <= VoiceListHelper.FILTER_PREMIUM) {
                this.filterMode = savedFilter;
            }
        }

        Intent intent = getIntent();
        this.langId = intent != null ? intent.getStringExtra(EXTRA_LANG_ID) : null;
        if (TextUtils.isEmpty(this.langId)) {
            this.langId = "Arabic";
        }

        MaterialToolbar toolbar = (MaterialToolbar) findViewById(R.id.vm_toolbar);
        if (toolbar != null) {
            String langTitle = VoiceCatalog.getLocalizedLanguageName(this, this.langId);
            toolbar.setTitle(langTitle);
            setSupportActionBar(toolbar);
            toolbar.setNavigationOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    finish();
                }
            });
            PlayButtonHelper.forceToolbarWhiteTitle(toolbar);
        }

        this.filterButton = (TextView) findViewById(R.id.vm_filter_btn);
        if (this.filterButton != null) {
            this.filterButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showFilterDialog();
                }
            });
        }
        this.emptyFilterView = (TextView) findViewById(R.id.vm_filter_empty);

        this.sampleController = new VoiceManagerHelper.VoiceSampleController(this, this);
        this.listView = (ListView) findViewById(R.id.vm_list);
        this.adapter = new VoiceAdapter();
        if (this.listView != null) {
            this.listView.setAdapter(this.adapter);
        }
        updateFilterButtonLabel();
        loadLanguageAndVoices();
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (outState != null) {
            outState.putInt(STATE_FILTER_MODE, this.filterMode);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        VoiceDownloadService.addListener(this);
        loadLanguageAndVoices();
        CatalogAutoRefreshHelper.refreshOnResume(this, new Runnable() {
            @Override
            public void run() {
                if (!VoicesListActivity.this.destroyed && !isFinishing() && !isDestroyed()) {
                    loadLanguageAndVoices();
                }
            }
        });
    }

    @Override
    public void onPause() {
        VoiceDownloadService.removeListener(this);
        if (this.sampleController != null) {
            this.sampleController.stop();
        }
        super.onPause();
    }

    @Override
    public void onDestroy() {
        this.destroyed = true;
        this.mainHandler.removeCallbacksAndMessages(null);
        VoiceDownloadService.removeListener(this);
        if (this.sampleController != null) {
            this.sampleController.release();
        }
        super.onDestroy();
    }

    @Override
    public void onSampleStateChanged(String voiceId, boolean playing) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            final String vId = voiceId;
            final boolean p = playing;
            this.mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    onSampleStateChanged(vId, p);
                }
            });
            return;
        }
        if (!this.destroyed && !isFinishing() && !isDestroyed() && this.adapter != null) {
            this.adapter.notifyDataSetChanged();
        }
    }

    @Override
    public void onDownloadStateChanged(final VoiceDownloadService.TaskInfo task) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            this.mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    onDownloadStateChanged(task);
                }
            });
            return;
        }
        if (this.destroyed || isFinishing() || isDestroyed() || task == null) {
            return;
        }
        if (task.finished || task.cancelledFlag) {
            loadLanguageAndVoices();
            return;
        }
        updateVisibleRowForTask(task);
    }

    private void updateVisibleRowForTask(VoiceDownloadService.TaskInfo task) {
        if (this.listView == null || task == null || task.voiceId == null) {
            return;
        }
        int childCount = this.listView.getChildCount();
        for (int i = 0; i < childCount; i++) {
            View child = this.listView.getChildAt(i);
            Object tag = child.getTag();
            if (tag instanceof String && task.voiceId.equalsIgnoreCase((String) tag)) {
                VoiceCatalogData.VoiceSpec matched = findVoiceInList(task.voiceId);
                if (matched != null && this.adapter != null) {
                    this.adapter.bindRow(child, matched);
                }
                return;
            }
        }
    }

    private VoiceCatalogData.VoiceSpec findVoiceInList(String voiceId) {
        if (voiceId == null) {
            return null;
        }
        for (int i = 0; i < this.voices.size(); i++) {
            VoiceCatalogData.VoiceSpec vs = this.voices.get(i);
            if (vs != null && voiceId.equalsIgnoreCase(vs.id)) {
                return vs;
            }
        }
        return null;
    }

    private void updateFilterButtonLabel() {
        if (this.filterButton == null) {
            return;
        }
        String currentLabel = getString(VoiceListHelper.getFilterLabelRes(this.filterMode));
        String fullLabel = getString(R.string.voice_filter_button_format, currentLabel);
        this.filterButton.setText(fullLabel);
        this.filterButton.setContentDescription(fullLabel);
    }

    private void showFilterDialog() {
        if (this.destroyed || isFinishing() || isDestroyed()) {
            return;
        }
        final List<CharSequence> optLabels = new ArrayList<>();
        final List<Integer> optModes = new ArrayList<>();
        optLabels.add(getString(R.string.voice_filter_all));
        optModes.add(VoiceListHelper.FILTER_ALL);
        optLabels.add(getString(R.string.voice_filter_downloaded));
        optModes.add(VoiceListHelper.FILTER_DOWNLOADED);
        optLabels.add(getString(R.string.voice_filter_not_downloaded));
        optModes.add(VoiceListHelper.FILTER_NOT_DOWNLOADED);
        optLabels.add(getString(R.string.voice_filter_female));
        optModes.add(VoiceListHelper.FILTER_FEMALE);
        optLabels.add(getString(R.string.voice_filter_male));
        optModes.add(VoiceListHelper.FILTER_MALE);
        if (VoiceListHelper.hasCompactAndPremiumQualities(this, this.allVoices)) {
            optLabels.add(getString(R.string.voice_filter_compact));
            optModes.add(VoiceListHelper.FILTER_COMPACT);
            optLabels.add(getString(R.string.voice_filter_premium));
            optModes.add(VoiceListHelper.FILTER_PREMIUM);
        }
        int checkedIdx = 0;
        for (int i = 0; i < optModes.size(); i++) {
            if (optModes.get(i) == this.filterMode) {
                checkedIdx = i;
                break;
            }
        }
        CharSequence[] options = optLabels.toArray(new CharSequence[0]);
        new AlertDialog.Builder(this)
                .setTitle(R.string.voice_filter_label)
                .setSingleChoiceItems(options, checkedIdx, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which >= 0 && which < optModes.size()) {
                            VoicesListActivity.this.filterMode = optModes.get(which);
                            dialog.dismiss();
                            applyActiveFilter();
                        }
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void applyActiveFilter() {
        this.voices.clear();
        for (int i = 0; i < this.allVoices.size(); i++) {
            VoiceCatalogData.VoiceSpec v = this.allVoices.get(i);
            if (VoiceListHelper.matchesFilter(this, v, this.filterMode)) {
                this.voices.add(v);
            }
        }
        updateFilterButtonLabel();
        boolean isEmpty = this.voices.isEmpty();
        if (this.emptyFilterView != null) {
            this.emptyFilterView.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        }
        if (this.listView != null) {
            this.listView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        }
        if (this.adapter != null) {
            this.adapter.notifyDataSetChanged();
        }
    }

    private void loadLanguageAndVoices() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            this.mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    loadLanguageAndVoices();
                }
            });
            return;
        }
        if (this.destroyed || isFinishing() || isDestroyed()) {
            return;
        }
        this.languageSpec = VoiceCatalog.findLanguage(this, this.langId);
        this.allVoices.clear();
        if (this.languageSpec != null && this.languageSpec.voices != null) {
            this.allVoices.addAll(this.languageSpec.voices);
        }
        if ("Arabic".equalsIgnoreCase(this.langId)) {
            VoiceVersionHelper.appendInstalledOrphanArabicVoices(this, this.allVoices);
        }
        VoiceListHelper.sortInstalledVoicesFirst(this, this.allVoices);
        if ((this.filterMode == VoiceListHelper.FILTER_COMPACT || this.filterMode == VoiceListHelper.FILTER_PREMIUM)
                && !VoiceListHelper.hasCompactAndPremiumQualities(this, this.allVoices)) {
            this.filterMode = VoiceListHelper.FILTER_ALL;
        }
        MaterialToolbar toolbar = (MaterialToolbar) findViewById(R.id.vm_toolbar);
        if (toolbar != null) {
            toolbar.setTitle(VoiceCatalog.getLocalizedLanguageName(this, this.langId));
            PlayButtonHelper.forceToolbarWhiteTitle(toolbar);
        }
        applyActiveFilter();
    }

    void onVoiceDeleted() {
        loadLanguageAndVoices();
    }

    public void refreshAfterSelectionChange() {
        if (this.destroyed || isFinishing() || isDestroyed()) {
            return;
        }
        if (this.adapter != null) {
            this.adapter.notifyDataSetChanged();
        }
    }

    public void startVoiceDownloadFromHelper(VoiceCatalogData.VoiceSpec voice, boolean isUpdate) {
        startVoiceDownload(voice, isUpdate);
    }

    public VoiceManagerHelper.VoiceSampleController getSampleControllerForHelper() {
        return this.sampleController;
    }

    public VoiceCatalogData.LanguageSpec getLanguageSpecForHelper() {
        return this.languageSpec;
    }

    public void confirmDeleteVoiceFromHelper(VoiceCatalogData.VoiceSpec voice, String displayName) {
        confirmDeleteVoice(voice, displayName);
    }

    private boolean canHaveSample(VoiceCatalogData.VoiceSpec voice, boolean installed) {
        if (voice == null) {
            return false;
        }
        if (voice.hasSample && !TextUtils.isEmpty(voice.sampleUrl)) {
            return true;
        }
        return installed;
    }

    private void startVoiceDownload(VoiceCatalogData.VoiceSpec voice, boolean isUpdate) {
        if (voice == null) {
            return;
        }
        if (this.sampleController != null) {
            this.sampleController.stop();
        }
        VoiceDownloadService.TaskInfo active = VoiceDownloadService.getActiveTask(voice.id);
        if (active != null) {
            Intent i = new Intent(this, VoiceDownloadActivity.class);
            i.putExtra(VoiceDownloadActivity.EXTRA_LANG_ID, this.langId);
            i.putExtra(VoiceDownloadActivity.EXTRA_VOICE_ID, voice.id);
            i.putExtra(VoiceDownloadActivity.EXTRA_IS_UPDATE, active.isUpdate);
            startActivity(i);
            return;
        }
        if (!VoiceCatalog.isNetworkAvailable(this)) {
            Toast.makeText(this, R.string.voice_internet_required, Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(this, VoiceDownloadActivity.class);
        i.putExtra(VoiceDownloadActivity.EXTRA_LANG_ID, this.langId);
        i.putExtra(VoiceDownloadActivity.EXTRA_VOICE_ID, voice.id);
        i.putExtra(VoiceDownloadActivity.EXTRA_IS_UPDATE, isUpdate);
        startActivity(i);
    }

    private void confirmDeleteVoice(final VoiceCatalogData.VoiceSpec voice, String displayName) {
        if (voice == null || this.languageSpec == null) {
            return;
        }
        if (this.languageSpec != null && this.languageSpec.isArabic) {
            List<?> installedAr = VoiceCatalog.getInstalledArabicVoices(this);
            if (installedAr != null && installedAr.size() <= 1) {
                new AlertDialog.Builder(this)
                        .setMessage(R.string.voice_delete_last_arabic_error)
                        .setPositiveButton(R.string.ok, null)
                        .show();
                return;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.voice_delete_dialog_title)
                .setMessage(getString(R.string.voice_delete_dialog_msg, displayName))
                .setPositiveButton(R.string.voice_action_delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int res = VoiceManagerHelper.deleteVoice(VoicesListActivity.this, VoicesListActivity.this.languageSpec, voice);
                        if (res == 1) {
                            new AlertDialog.Builder(VoicesListActivity.this)
                                    .setMessage(R.string.voice_delete_last_arabic_error)
                                    .setPositiveButton(R.string.ok, null)
                                    .show();
                        } else if (res == 0) {
                            Toast.makeText(VoicesListActivity.this, R.string.voice_deleted_toast, Toast.LENGTH_SHORT).show();
                            onVoiceDeleted();
                        }
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private class VoiceAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return VoicesListActivity.this.voices.size();
        }

        @Override
        public Object getItem(int position) {
            return VoicesListActivity.this.voices.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = LayoutInflater.from(VoicesListActivity.this)
                        .inflate(R.layout.item_voice_card, parent, false);
            }
            VoiceCatalogData.VoiceSpec voice = VoicesListActivity.this.voices.get(position);
            bindRow(convertView, voice);
            return convertView;
        }

        void bindRow(View row, final VoiceCatalogData.VoiceSpec voice) {
            if (row == null || voice == null) {
                return;
            }
            row.setTag(voice.id);
            String locName = VoiceCatalog.isArabicLocale(VoicesListActivity.this)
                    ? (!TextUtils.isEmpty(voice.nameAr) ? voice.nameAr : voice.nameEn)
                    : voice.nameEn;
            if (TextUtils.isEmpty(locName)) {
                locName = voice.id;
            }
            final String displayName = locName;
            final VoiceDownloadService.TaskInfo active = VoiceDownloadService.getActiveTask(voice.id);
            final boolean installed = VoiceCatalog.isVoiceInstalled(VoicesListActivity.this, voice);
            final boolean updateAvail = installed && VoiceCatalog.hasUpdateAvailable(VoicesListActivity.this, voice);
            final boolean canSample = active == null && canHaveSample(voice, installed);
            String playingId = VoicesListActivity.this.sampleController != null
                    ? VoicesListActivity.this.sampleController.getPlayingVoiceId()
                    : null;
            final boolean isPlaying = canSample && playingId != null && playingId.equalsIgnoreCase(voice.id);

            final String desc;
            if (active != null) {
                if (active.queued) {
                    desc = VoicesListActivity.this.getString(
                            active.isUpdate ? R.string.voice_state_queued_update : R.string.voice_state_queued_download,
                            displayName);
                } else {
                    desc = VoicesListActivity.this.getString(
                            active.isUpdate ? R.string.voice_state_updating : R.string.voice_state_downloading,
                            displayName,
                            active.progress);
                }
            } else {
                int stateRes;
                if (!installed) {
                    stateRes = R.string.voice_state_not_downloaded;
                } else if (updateAvail) {
                    stateRes = R.string.voice_state_update_available;
                } else {
                    stateRes = R.string.voice_state_downloaded;
                }
                desc = VoicesListActivity.this.getString(stateRes, displayName);
            }

            TextView titleTv = (TextView) row.findViewById(R.id.vm_item_title);
            TextView subTv = (TextView) row.findViewById(R.id.vm_item_subtitle);
            if (titleTv != null) {
                titleTv.setText(displayName);
            }
            if (subTv != null) {
                subTv.setVisibility(View.VISIBLE);
                subTv.setText(desc);
            }
            row.setContentDescription(desc);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    VoiceDownloadService.TaskInfo curActive = VoiceDownloadService.getActiveTask(voice.id);
                    if (curActive != null) {
                        startVoiceDownload(voice, curActive.isUpdate);
                    } else if (!installed) {
                        startVoiceDownload(voice, false);
                    } else if (updateAvail) {
                        startVoiceDownload(voice, true);
                    }
                }
            });

            VoiceListHelper.bindVoicePopup(
                    VoicesListActivity.this,
                    row,
                    voice,
                    displayName,
                    active == null && updateAvail,
                    canSample,
                    isPlaying,
                    active == null && installed);

            row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setContentDescription(desc);
                    VoiceDownloadService.TaskInfo curActive = VoiceDownloadService.getActiveTask(voice.id);
                    if (curActive != null) {
                        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                                VoiceListHelper.ACTION_ID_CANCEL_DOWNLOAD,
                                VoicesListActivity.this.getString(
                                        curActive.isUpdate ? R.string.cancel_update_btn : R.string.cancel_download_btn)));
                        VoiceActionDialogHelper.configureLongClickA11y(info, true);
                        return;
                    }
                    boolean canUse = installed && !VoiceListHelper.isCurrentDefaultVoice(
                            VoicesListActivity.this, VoicesListActivity.this.languageSpec, voice);
                    if (updateAvail) {
                        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                                VoiceListHelper.ACTION_ID_UPDATE,
                                VoicesListActivity.this.getString(R.string.voice_action_update)));
                    }
                    if (canSample) {
                        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                                VoiceListHelper.ACTION_ID_SAMPLE,
                                VoicesListActivity.this.getString(
                                        isPlaying ? R.string.voice_action_stop_sample : R.string.voice_action_listen_sample)));
                    }
                    if (installed) {
                        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                                VoiceListHelper.ACTION_ID_DELETE,
                                VoicesListActivity.this.getString(R.string.voice_action_delete)));
                    }
                    if (canUse) {
                        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                                VoiceListHelper.ACTION_ID_USE,
                                VoicesListActivity.this.getString(R.string.voice_action_use)));
                    }
                    VoiceActionDialogHelper.configureLongClickA11y(info, canUse || updateAvail || canSample || installed);
                }

                @Override
                public boolean performAccessibilityAction(View host, int action, Bundle args) {
                    if (action == 0x20 && host != null && host.performLongClick()) {
                        return true;
                    }
                    VoiceDownloadService.TaskInfo curActive = VoiceDownloadService.getActiveTask(voice.id);
                    if (VoiceListHelper.performVoiceAction(
                            VoicesListActivity.this,
                            action,
                            voice,
                            displayName,
                            curActive == null && updateAvail,
                            curActive == null && canSample,
                            curActive == null && installed)) {
                        return true;
                    }
                    return super.performAccessibilityAction(host, action, args);
                }
            });
        }
    }
}
