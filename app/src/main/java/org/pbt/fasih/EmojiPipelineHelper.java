package org.pbt.fasih;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Emoji handling: finding emoji sequences (ZWJ sequences, flags, keycaps,
 * skin tones), replacing them with their Arabic names from the emoji
 * dictionary, and deciding which voice reads them.
 */
public final class EmojiPipelineHelper {

    private static final String AUTO = "context_auto";

    /**
     * "عَلَمْ" (flag) followed by the country name: a short pause after the
     * word reads better ("علم، السعودية").
     */
    private static final Pattern PAT_ALAM_SUKUN = Pattern.compile(
            "(?<![\\u0621-\\u064A\\u0670\\u0671\\u064B-\\u065F])عَلَمْ\\s+(?!،)");

    private static final char VARIATION_SELECTOR_15 = '︎';
    private static final char VARIATION_SELECTOR_16 = '️';
    private static final char COMBINING_KEYCAP = '⃣';
    private static final int ZERO_WIDTH_JOINER = 0x200D;

    private static volatile Context sAppContext;

    private EmojiPipelineHelper() {
    }

    public static void setAppContext(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        sAppContext = app != null ? app : context;
    }

    /** Loads the emoji dictionary on first use. */
    public static void ensureEmojiLoaded() {
        Context context;
        if (!DictionaryManager.isEmojiLoaded && (context = sAppContext) != null) {
            DictionaryManager.loadEmoji(context);
        }
    }

    // ---------------------------------------------------------------------
    // Code point classes
    // ---------------------------------------------------------------------

    public static boolean isEmojiBaseCodePoint(int cp) {
        if (cp >= 0x1F000 && cp <= 0x1F9FF) {   // pictographs, emoticons, transport, ...
            return true;
        }
        if (cp >= 0x2600 && cp <= 0x27BF) {     // misc symbols, dingbats
            return true;
        }
        if (cp >= 0x2300 && cp <= 0x23FF) {     // misc technical (⌚ ⏰ ...)
            return true;
        }
        if ((cp >= 0x2B05 && cp <= 0x2B07) || cp == 0x2B1B || cp == 0x2B1C || (cp >= 0x2B50 && cp <= 0x2B55)) {
            return true;
        }
        if (cp == 0x25AA || cp == 0x25AB || cp == 0x25B6 || cp == 0x25C0 || (cp >= 0x25FB && cp <= 0x25FE)) {
            return true;
        }
        if ((cp >= 0x2194 && cp <= 0x2199) || cp == 0x21A9 || cp == 0x21AA) {
            return true;
        }
        switch (cp) {
            case 0x203C: // ‼
            case 0x2049: // ⁉
            case 0x2122: // ™
            case 0x2139: // ℹ
            case 0x2934: // ⤴
            case 0x2935: // ⤵
            case 0x3030: // 〰
            case 0x303D: // 〽
            case 0x3297: // ㊗
            case 0x3299: // ㊙
                return true;
            default:
                return false;
        }
    }

    public static boolean isEmojiCodePoint(int cp) {
        return isEmojiBaseCodePoint(cp)
                || cp == ZERO_WIDTH_JOINER
                || cp == VARIATION_SELECTOR_15
                || cp == VARIATION_SELECTOR_16
                || cp == COMBINING_KEYCAP
                || isTagChar(cp);
    }

    private static boolean isRegionalIndicator(int cp) {
        return cp >= 0x1F1E6 && cp <= 0x1F1FF;
    }

    private static boolean isSkinToneModifier(int cp) {
        return cp >= 0x1F3FB && cp <= 0x1F3FF;
    }

    /** Tag characters used by subdivision flags (🏴󠁧󠁢󠁳󠁣󠁴󠁿). */
    private static boolean isTagChar(int cp) {
        return cp >= 0xE0020 && cp <= 0xE007F;
    }

    // ---------------------------------------------------------------------
    // Finding emoji
    // ---------------------------------------------------------------------

    /**
     * Keycaps (1️⃣, #⃣) and the text-default symbols © ® ↔ ↩ ↪ written with
     * an emoji variation selector.
     *
     * @return the end of the sequence, or {@code pos} when there is none
     */
    private static int checkSpecialEmojiAt(String text, int pos, int len) {
        if (pos >= len) {
            return pos;
        }
        char c = text.charAt(pos);
        if ((c >= '0' && c <= '9') || c == '#' || c == '*') {
            if (pos + 1 < len && text.charAt(pos + 1) == COMBINING_KEYCAP) {
                return pos + 2;
            }
            if (pos + 2 < len && text.charAt(pos + 1) == VARIATION_SELECTOR_16
                    && text.charAt(pos + 2) == COMBINING_KEYCAP) {
                return pos + 3;
            }
        }
        boolean textDefaultSymbol = c == '©' || c == '®'
                || (c >= '↔' && c <= '↙') || c == '↩' || c == '↪';
        if (textDefaultSymbol && pos + 1 < len && text.charAt(pos + 1) == VARIATION_SELECTOR_16) {
            return pos + 2;
        }
        return pos;
    }

    /** Skips variation selectors, skin tones, keycap marks and tag characters. */
    private static int consumeEmojiUnitEnd(String text, int pos, int len) {
        while (pos < len) {
            int cp = Character.codePointAt(text, pos);
            if (cp != VARIATION_SELECTOR_16 && cp != VARIATION_SELECTOR_15 && !isSkinToneModifier(cp)
                    && cp != COMBINING_KEYCAP && !isTagChar(cp)) {
                break;
            }
            pos += Character.charCount(cp);
        }
        return pos;
    }

    /**
     * Returns the end of the emoji sequence that starts at {@code start}, or
     * {@code start} when there is no emoji there. ZWJ sequences (👨‍👩‍👧) and
     * flags (two regional indicators) count as one sequence.
     */
    public static int findEmojiRunEnd(String text, int start) {
        if (text == null || start < 0) {
            return start;
        }
        int len = text.length();
        if (start >= len) {
            return start;
        }
        int special = checkSpecialEmojiAt(text, start, len);
        if (special > start) {
            return special;
        }
        int cp = Character.codePointAt(text, start);
        if (isRegionalIndicator(cp)) {
            int pos = start + Character.charCount(cp);
            if (pos < len) {
                int second = Character.codePointAt(text, pos);
                if (isRegionalIndicator(second)) {
                    pos += Character.charCount(second);
                }
            }
            return consumeEmojiUnitEnd(text, pos, len);
        }
        if (!isEmojiBaseCodePoint(cp)) {
            return start;
        }
        int pos = consumeEmojiUnitEnd(text, start + Character.charCount(cp), len);
        while (pos < len) {
            if (Character.codePointAt(text, pos) != ZERO_WIDTH_JOINER) {
                break;
            }
            int afterJoiner = pos + 1;
            if (afterJoiner >= len) {
                return afterJoiner;
            }
            int keycap = checkSpecialEmojiAt(text, afterJoiner, len);
            if (keycap > afterJoiner) {
                pos = consumeEmojiUnitEnd(text, keycap, len);
                continue;
            }
            int next = Character.codePointAt(text, afterJoiner);
            boolean joinable = isEmojiBaseCodePoint(next)
                    || next == 0x2640 || next == 0x2642   // ♀ ♂
                    || next == 0x2695 || next == 0x2696   // ⚕ ⚖
                    || next == 0x2708                     // ✈
                    || (next >= 0x2190 && next <= 0x21FF); // arrows
            if (!joinable) {
                break;
            }
            pos = consumeEmojiUnitEnd(text, afterJoiner + Character.charCount(next), len);
        }
        return pos;
    }

    public static boolean hasEmoji(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int len = text.length();
        for (int i = 0; i < len; i += Character.charCount(Character.codePointAt(text, i))) {
            if (findEmojiRunEnd(text, i) > i) {
                return true;
            }
        }
        return false;
    }

    /** True for real pictographic emoji and flags (not just symbols like ©). */
    public static boolean isGenuineEmojiOrFlag(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int len = text.length();
        for (int i = 0; i < len; ) {
            int cp = Character.codePointAt(text, i);
            if (isEmojiBaseCodePoint(cp) || cp == 0x1F3F3 || cp == 0x1F3F4) { // 🏳 🏴
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    private static boolean hasTrieOrSymbolAt(String text, int pos) {
        if (text == null || pos < 0 || pos >= text.length()) {
            return false;
        }
        if (isEmojiBaseCodePoint(Character.codePointAt(text, pos))) {
            return true;
        }
        return DictionaryManager.isEmojiLoaded
                && DictionaryManager.emojiRoot != null
                && DictionaryManager.emojiRoot.children != null
                && DictionaryManager.emojiRoot.children.containsKey(text.charAt(pos));
    }

    public static boolean hasAnyArabicDiacritic(String text) {
        if (text == null) {
            return false;
        }
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if ((c >= 'ً' && c <= 'ْ') || c == 'ٰ') {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------------
    // Punctuation-only checks
    // ---------------------------------------------------------------------

    /** True when the text has no letter, digit, emoji or protected placeholder. */
    private static boolean hasNothingSpeakable(String text) {
        int len = text.length();
        for (int i = 0; i < len; ) {
            if (checkSpecialEmojiAt(text, i, len) > i) {
                return false;
            }
            int cp = Character.codePointAt(text, i);
            if (Character.isLetterOrDigit(cp) || isEmojiBaseCodePoint(cp)) {
                return false;
            }
            if (cp <= 0xFFFF) {
                char c = (char) cp;
                if (UserDictEngine.getSlot(c) != null || NumberRoutingHelper.getSlot(c) != null) {
                    return false;
                }
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    /**
     * True when the text has nothing to pronounce: no letters, digits, emoji or
     * protected placeholders, and it is not a symbol that has a spoken name.
     */
    public static boolean isPunctuationOnly(String text) {
        if (text == null) {
            return true;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return true;
        }
        if (!hasNothingSpeakable(text)) {
            return false;
        }
        if (isSentenceBoundaryPunctToken(trimmed)) {
            return true;
        }
        return ArabicTextNormalizer.getSingleCharName(trimmed) == null && getEmojiOrSymbolName(trimmed) == null;
    }

    /** Like {@link #isPunctuationOnly(String)} but does not look up symbol names. */
    public static boolean isPunctuationOnlyChunk(String text) {
        if (text == null || text.trim().isEmpty()) {
            return true;
        }
        return hasNothingSpeakable(text);
    }

    private static boolean isSentenceBoundaryPunctToken(String text) {
        if (text == null || text.isEmpty()) {
            return true;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '.': case '…': case '!': case '?': case '؟':
                case ',': case '،': case ';': case '؛': case ':':
                case '-': case '–': case '—':
                case '(': case ')': case '[': case ']': case '{': case '}':
                case '"': case '«': case '»': case '/':
                    continue;
                default:
                    if (!Character.isWhitespace(c)) {
                        return false;
                    }
            }
        }
        return true;
    }

    // ---------------------------------------------------------------------
    // Replacing emoji with names
    // ---------------------------------------------------------------------

    /** Spoken name of an emoji or symbol, trying again without variation selectors. */
    public static String getEmojiOrSymbolName(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        ensureEmojiLoaded();
        Map<String, String> names = DictionaryManager.allEmojiAndSymbols;
        if (names == null) {
            return null;
        }
        String name = names.get(text);
        if (name != null) {
            return name;
        }
        String bare = stripVariationSelectors(text);
        return bare.equals(text) ? null : names.get(bare);
    }

    public static String stripVariationSelectors(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        int len = text.length();
        StringBuilder sb = null;
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == VARIATION_SELECTOR_16 || c == VARIATION_SELECTOR_15) {
                if (sb == null) {
                    sb = new StringBuilder(len);
                    sb.append(text, 0, i);
                }
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb != null ? sb.toString() : text;
    }

    /**
     * Replaces every emoji (longest match in the emoji trie, then keycaps and
     * special symbols) with its name surrounded by spaces.
     */
    public static String replaceEmojis(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        ensureEmojiLoaded();
        if (!DictionaryManager.isEmojiLoaded || DictionaryManager.emojiRoot == null) {
            return text;
        }
        int len = text.length();
        StringBuilder sb = new StringBuilder(len + 32);
        int i = 0;
        while (i < len) {
            // Longest match in the trie; variation selectors inside a match are skipped.
            DictionaryManager.TrieNode node = DictionaryManager.emojiRoot;
            String matchName = null;
            int matchLen = 0;
            int pos = i;
            while (pos < len) {
                char c = text.charAt(pos);
                if ((c == VARIATION_SELECTOR_16 || c == VARIATION_SELECTOR_15) && node != DictionaryManager.emojiRoot) {
                    pos++;
                    if (node.tts != null) {
                        matchLen = pos - i;
                    }
                    continue;
                }
                Map<Character, DictionaryManager.TrieNode> children = node.children;
                DictionaryManager.TrieNode child = children != null ? children.get(c) : null;
                if (child == null) {
                    break;
                }
                node = child;
                pos++;
                if (node.tts != null) {
                    matchName = node.tts;
                    matchLen = pos - i;
                }
            }
            if (matchLen > 0 && matchName != null) {
                sb.append(' ').append(matchName).append(' ');
                i += matchLen;
                continue;
            }

            int specialEnd = checkSpecialEmojiAt(text, i, len);
            if (specialEnd > i && DictionaryManager.allEmojiAndSymbols != null) {
                String sequence = text.substring(i, specialEnd);
                String name = DictionaryManager.allEmojiAndSymbols.get(sequence);
                if (name == null) {
                    name = DictionaryManager.allEmojiAndSymbols.get(stripVariationSelectors(sequence));
                }
                if (name != null) {
                    sb.append(' ').append(name).append(' ');
                    i = specialEnd;
                    continue;
                }
            }
            sb.append(text.charAt(i));
            i++;
        }
        return sb.toString();
    }

    /**
     * Replaces emoji with names when emoji reading is on and no dedicated
     * emoji voice is selected (that voice reads them itself).
     */
    public static String replaceEmojisIfEnabled(Context context, String text) {
        if (text == null || text.isEmpty() || !hasEmoji(text)) {
            return text;
        }
        if (context != null) {
            setAppContext(context);
            boolean readEmojis = true;
            boolean prefsReadable = true;
            SharedPreferences prefs = null;
            try {
                prefs = PreferenceManager.getDefaultSharedPreferences(context);
                readEmojis = prefs.getBoolean("read_emojis", true);
            } catch (Throwable t) {
                prefsReadable = false;
            }
            if (prefsReadable) {
                try {
                    String emojiVoice = prefs.getString("voice_for_emojis", AUTO);
                    if (readEmojis && emojiVoice != null && !emojiVoice.trim().isEmpty()
                            && !AUTO.equalsIgnoreCase(emojiVoice.trim())) {
                        return text;
                    }
                } catch (Throwable ignored) {
                }
                if (!readEmojis) {
                    return text;
                }
            }
        }
        String replaced = replaceEmojis(text);
        return replaced != null ? formatFlagMicroBreak(replaced) : text;
    }

    /** "عَلَمْ مصر" → "عَلَمْ، مصر": a short pause between the word flag and the country. */
    public static String formatFlagMicroBreak(String text) {
        if (text == null || text.indexOf('ع') < 0) {
            return text;
        }
        return PAT_ALAM_SUKUN.matcher(text).replaceAll("عَلَمْ، ");
    }

    /**
     * Removes decorative characters matched by {@code decorative}, except where
     * an emoji or a dictionary symbol starts.
     */
    public static String stripDecorativePreservingEmojis(String text, Pattern decorative) {
        if (text == null || text.isEmpty() || decorative == null) {
            return text;
        }
        Matcher matcher = decorative.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        StringBuffer sb = new StringBuffer(text.length());
        do {
            String replacement = hasTrieOrSymbolAt(text, matcher.start())
                    ? Matcher.quoteReplacement(matcher.group())
                    : " ";
            matcher.appendReplacement(sb, replacement);
        } while (matcher.find());
        matcher.appendTail(sb);
        return sb.toString();
    }

    // ---------------------------------------------------------------------
    // Voice routing for emoji
    // ---------------------------------------------------------------------

    /** True when emoji are read and a specific voice is chosen for them. */
    public static boolean hasCustomEmojiVoice(Context context) {
        if (context == null) {
            return false;
        }
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            if (!prefs.getBoolean("read_emojis", true)) {
                return false;
            }
            String emojiVoice = prefs.getString("voice_for_emojis", AUTO);
            return emojiVoice != null && !emojiVoice.trim().isEmpty() && !AUTO.equalsIgnoreCase(emojiVoice.trim());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * A single emoji normally goes through the single-character path (its name
     * is read). Skip that path when another voice should read the emoji.
     */
    public static boolean shouldBypassSingleCharForCustomEmojiVoice(Context context, String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        String trimmed = text.trim();
        if (UserDictEngine.isSinglePlaceholder(trimmed)
                || (trimmed.length() == 1 && NumberRoutingHelper.isSlotChar(trimmed.charAt(0)))) {
            return true;
        }
        if (context == null || !hasEmoji(trimmed)) {
            return false;
        }
        SharedPreferences prefs;
        try {
            prefs = PreferenceManager.getDefaultSharedPreferences(context);
            if (!prefs.getBoolean("read_emojis", true)) {
                return false;
            }
        } catch (Throwable t) {
            return false;
        }
        String emojiVoice = prefs.getString("voice_for_emojis", AUTO);
        if (emojiVoice != null && !emojiVoice.trim().isEmpty() && !AUTO.equalsIgnoreCase(emojiVoice.trim())) {
            return true;
        }
        // Automatic: a non-Arabic primary voice reads emoji itself.
        String voice = VoiceSelectorHelper.resolveVoice(context, null);
        return voice != null && !voice.isEmpty() && !BilingualHelper.isArabicVoice(context, voice);
    }

    // ---------------------------------------------------------------------
    // Diacritizing emoji names
    // ---------------------------------------------------------------------

    /** Normalizes, diacritizes and applies pausal endings to Arabic text. */
    public static String diacritizeArabicText(RHVoiceService service, String text,
                                              boolean diacritize, boolean pausalEnding) {
        if (text == null || text.trim().isEmpty()) {
            return text;
        }
        String normalized = ArabicTextNormalizer.normalize(text, false);
        if (ArabicTextNormalizer.isPreDiacritizedSpelling(normalized)) {
            return FasihPrepHelper.markWasl(formatFlagMicroBreak(normalized));
        }
        String result = normalized;
        if (diacritize && service != null) {
            result = service.diacritizeArabicChunk(normalized);
        }
        result = FasihPrepHelper.tanweenPost(result);
        if (pausalEnding && !PausePunctuationHelper.isSuppressSukunActive()) {
            result = FasihPrepHelper.tanweenPost(FasihPrepHelper.pausalEnding(result));
        }
        return FasihPrepHelper.markWasl(formatFlagMicroBreak(result));
    }

    /** Diacritizes the name of a single symbol unless it already has diacritics. */
    public static String maybeDiacritizeSingleSymbol(RHVoiceService service, String name) {
        if (name == null || name.isEmpty() || hasAnyArabicDiacritic(name)) {
            return null;
        }
        boolean[] flags = readDiacritizeFlags(service);
        return diacritizeArabicText(service, name, flags[0], flags[1]);
    }

    /** Replaces emoji in a chunk and diacritizes the result if it became Arabic. */
    public static String replaceAndDiacritizeArabicEmojiChunk(RHVoiceService service, String text) {
        if (text == null || !hasEmoji(text)) {
            return text;
        }
        String replaced = replaceEmojis(text);
        if (replaced != null && !replaced.equals(text) && BilingualHelper.hasArabic(replaced)) {
            boolean[] flags = readDiacritizeFlags(service);
            return diacritizeArabicText(service, replaced, flags[0], flags[1]);
        }
        return replaced != null ? replaced : text;
    }

    /**
     * A chunk without Arabic letters but with emoji: when the emoji are read in
     * Arabic, replace them with their names and diacritize.
     */
    public static String processStandaloneEmojiInMixed(RHVoiceService service, String text,
                                                       boolean diacritize, boolean pausalEnding) {
        if (text == null || text.isEmpty() || !hasEmoji(text) || BilingualHelper.hasLatin(text)) {
            return text;
        }
        boolean readEmojis = true;
        String emojiVoice = AUTO;
        if (service != null) {
            try {
                SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(service);
                readEmojis = prefs.getBoolean("read_emojis", true);
                emojiVoice = prefs.getString("voice_for_emojis", AUTO);
            } catch (Throwable t) {
                emojiVoice = AUTO;
            }
        }
        if (!readEmojis || !AUTO.equalsIgnoreCase(emojiVoice)
                || PausePunctuationHelper.shouldPreferSecondaryEmoji(text)) {
            return text;
        }
        if (service != null) {
            String voice = VoiceSelectorHelper.resolveVoice(service, null);
            if (voice != null) {
                try {
                    if (!voice.isEmpty() && !BilingualHelper.isArabicVoice(service, voice)) {
                        return text;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        String replaced = replaceEmojis(text);
        if (replaced != null && BilingualHelper.hasArabic(replaced)) {
            return diacritizeArabicText(service, replaced, diacritize, pausalEnding);
        }
        return text;
    }

    /** Reads {diacritize_arabic, pause_sukoon}; both default to true. */
    private static boolean[] readDiacritizeFlags(Context context) {
        boolean diacritize = true;
        boolean pausalEnding = true;
        if (context != null) {
            try {
                SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
                diacritize = prefs.getBoolean("diacritize_arabic", true);
                pausalEnding = prefs.getBoolean("pause_sukoon", true);
            } catch (Throwable ignored) {
            }
        }
        return new boolean[]{diacritize, pausalEnding};
    }
}
