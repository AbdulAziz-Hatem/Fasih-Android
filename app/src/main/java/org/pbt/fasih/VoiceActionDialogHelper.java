package org.pbt.fasih;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;

public final class VoiceActionDialogHelper {
    private static final int STR_CANCEL = R.string.cancel;
    private static final int STR_DELETE = R.string.voice_action_delete;
    private static final int STR_LISTEN_SAMPLE = R.string.voice_action_listen_sample;
    private static final int STR_STOP_SAMPLE = R.string.voice_action_stop_sample;
    private static final int STR_UPDATE = R.string.voice_action_update;
    private static final int STR_USE = R.string.voice_action_use;

    private VoiceActionDialogHelper() {
    }

    public static void configureLongClickA11y(AccessibilityNodeInfo info, boolean enable) {
        if (info == null) {
            return;
        }
        if (enable) {
            info.setLongClickable(true);
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
        } else {
            info.setLongClickable(false);
        }
    }

    public static void showActionsDialog(
            final VoicesListActivity activity,
            View anchor,
            final VoiceCatalogData.VoiceSpec voice,
            final String displayName,
            final boolean updateAvail,
            final boolean canSample,
            final boolean isPlaying,
            final boolean installed) {
        if (activity == null || activity.isFinishing() || voice == null) {
            return;
        }
        final List<String> labels = new ArrayList<>();
        final List<Integer> actionIds = new ArrayList<>();

        VoiceDownloadService.TaskInfo active = VoiceDownloadService.getActiveTask(voice.id);
        if (active != null) {
            labels.add(activity.getString(active.isUpdate ? R.string.cancel_update_btn : R.string.cancel_download_btn));
            actionIds.add(VoiceListHelper.ACTION_ID_CANCEL_DOWNLOAD);
        } else {
            if (updateAvail) {
                labels.add(activity.getString(STR_UPDATE));
                actionIds.add(VoiceListHelper.ACTION_ID_UPDATE);
            }
            if (canSample) {
                labels.add(activity.getString(isPlaying ? STR_STOP_SAMPLE : STR_LISTEN_SAMPLE));
                actionIds.add(VoiceListHelper.ACTION_ID_SAMPLE);
            }
            if (installed) {
                labels.add(activity.getString(STR_DELETE));
                actionIds.add(VoiceListHelper.ACTION_ID_DELETE);
            }
            if (installed && !VoiceListHelper.isCurrentDefaultVoice(activity, activity.getLanguageSpecForHelper(), voice)) {
                labels.add(activity.getString(STR_USE));
                actionIds.add(VoiceListHelper.ACTION_ID_USE);
            }
        }

        if (labels.isEmpty()) {
            return;
        }
        CharSequence[] items = labels.toArray(new CharSequence[0]);
        AlertDialog.Builder b = new AlertDialog.Builder(activity);
        if (displayName != null && !displayName.trim().isEmpty()) {
            b.setTitle(displayName);
        }
        b.setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                if (which >= 0 && which < actionIds.size()) {
                    VoiceListHelper.performVoiceAction(
                            activity, actionIds.get(which), voice, displayName, updateAvail, canSample, installed);
                }
            }
        });
        b.setNegativeButton(STR_CANCEL, null);
        b.show();
    }
}
