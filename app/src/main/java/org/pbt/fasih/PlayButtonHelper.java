package org.pbt.fasih;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import androidx.appcompat.widget.Toolbar;
import com.google.android.material.button.MaterialButton;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** The main screen's speak / stop button. */
public final class PlayButtonHelper {
    // Colors of the speak / stop button (ARGB).
    private static final int COLOR_DISABLED_BG = 0xFF334155;
    private static final int COLOR_DISABLED_ON = 0xFF94A3B8;
    private static final int COLOR_PRIMARY_BG = 0xFF38BDF8;
    private static final int COLOR_PRIMARY_ON = 0xFF0F172A;
    private static final int COLOR_STOP_BG = 0xFFEF4444;
    private static final int COLOR_STOP_ON = 0xFFFFFFFF;
    private static final int[][] BUTTON_STATES = {new int[]{-android.R.attr.state_enabled}, new int[0]};
    private static final Map<View, Boolean> SPEAKING_MAP = Collections.synchronizedMap(new WeakHashMap<View, Boolean>());
    private static final Map<View, EditText> EDIT_MAP = Collections.synchronizedMap(new WeakHashMap<View, EditText>());

    private PlayButtonHelper() {
    }

    /** Blue "speak" or red "stop" colors, with dimmed colors when disabled. */
    private static void applyMaterialButtonColors(MaterialButton button, boolean speaking) {
        ColorStateList background = new ColorStateList(BUTTON_STATES,
                new int[]{COLOR_DISABLED_BG, speaking ? COLOR_STOP_BG : COLOR_PRIMARY_BG});
        ColorStateList foreground = new ColorStateList(BUTTON_STATES,
                new int[]{COLOR_DISABLED_ON, speaking ? COLOR_STOP_ON : COLOR_PRIMARY_ON});
        button.setBackgroundTintList(background);
        button.setTextColor(foreground);
        button.setIconTint(foreground);
        button.refreshDrawableState();
        button.invalidate();
    }

    public static void forceToolbarWhiteTitle(Toolbar toolbar) {
        if (toolbar == null) {
            return;
        }
        toolbar.setTitleTextColor(Color.WHITE);
        for (int i = 0; i < toolbar.getChildCount(); i++) {
            View child = toolbar.getChildAt(i);
            if (child instanceof TextView) {
                ((TextView) child).setTextColor(Color.WHITE);
            }
        }
    }

    /** Enables the button while there is text to speak, and follows the text field. */
    public static void setup(final View button, EditText input) {
        if (button == null || input == null) {
            return;
        }
        EDIT_MAP.put(button, input);
        SPEAKING_MAP.put(button, Boolean.FALSE);
        updateState(button, input.getText(), false);
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable text) {
                updateState(button, text, Boolean.TRUE.equals(SPEAKING_MAP.get(button)));
            }

            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
            }
        });
    }

    public static void syncState(View button, EditText input, boolean speaking) {
        if (button == null) {
            return;
        }
        if (input != null) {
            EDIT_MAP.put(button, input);
        }
        updateState(button, input != null ? input.getText() : null, speaking);
    }

    /** While speaking the button is a stop button and always enabled; otherwise it needs text. */
    public static void updateState(View button, CharSequence text, boolean speaking) {
        if (button == null) {
            return;
        }
        SPEAKING_MAP.put(button, speaking);
        if (text == null && !speaking) {
            EditText input = EDIT_MAP.get(button);
            if (input != null) {
                text = input.getText();
            }
        }
        boolean hasText = text != null && text.toString().trim().length() > 0;
        boolean enabled = speaking || hasText;
        button.setEnabled(enabled);
        button.setClickable(enabled);
        button.setAlpha(enabled ? 1.0f : 0.45f);
        if (button instanceof MaterialButton) {
            applyMaterialButtonColors((MaterialButton) button, speaking);
        }
    }
}
