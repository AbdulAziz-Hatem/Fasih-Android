package org.pbt.fasih;

import android.content.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Immutable reference sentence entry used by the Voice Studio recording flow.
 */
public final class VoiceStudioPrompt {
    public final int index;
    public final String id;
    public final String text;

    public VoiceStudioPrompt(int index, String id, String text) {
        this.index = index;
        this.id = id;
        this.text = text;
    }

    /** Loads the 25 phonetically balanced Arabic prompts from string resources. */
    public static List<VoiceStudioPrompt> loadAll(Context context) {
        String[] raw = context.getResources().getStringArray(R.array.voice_studio_sentences);
        List<VoiceStudioPrompt> prompts = new ArrayList<>(raw.length);
        for (int i = 0; i < raw.length; i++) {
            String id = String.format(Locale.US, "%04d", i + 1);
            prompts.add(new VoiceStudioPrompt(i, id, raw[i].trim()));
        }
        return Collections.unmodifiableList(prompts);
    }
}
