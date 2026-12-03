package org.pbt.fasih;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.view.View;
import android.widget.TextView;

/**
 * A settings card that shows "Title: current choice" and opens a single-choice list when tapped,
 * like the cards on the voice customization screen.
 */
final class ChoiceCard {

    private ChoiceCard() {
    }

    /**
     * Binds the card {@code cardId} of {@code activity} to {@code prefKey}: {@code values} are
     * stored, {@code labels} are shown. {@code onChange} runs after a new choice is saved.
     */
    static void bind(final Activity activity, int cardId, int titleViewId, final int titleRes,
                     final String prefKey, final String[] values, final String[] labels,
                     final String defaultValue, final Runnable onChange) {
        View card = activity.findViewById(cardId);
        final TextView title = activity.findViewById(titleViewId);
        if (card == null || title == null) {
            return;
        }
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        show(activity, title, titleRes, labels[indexOf(values, prefs.getString(prefKey, defaultValue), defaultValue)]);
        card.setOnClickListener(v -> {
            int selected = indexOf(values, prefs.getString(prefKey, defaultValue), defaultValue);
            new AlertDialog.Builder(activity)
                    .setTitle(titleRes)
                    .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                        if (which >= 0 && which < values.length
                                && !values[which].equals(prefs.getString(prefKey, defaultValue))) {
                            prefs.edit().putString(prefKey, values[which]).apply();
                            show(activity, title, titleRes, labels[which]);
                            if (onChange != null) {
                                onChange.run();
                            }
                        }
                        dialog.dismiss();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        });
    }

    private static void show(Activity activity, TextView title, int titleRes, String label) {
        title.setText(activity.getString(titleRes) + ": " + label);
    }

    private static int indexOf(String[] values, String value, String defaultValue) {
        int fallback = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(value)) {
                return i;
            }
            if (values[i].equals(defaultValue)) {
                fallback = i;
            }
        }
        return fallback;
    }
}
