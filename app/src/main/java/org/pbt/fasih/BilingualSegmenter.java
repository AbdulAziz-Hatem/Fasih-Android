package org.pbt.fasih;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import java.util.ArrayList;
import java.util.List;

/** Splits text into runs for the Arabic voice and the secondary (Latin) voice. */
public final class BilingualSegmenter {

    /** A run of text and the voice that reads it (null: decided by the caller). */
    public static class Segment {
        public final boolean isArabic;
        public final String text;
        public final String voice;

        public Segment(boolean isArabic, String text) {
            this(isArabic, text, null);
        }

        public Segment(boolean isArabic, String text, String voice) {
            this.isArabic = isArabic;
            this.text = text;
            this.voice = voice;
        }
    }

    private BilingualSegmenter() {
    }

    /** The script of the first letter; without letters, the context script (Arabic by default). */
    public static int findInitialScript(String text) {
        if (text == null) {
            return getContextScript();
        }
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (isArabicChar(c)) {
                return SCRIPT_ARABIC;
            }
            if (isLatinLetter(c)) {
                return SCRIPT_SECONDARY;
            }
        }
        return getContextScript();
    }

    public static boolean hasArabic(String text) {
        if (text == null) {
            return false;
        }
        int len = text.length();
        for (int i = 0; i < len; i++) {
            if (isArabicChar(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasLatin(String text) {
        if (text == null) {
            return false;
        }
        int len = text.length();
        for (int i = 0; i < len; i++) {
            if (isLatinLetter(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /** Arabic, Arabic Supplement, Arabic Extended-A and the presentation forms. */
    public static boolean isArabicChar(char c) {
        return (c >= '\u0600' && c <= '\u06FF')
                || (c >= '\u0750' && c <= '\u077F')
                || (c >= '\u08A0' && c <= '\u08FF')
                || (c >= '\uFB50' && c <= '\uFDFF')
                || (c >= '\uFE70' && c <= '\uFEFF');
    }

    /** ASCII, Arabic-Indic and Eastern Arabic-Indic digits. */
    public static boolean isDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= '\u0660' && c <= '\u0669') || (c >= '\u06F0' && c <= '\u06F9');
    }

    public static boolean isEmoji(int codePoint) {
        return EmojiPipelineHelper.isEmojiCodePoint(codePoint);
    }

    /** ASCII letters and Latin letters with accents (without × and ÷). */
    public static boolean isLatinLetter(char c) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
            return true;
        }
        if (c >= '\u00C0' && c <= '\u024F') {
            return c != '\u00D7' && c != '\u00F7';
        }
        return c >= '\u1E00' && c <= '\u1EFF';
    }

    /** True when the next word after {@code pos} (skipping spaces and - / :) is Latin. */
    private static boolean nextWordIsLatin(String text, int pos) {
        int len = text.length();
        for (int i = pos; i < len; i++) {
            char c = text.charAt(i);
            if (c != ' ' && c != '\t' && c != '-' && c != '/' && c != ':') {
                return isLatinLetter(c);
            }
        }
        return false;
    }

    /**
     * Extends a number over ":" "/" "-" "." followed by more digits, so a time
     * or date stays one piece for the number voice.
     */
    private static int scanCustomNumberSpanEnd(String text, int start, int digitsEnd) {
        int len = text.length();
        int end = digitsEnd;
        while (end < len) {
            char c = text.charAt(end);
            boolean joiner = c == ':' || c == '/' || c == '-' || c == '.';
            if (!joiner || end + 1 >= len || !isDigit(text.charAt(end + 1))) {
                break;
            }
            end = ArabicNumberHelper.scanDigitOrThousandsEnd(text, end + 1);
        }
        return end;
    }

    /** The end of the decimal part(s) after a number ending at {@code end} (".4", "٫4", ".5.1"). */
    private static int decimalEnd(String text, int end) {
        int len = text.length();
        while (end + 1 < len && (text.charAt(end) == '.' || text.charAt(end) == '\u066B')
                && isDigit(text.charAt(end + 1))) {
            int next = end + 2;
            while (next < len && isDigit(text.charAt(next))) {
                next++;
            }
            end = next;
        }
        return end;
    }

    public static List<Segment> splitByScript(String text) {
        return split(null, text, "Zayd");
    }

    public static String toAsciiDigits(String text) {
        if (text == null) {
            return null;
        }
        char[] chars = text.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            char c = chars[i];
            if (c >= '\u0660' && c <= '\u0669') {
                chars[i] = (char) (c - '\u0660' + '0');
            } else if (c >= '\u06F0' && c <= '\u06F9') {
                chars[i] = (char) (c - '\u06F0' + '0');
            }
        }
        return new String(chars);
    }

    private static final String AUTO = "context_auto";
    private static final int SCRIPT_NONE = -1;
    public static final int SCRIPT_ARABIC = 1;
    public static final int SCRIPT_SECONDARY = 2;

    /**
     * Script for a piece of text that has no letters at all (a number on its own line, a TalkBack
     * utterance that is only "(30012)"): the language of the text around it, set by the caller for
     * the thread that prepares the piece.
     */
    private static final ThreadLocal<Integer> CONTEXT_SCRIPT = new ThreadLocal<>();

    public static void setContextScript(int script) {
        CONTEXT_SCRIPT.set(script);
    }

    public static void clearContextScript() {
        CONTEXT_SCRIPT.remove();
    }

    /** The context script of the current thread; Arabic when none was set. */
    public static int getContextScript() {
        Integer script = CONTEXT_SCRIPT.get();
        return script != null ? script : SCRIPT_ARABIC;
    }

    /** Script of the first letter, or 0 when the text has no Arabic or Latin letter. */
    public static int firstLetterScript(String text) {
        if (text != null) {
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (isArabicChar(c)) {
                    return SCRIPT_ARABIC;
                }
                if (isLatinLetter(c)) {
                    return SCRIPT_SECONDARY;
                }
            }
        }
        return 0;
    }

    /** Script of the last letter, or 0 when the text has no Arabic or Latin letter. */
    public static int lastLetterScript(String text) {
        if (text != null) {
            for (int i = text.length() - 1; i >= 0; i--) {
                char c = text.charAt(i);
                if (isArabicChar(c)) {
                    return SCRIPT_ARABIC;
                }
                if (isLatinLetter(c)) {
                    return SCRIPT_SECONDARY;
                }
            }
        }
        return 0;
    }

    /**
     * Splits {@code text} into runs for the primary (Arabic) voice and the
     * secondary (Latin) voice. Numbers and emoji follow the user's routing
     * preferences ("voice_for_numbers" / "voice_for_emojis"), and protected
     * user-dictionary replacements keep the script of their replacement text.
     */
    public static List<Segment> split(Context context, String text, String voice) {
        List<Segment> segments = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return segments;
        }
        boolean useBilingual = true;
        boolean readEmojis = true;
        String numberVoice = AUTO;
        String emojiVoice = AUTO;
        if (context != null) {
            try {
                SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
                useBilingual = prefs.getBoolean("use_bilingual", true);
                readEmojis = prefs.getBoolean("read_emojis", true);
                numberVoice = prefs.getString("voice_for_numbers", AUTO);
                emojiVoice = prefs.getString("voice_for_emojis", AUTO);
                if (!AUTO.equalsIgnoreCase(numberVoice)) {
                    String resolved = VoiceCatalog.resolveEngineVoiceName(context, numberVoice);
                    numberVoice = resolved != null ? resolved : AUTO;
                }
                if (!AUTO.equalsIgnoreCase(emojiVoice)) {
                    String resolved = VoiceCatalog.resolveEngineVoiceName(context, emojiVoice);
                    emojiVoice = resolved != null ? resolved : AUTO;
                }
            } catch (Throwable ignored) {
                // Keep whatever was read before the failure.
            }
        }
        String primary = (voice == null || voice.isEmpty())
                ? VoiceSelectorHelper.resolveVoice(context, null)
                : voice;
        String secondary = VoiceSelectorHelper.resolveSecondaryVoice(context);
        if (secondary == null || secondary.isEmpty()) {
            secondary = primary;
            useBilingual = false;
        }

        int script = findInitialScript(text);
        if (PausePunctuationHelper.shouldPreferSecondaryEmoji(text)) {
            script = SCRIPT_SECONDARY;
        }
        StringBuilder buf = new StringBuilder(text.length());
        int len = text.length();
        int current = SCRIPT_NONE;
        int i = 0;
        while (i < len) {
            // Emoji runs.
            int emojiEnd = EmojiPipelineHelper.findEmojiRunEnd(text, i);
            if (emojiEnd > i) {
                String emoji = text.substring(i, emojiEnd);
                if (!readEmojis) {
                    if (buf.length() > 0 && buf.charAt(buf.length() - 1) != ' ') {
                        buf.append(' ');
                    }
                } else if (AUTO.equalsIgnoreCase(emojiVoice)) {
                    if (script == SCRIPT_SECONDARY && useBilingual) {
                        if (current == SCRIPT_ARABIC && buf.length() > 0) {
                            segments.add(new Segment(true, buf.toString(), primary));
                            buf.setLength(0);
                        }
                        buf.append(emoji);
                        current = SCRIPT_SECONDARY;
                    } else {
                        if (current == SCRIPT_SECONDARY && buf.length() > 0) {
                            segments.add(new Segment(false, buf.toString(), secondary));
                            buf.setLength(0);
                        }
                        buf.append(DictionaryManager.replaceEmojis(emoji));
                        current = SCRIPT_ARABIC;
                    }
                } else {
                    flush(segments, buf, current, primary, secondary);
                    segments.add(new Segment(VoiceCatalog.isArabicVoice(context, emojiVoice), emoji, emojiVoice));
                    current = SCRIPT_NONE;
                }
                i = emojiEnd;
                continue;
            }

            char c = text.charAt(i);

            // Number placeholders produced by NumberRoutingHelper.
            if (c >= '' && c <= '') {
                NumberRoutingHelper.NumberSlot slot = NumberRoutingHelper.getSlot(c);
                if (slot != null) {
                    flush(segments, buf, current, primary, secondary);
                    segments.add(new Segment(slot.isArabic, String.valueOf(c), slot.voice));
                    i++;
                    current = SCRIPT_NONE;
                    continue;
                }
            }

            // Numbers.
            if (isDigit(c)) {
                int digitsEnd = ArabicNumberHelper.scanDigitOrThousandsEnd(text, i);
                int end = AUTO.equalsIgnoreCase(numberVoice)
                        ? digitsEnd
                        : scanCustomNumberSpanEnd(text, i, digitsEnd);
                if (AUTO.equalsIgnoreCase(numberVoice) && useBilingual) {
                    // "1.4 GB": a decimal before a Latin word goes whole to the Latin voice,
                    // not "1." to the Arabic voice and "4 GB" to the other.
                    int decimalEnd = decimalEnd(text, end);
                    if (decimalEnd > end && (script == SCRIPT_SECONDARY || nextWordIsLatin(text, decimalEnd))) {
                        end = decimalEnd;
                    }
                }
                String number = text.substring(i, end);
                if (AUTO.equalsIgnoreCase(numberVoice)) {
                    if (useBilingual && (script == SCRIPT_SECONDARY || nextWordIsLatin(text, end))) {
                        if (current == SCRIPT_ARABIC && buf.length() > 0) {
                            segments.add(new Segment(true, buf.toString(), primary));
                            buf.setLength(0);
                        }
                        buf.append(toAsciiDigits(number).replace('\u066B', '.'));
                        current = SCRIPT_SECONDARY;
                    } else {
                        if (current == SCRIPT_SECONDARY && buf.length() > 0) {
                            segments.add(new Segment(false, buf.toString(), secondary));
                            buf.setLength(0);
                        }
                        buf.append(number);
                        current = SCRIPT_ARABIC;
                    }
                } else if (secondary.equalsIgnoreCase(numberVoice)) {
                    if (current == SCRIPT_SECONDARY) {
                        buf.append(toAsciiDigits(number));
                    } else {
                        flush(segments, buf, current, primary, secondary);
                        segments.add(new Segment(false, toAsciiDigits(number), secondary));
                        current = SCRIPT_NONE;
                    }
                } else if (primary.equalsIgnoreCase(numberVoice) && VoiceCatalog.isArabicVoice(context, numberVoice)) {
                    if (current == SCRIPT_SECONDARY && buf.length() > 0) {
                        segments.add(new Segment(false, buf.toString(), secondary));
                        buf.setLength(0);
                    }
                    buf.append(number);
                    current = SCRIPT_ARABIC;
                } else {
                    flush(segments, buf, current, primary, secondary);
                    boolean arabic = VoiceCatalog.isArabicVoice(context, numberVoice);
                    segments.add(new Segment(arabic, arabic ? number : toAsciiDigits(number), numberVoice));
                    current = SCRIPT_NONE;
                }
                i = end;
                continue;
            }

            // Protected user-dictionary replacements follow the script of their text.
            if (c >= '' && c <= '') {
                UserDictEngine.ProtectedReplacement replacement = UserDictEngine.getSlot(c);
                if (replacement != null) {
                    if (replacement.hasArabicLetters || replacement.hasArabicDiacritics) {
                        if (current == SCRIPT_SECONDARY && buf.length() > 0) {
                            segments.add(new Segment(false, buf.toString(), secondary));
                            buf.setLength(0);
                        }
                        current = SCRIPT_ARABIC;
                        script = SCRIPT_ARABIC;
                    } else if (useBilingual && hasLatin(replacement.replacement)) {
                        if (current == SCRIPT_ARABIC && buf.length() > 0) {
                            segments.add(new Segment(true, buf.toString(), primary));
                            buf.setLength(0);
                        }
                        current = SCRIPT_SECONDARY;
                        script = SCRIPT_SECONDARY;
                    }
                }
                buf.append(c);
                i++;
                continue;
            }

            if (isArabicChar(c)) {
                if (current == SCRIPT_SECONDARY && buf.length() > 0) {
                    segments.add(new Segment(false, buf.toString(), secondary));
                    buf.setLength(0);
                }
                buf.append(c);
                i++;
                current = SCRIPT_ARABIC;
                script = SCRIPT_ARABIC;
                continue;
            }

            if (isLatinLetter(c) && useBilingual) {
                if (current == SCRIPT_ARABIC && buf.length() > 0) {
                    segments.add(new Segment(true, buf.toString(), primary));
                    buf.setLength(0);
                }
                current = SCRIPT_SECONDARY;
                script = SCRIPT_SECONDARY;
            }
            buf.append(c);
            i++;
        }
        flush(segments, buf, current, primary, secondary);
        return segments;
    }

    /** Emits the pending buffer, if any, with the voice of the current script. */
    private static void flush(List<Segment> segments, StringBuilder buf, int current,
                              String primary, String secondary) {
        if (buf.length() > 0) {
            boolean arabic = current != SCRIPT_SECONDARY;
            segments.add(new Segment(arabic, buf.toString(), arabic ? primary : secondary));
            buf.setLength(0);
        }
    }
}
