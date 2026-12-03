package org.pbt.fasih;

import android.app.Activity;

/** The "punctuation level" card, on the general and on the secondary voice settings screens. */
final class PunctuationLevelSetting {

    private PunctuationLevelSetting() {
    }

    /**
     * Binds the card of {@code activity} to {@code prefKey} (primary or secondary level) and
     * calls {@code onChange} after a new level is saved.
     */
    static void bind(Activity activity, String prefKey, Runnable onChange) {
        String[] labels = {
                activity.getString(R.string.punctuation_level_none),
                activity.getString(R.string.punctuation_level_some),
                activity.getString(R.string.punctuation_level_most),
                activity.getString(R.string.punctuation_level_all)
        };
        ChoiceCard.bind(activity, R.id.card_punctuation_level, R.id.tv_punctuation_level_label,
                R.string.punctuation_level_title, prefKey, SymbolReadingHelper.LEVEL_VALUES, labels,
                SymbolReadingHelper.DEFAULT_LEVEL, onChange);
    }
}
