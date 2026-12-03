package org.pbt.fasih;

import android.app.Dialog;
import android.view.View;
import android.widget.EditText;

/**
 * Binds the save button of the add/edit dictionary dialogs after they are shown, so the
 * dialog only closes when the entry was accepted (an invalid entry keeps it open).
 */
public final class DictionaryDialogHelper {

    private DictionaryDialogHelper() {
    }

    private static String textOf(EditText field) {
        if (field == null || field.getText() == null) {
            return "";
        }
        return field.getText().toString().trim();
    }

    public static void bindAddSave(final DictionaryActivity activity, final Dialog dialog,
                                   final EditText etOriginal, final EditText etReplacement,
                                   final DictionaryManager.UserDict dictionary) {
        if (activity == null || dialog == null) {
            return;
        }
        View save = dialog.findViewById(android.R.id.button1);
        if (save == null) {
            return;
        }
        save.setOnClickListener(v -> {
            if (VoiceCustomizationHelper.tryAddEntry(activity, dictionary, textOf(etOriginal), textOf(etReplacement))) {
                activity.onDictionarySaved();
                dialog.dismiss();
            }
        });
    }

    public static void bindEditSave(final DictionaryActivity activity, final Dialog dialog,
                                    final EditText etOriginal, final EditText etReplacement,
                                    final DictionaryManager.UserDict dictionary, final int realIndex) {
        if (activity == null || dialog == null) {
            return;
        }
        View save = dialog.findViewById(android.R.id.button1);
        if (save == null) {
            return;
        }
        save.setOnClickListener(v -> {
            if (VoiceCustomizationHelper.tryUpdateEntry(activity, dictionary, realIndex, textOf(etOriginal), textOf(etReplacement))) {
                activity.onDictionarySaved();
                dialog.dismiss();
            }
        });
    }
}
