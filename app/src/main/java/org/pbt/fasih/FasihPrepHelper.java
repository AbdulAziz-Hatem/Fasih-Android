package org.pbt.fasih;

import android.content.Context;
import android.preference.PreferenceManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Arabic text preparation taken over from the Fasih NVDA add-on: hamza and alif clean-up,
 * sun letters after "al", tanween handling around the diacritizer, pausal endings (sukoon at the
 * end of a sentence), and protection of Latin words while Arabic text is processed.
 */
public final class FasihPrepHelper {
    private static final String LAT_ALPHA = "A-Za-z\\u00C0-\\u00D6\\u00D8-\\u00F6\\u00F8-\\u024F\\u1E00-\\u1EFF";
    private static final char SHADDA = '\u0651';
    private static final Pattern PAT_COMB_ALIF_INIT = Pattern.compile("(?<![ء-يٱ])((?:[وفبكل][َِ]?)?(?:الْ?)?)ا([ً-ْٰ]*)([ٕٓٔ])");
    private static final Pattern PAT_COMB_HAMZA_STRAY = Pattern.compile("[ٕٓٔ]");
    private static final Pattern PAT_QURAN_OR_STRAY_MARKS = Pattern.compile("[ؐ-ؚٓ-ٟۖ-ۭ]");
    private static final Pattern PAT_SUN_LAM_SUKUN = Pattern.compile("(?<![ء-ي])((?:[وفبك][َِ]?)?(?:[اٱ]َ?ل|لِ?ل))ْ([تثدذرزسشصضطظلن])([ً-ْ]*)");
    private static final Pattern PAT_ORPHAN_MARKS = Pattern.compile("(^|(?<=[^ء-يٱً-ْٰ]))[ً-ْٰ]+");
    // The word is taken whole (possessive) and only from its first letter: the end test can only
    // succeed where the word ends, so this finds the same words without retrying inside each word.
    private static final Pattern PAT_END_WORD = Pattern.compile("(?<![ء-يٱ])([ء-يٱ][ء-يٱً-ْٰ]*+)(?=\\s*[)\\]}\"»']*(?:[.!?؟۔\\n]|[,،؛:!\\-_…]*\\s*$))");
    private static final Pattern PAT_WAQF_TAN_FATHA = Pattern.compile("(ًا|اً|ًى|ىً|ً)$");
    private static final Pattern PAT_WAQF_TA_MARBUTA = Pattern.compile("ة[ً-ْٰ]*$");
    private static final Pattern PAT_WAQF_END_MARKS = Pattern.compile("[ً-ْٰ]+$");
    private static final Pattern PAT_TAN_AFTER_ALIF = Pattern.compile("اً");
    private static final Pattern PAT_ALIF_FATHA = Pattern.compile("([ب-ي])اَ");
    private static final Pattern PAT_ALIF_HAMZA_KASRA_WRONG = Pattern.compile("إ[ً-ُْ]+");
    private static final Pattern PAT_ALIF_HAMZA_BARE = Pattern.compile("إ(?![\\u0650])");
    private static final Pattern PAT_INIT_ALEF_HAMZA_ABOVE_BARE = Pattern.compile("(?<![ء-يٱ])((?:الْ?)?)أ(?![ً-ْ])");
    private static final Pattern PAT_FATHA_TAN = Pattern.compile("َ+(?=[اى]?ً)|(?<=ً)َ+");
    private static final Pattern PAT_DUP_MARK = Pattern.compile("([ً-ْ])\\1+");
    private static final Pattern PAT_LONE_TAN_WORD = Pattern.compile("([ً-ٍ])(ا|ى)?([^ء-ي]*)$");
    private static final Pattern PAT_RESTORE_TAN_TAIL = Pattern.compile("[ً-ِ]?(ا|ى)?([^ء-يً-ْ]*)$");
    private static final Pattern PAT_ALL_AR_MARKS = Pattern.compile("[ً-ْ]");
    private static final Pattern PAT_LATIN_ISLAND = Pattern.compile("(?:\\d+(?:[.,:]\\d+)*[ \\t]*)?[A-Za-z\\u00C0-\\u00D6\\u00D8-\\u00F6\\u00F8-\\u024F\\u1E00-\\u1EFF][A-Za-z\\u00C0-\\u00D6\\u00D8-\\u00F6\\u00F8-\\u024F\\u1E00-\\u1EFF0-9@._+\\-/'\\u2019&#%]*(?:[ \\t]*[.,:;!?]?[ \\t]+(?=[A-Za-z\\u00C0-\\u00D6\\u00D8-\\u00F6\\u00F8-\\u024F\\u1E00-\\u1EFF0-9])(?:\\d+(?:[.,:]\\d+)*|[A-Za-z\\u00C0-\\u00D6\\u00D8-\\u00F6\\u00F8-\\u024F\\u1E00-\\u1EFF][A-Za-z\\u00C0-\\u00D6\\u00D8-\\u00F6\\u00F8-\\u024F\\u1E00-\\u1EFF0-9@._+\\-/'\\u2019&#%]*))*");
    private static final Pattern PAT_SEC_NUMS = Pattern.compile("[0-9\\u0660-\\u0669]+(?:[.,:/][0-9\\u0660-\\u0669]+)*");
    private static final Pattern PAT_PUA = Pattern.compile("[\ue000-\ue7ff]");
    private static final Pattern PAT_PLAIN_AR_WORD_3PLUS = Pattern.compile("[ء-يً-ْٰ]{3,}");
    private static final Pattern PAT_ANY_AR_MARKS = Pattern.compile("[ً-ْٰ]");
    private static String joinBySpace(String[] words) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            if (i > 0) {
                out.append(' ');
            }
            out.append(words[i]);
        }
        return out.toString();
    }

    /** Private-use characters stand for protected Latin words while Arabic text is processed. */
    private static final char PROTECTED_BASE = '\ue000';

    /** Default-dictionary entries Fasih reads with its own currency rules instead. */
    private static final Set<String> SKIP_CP = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "AED", "SAR", "USD", "ج.م", "د.إ", "د.ك", "ر.س",
            // An ellipsis in running text is a pause; its name is read only on its own.
            "...")));
    public static final Map<String, String> FASIH_EXTRA_WORDS = new HashMap<>();

    private FasihPrepHelper() {
    }

    /** A default-dictionary entry as Fasih uses it, or null when Fasih handles that key itself. */
    public static String adaptDefaultDictEntry(String key, String reading) {
        if (key == null || reading == null) {
            return null;
        }
        String trimmed = key.trim();
        if (SKIP_CP.contains(trimmed) || SKIP_CP.contains(trimmed.toUpperCase(Locale.ROOT))) {
            return null;
        }
        return fixSplit(key, reading);
    }

    /** Hook for extra word rules; Fasih currently adds none. */
    public static void addFasihExtraWordRules(Map<String, String> rules, List<Map.Entry<String, String>> toCompile) {
    }

    /** A fatha written on the alif goes on the letter before it: "بَا" instead of "باَ". */
    public static String alifFatha(String text) {
        return text == null || text.isEmpty() ? text : PAT_ALIF_FATHA.matcher(text).replaceAll("$1\u064Eا");
    }

    private static final String ARABIC_MARKS = "[\\u064B-\\u065F\\u0670\\u0640]";

    private static boolean isArabicBlockChar(char c) {
        return (c >= '؀' && c <= 'ۿ') || c == 'ٰ' || c == 'ٱ';
    }

    /** Letters that are often written interchangeably, as a regex class. */
    private static String letterClass(char c) {
        switch (c) {
            case 'ا': // ا
            case 'ٱ': // ٱ
                return "[اٱ]";
            case 'أ': // أ
                return "[أا]";
            case 'إ': // إ
                return "[إا]";
            case 'آ': // آ
                return "[آ]";
            case 'ه': // ه
                return "[ه]";
            case 'ة': // ة
                return "[ة]";
            case 'ي': // ي
            case 'ى': // ى
                return "[يى]";
            case 'و': // و
            case 'ؤ': // ؤ
                return "[وؤ]";
            case 'ئ': // ئ
            case 'ء': // ء
                return "[ئء]";
            default:
                return Pattern.quote(String.valueOf(c));
        }
    }

    /**
     * Builds a whole-word pattern for a dictionary key that ignores diacritics
     * and tatweel and tolerates common hamza / alif / yaa spelling variants.
     */
    public static Pattern buildFlexibleRegexFasih(String key) {
        if (key == null || key.trim().isEmpty()) {
            return null;
        }
        String bare = key.trim().replaceAll(ARABIC_MARKS, "");
        if (bare.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        boolean arabic;
        char first = bare.charAt(0);
        if (isArabicBlockChar(first)) {
            sb.append("(?<![\\u0621-\\u064A\\u0670\\u0671\\u064B-\\u065F\\u0640])");
            arabic = true;
        } else {
            if (Character.isLetterOrDigit(first) || first == '_') {
                sb.append("(?<![a-zA-Z0-9_])");
            }
            arabic = false;
        }
        for (int i = 0; i < bare.length(); i++) {
            char c = bare.charAt(i);
            if (c == ' ') {
                sb.append("\\s+");
            } else if (c >= '؀' && c <= 'ۿ') {
                sb.append(letterClass(c)).append(ARABIC_MARKS).append('*');
                arabic = true;
            } else {
                sb.append(Pattern.quote(String.valueOf(c)));
            }
        }
        char last = bare.charAt(bare.length() - 1);
        if (isArabicBlockChar(last)) {
            sb.append("(?!").append(ARABIC_MARKS).append("*[\\u0621-\\u064A\\u0670\\u0671])");
        } else if (Character.isLetterOrDigit(last) || last == '_') {
            sb.append("(?![a-zA-Z0-9_])");
        }
        try {
            // Latin-only keys match case-insensitively.
            return Pattern.compile(sb.toString(), arabic ? 0 : Pattern.CASE_INSENSITIVE);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Combining hamzas written on a bare alif at the start of a word become the proper letter
     * (ا + hamza below → إِ, + madda → آ, + hamza above → أ); any other stray ones are dropped.
     */
    public static String cleanCombiningHamzas(String text) {
        if (text == null || text.isEmpty() || !hasCombiningHamza(text)) {
            return text;
        }
        Matcher m = PAT_COMB_ALIF_INIT.matcher(text);
        if (m.find()) {
            StringBuffer out = new StringBuffer(text.length() + 4);
            do {
                String prefix = m.group(1);
                String marks = m.group(2);
                char hamza = m.group(3).charAt(0);
                String replacement;
                if (hamza == '\u0655') {
                    replacement = prefix + "إِ";             // hamza below: its kasra replaces the marks
                } else if (hamza == '\u0653') {
                    replacement = prefix + "آ";              // madda
                } else {
                    replacement = prefix + "أ" + marks;      // hamza above keeps the marks
                }
                m.appendReplacement(out, Matcher.quoteReplacement(replacement));
            } while (m.find());
            m.appendTail(out);
            text = out.toString();
        }
        return PAT_COMB_HAMZA_STRAY.matcher(text).replaceAll("");
    }

    /**
     * Diacritizes one chunk when diacritization is on: lone tanween is taken out first (the model
     * would otherwise drop it), the model's output is merged with the user's own diacritics, and
     * the add-on's corrections are applied.
     */
    public static String diacritizeChunk(Context context, ArabicDiacritizer diacritizer, String text) {
        if (text == null) {
            return null;
        }
        if (context != null) {
            try {
                if (!PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext())
                        .getBoolean("diacritize_arabic", true)) {
                    return text;
                }
            } catch (Throwable ignored) {
            }
        }
        if (text.trim().length() > 2 && diacritizer != null && !SpeechRequests.isStale()) {
            try {
                String input = tanweenPre(text);
                List<String> loneTanween = new ArrayList<>();
                String diacritized = diacritizer.diacritizeWhole(stripLoneTanween(input, loneTanween));
                if (diacritized != null && !diacritized.trim().isEmpty()) {
                    String merged = ArabicDiacritizer.mergeUserDiacritics(input, restoreTanween(diacritized, loneTanween));
                    String fixed = cleanCombiningHamzas(ArabicTextNormalizer.restoreHamza(input, merged));
                    fixed = ArabicTextNormalizer.fixNaaPronoun(input, fixed);
                    fixed = ArabicTextNormalizer.dedupeTanween(fixed);
                    fixed = ArabicTextNormalizer.fixBareHamzaVowel(fixed);
                    fixed = ArabicTextNormalizer.swapTanweenFathaAlif(fixed);
                    text = tanweenPost(fixed);
                }
            } catch (Exception ignored) {
                // The text is spoken undiacritized rather than not at all.
            }
        }
        return ArabicSymbolHelper.fixPostDiacritizerNumbers(text);
    }

    private static boolean hasCombiningHamza(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\u0653' || c == '\u0654' || c == '\u0655') {
                return true;
            }
        }
        return false;
    }

    /** Gives إ its kasra and a word-initial أ a fatha when they have none. */
    public static String ensureHamzaVowels(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        if (text.indexOf('\u0625') >= 0) {
            text = PAT_ALIF_HAMZA_KASRA_WRONG.matcher(text).replaceAll("إِ");
            text = PAT_ALIF_HAMZA_BARE.matcher(text).replaceAll("إِ");
        }
        return text.indexOf('\u0623') >= 0 ? PAT_INIT_ALEF_HAMZA_ABOVE_BARE.matcher(text).replaceAll("$1أَ") : text;
    }

    /**
     * When a one-word Arabic key is read as several words, the reading's parts are joined back
     * into one word except before "ال" and Latin words: "عبدالله" → "عبد الله" is kept apart,
     * a split such as "مست شفى" is not.
     */
    public static String fixSplit(String key, String reading) {
        if (key == null || reading == null) {
            return reading;
        }
        String trimmedKey = key.trim();
        String trimmedReading = reading.trim();
        if (trimmedKey.indexOf(' ') >= 0 || trimmedReading.indexOf(' ') < 0
                || !PAT_PLAIN_AR_WORD_3PLUS.matcher(trimmedKey).matches()) {
            return reading;
        }
        String[] parts = reading.split(" ");
        StringBuilder out = new StringBuilder(parts[0]);
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i];
            String bare = PAT_ANY_AR_MARKS.matcher(part).replaceAll("");
            boolean keepApart = bare.isEmpty() || bare.startsWith("ال") || bare.startsWith("ٱل")
                    || (bare.charAt(0) >= 'A' && bare.charAt(0) <= 'Z')
                    || (bare.charAt(0) >= 'a' && bare.charAt(0) <= 'z');
            if (keepApart) {
                out.append(' ');
            }
            out.append(part);
        }
        return out.toString();
    }

    /** Kept for callers of the add-on's interface; diacritization is not rejected. */
    public static boolean isMalformedDiacritization(String text) {
        return false;
    }

    public static String markWasl(String text) {
        return text == null || text.isEmpty() ? text : normalizePrep(text);
    }

    /**
     * Clean-up before speech: Quranic and stray marks, tatweel, the shadda of a sun letter after
     * "al" (الشَّمس), marks without a letter, and hamza vowels.
     */
    public static String normalizePrep(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = PAT_QURAN_OR_STRAY_MARKS.matcher(cleanCombiningHamzas(text)).replaceAll("");
        if (out.indexOf('\u0640') >= 0) {
            out = out.replace("\u0640", "");
        }
        Matcher m = PAT_SUN_LAM_SUKUN.matcher(out);
        if (m.find()) {
            StringBuffer buffer = new StringBuffer();
            do {
                String marks = m.group(3);
                if (marks.indexOf(SHADDA) < 0) {
                    marks = SHADDA + marks;
                }
                m.appendReplacement(buffer, Matcher.quoteReplacement(m.group(1) + m.group(2) + marks));
            } while (m.find());
            m.appendTail(buffer);
            out = buffer.toString();
        }
        return ensureHamzaVowels(PAT_ORPHAN_MARKS.matcher(out).replaceAll(""));
    }

    /** The last word of each sentence ends in sukoon (pausal form), unless that is switched off. */
    public static String pausalEnding(String text) {
        if (text == null || text.isEmpty() || PausePunctuationHelper.isSuppressSukunActive()) {
            return text;
        }
        Matcher m = PAT_END_WORD.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuffer out = new StringBuffer();
        do {
            m.appendReplacement(out, Matcher.quoteReplacement(pausalWord(m.group(1))));
        } while (m.find());
        m.appendTail(out);
        return out.toString();
    }

    /** The full preparation of a short request (a word, a letter, a label) spoken in one piece. */
    public static String processSingleFallback(Context context, ArabicDiacritizer diacritizer, String text,
                                               boolean singleCharRequest) {
        if (text == null) {
            return null;
        }
        String expanded = KeyboardDiacriticHelper.expandInSsmlOrContext(UserDictEngine.prepareForPreprocessing(text));
        if (singleCharRequest) {
            String name = ArabicTextNormalizer.getSingleCharName(expanded);
            if (name != null && !name.isEmpty()) {
                return markWasl(pausalEnding(alifFatha(name)));
            }
        }
        String normalized = ArabicTextNormalizer.normalize(
                separateAbd(EmojiPipelineHelper.replaceEmojisIfEnabled(context, expanded)), singleCharRequest);
        if (ArabicTextNormalizer.isPreDiacritizedSpelling(normalized)) {
            return markWasl(normalized);
        }
        boolean pauseSukoon = true;
        if (context != null) {
            try {
                pauseSukoon = PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext())
                        .getBoolean("pause_sukoon", true);
            } catch (Throwable ignored) {
            }
        }
        if (containsArabicBlock(normalized)) {
            normalized = diacritizeChunk(context, diacritizer, normalized);
        }
        String out = tanweenPost(normalized);
        if (pauseSukoon) {
            out = tanweenPost(pausalEnding(out));
        }
        return markWasl(out);
    }

    private static boolean containsArabicBlock(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u0600' && c <= '\u06FF') {
                return true;
            }
        }
        return false;
    }

    /**
     * Replaces Latin words (and, for the secondary voice, numbers) by private-use placeholders so
     * Arabic processing leaves them alone; {@link #unprotectLatin} puts them back. Private-use
     * characters already in the text cannot be spoken and would be mistaken for placeholders, so
     * they are removed first.
     */
    public static String protectLatin(String text, String mode, List<String> store) {
        if (text == null || text.isEmpty() || "arabic".equalsIgnoreCase(mode)) {
            return text;
        }
        String out = PAT_PUA.matcher(text).replaceAll("");
        out = protect(out, PAT_LATIN_ISLAND, store);
        if ("secondary".equalsIgnoreCase(mode)) {
            out = protect(out, PAT_SEC_NUMS, store);
        }
        return out;
    }

    private static String protect(String text, Pattern pattern, List<String> store) {
        Matcher m = pattern.matcher(text);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            store.add(m.group());
            char placeholder = (char) (PROTECTED_BASE + store.size() - 1);
            m.appendReplacement(out, Matcher.quoteReplacement(String.valueOf(placeholder)));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Puts back what {@link #protectLatin} replaced. */
    public static String unprotectLatin(String text, List<String> store) {
        if (text == null || store == null || store.isEmpty()) {
            return text;
        }
        Matcher m = PAT_PUA.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuffer out = new StringBuffer();
        do {
            int index = m.group().charAt(0) - PROTECTED_BASE;
            String original = index >= 0 && index < store.size() ? store.get(index) : "";
            m.appendReplacement(out, Matcher.quoteReplacement(original));
        } while (m.find());
        m.appendTail(out);
        return out.toString();
    }

    /** Kept for callers of the add-on's interface; words are not rejected. */
    public static String rejectMalformedWords(String original, String diacritized) {
        return diacritized;
    }

    /** Puts back the tanween {@link #stripLoneTanween} took out ("index:mark" entries). */
    public static String restoreTanween(String text, List<String> removed) {
        if (text == null || removed == null || removed.isEmpty()) {
            return text;
        }
        String[] words = text.split(" ", -1);
        for (String entry : removed) {
            int colon = entry.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            int index = Integer.parseInt(entry.substring(0, colon));
            String tanween = entry.substring(colon + 1);
            if (index < 0 || index >= words.length) {
                continue;
            }
            String word = words[index];
            Matcher m = PAT_RESTORE_TAN_TAIL.matcher(word);
            if (m.find()) {
                words[index] = word.substring(0, m.start()) + tanween
                        + (m.group(1) != null ? m.group(1) : "") + (m.group(2) != null ? m.group(2) : "");
            }
        }
        return joinBySpace(words);
    }

    /** Kept for callers of the add-on's interface: "عبد" compounds are not split. */
    public static String separateAbd(String text) {
        return text;
    }

    /**
     * Takes out tanween that is the only mark of its word (the model tends to drop or misplace
     * it); each removal is recorded as "index:mark" in {@code removed}.
     */
    public static String stripLoneTanween(String text, List<String> removed) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String[] words = text.split(" ", -1);
        for (int i = 0; i < words.length; i++) {
            String word = words[i];
            Matcher m = PAT_LONE_TAN_WORD.matcher(word);
            if (!m.find() || countMarks(word, 2) != 1) {
                continue;
            }
            words[i] = word.substring(0, m.start()) + (m.group(2) != null ? m.group(2) : "")
                    + (m.group(3) != null ? m.group(3) : "");
            if (removed != null) {
                removed.add(i + ":" + m.group(1));
            }
        }
        return joinBySpace(words);
    }

    /** The number of Arabic marks in {@code word}, counting no further than {@code limit}. */
    private static int countMarks(String word, int limit) {
        Matcher m = PAT_ALL_AR_MARKS.matcher(word);
        int count = 0;
        while (count < limit && m.find()) {
            count++;
        }
        return count;
    }

    /** Tanween written the add-on's way: fathatan before the alif, no doubled or extra fathas. */
    public static String tanweenPost(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = ensureHamzaVowels(FasihTextExt.stripAlifMarks(alifFatha(cleanCombiningHamzas(text))));
        if (out.indexOf('\u064B') >= 0) {                  // both need a tanween fatha
            out = PAT_TAN_AFTER_ALIF.matcher(out).replaceAll("\u064Bا");
            out = PAT_FATHA_TAN.matcher(out).replaceAll("");
        }
        return PAT_DUP_MARK.matcher(out).replaceAll("$1");
    }

    /** "اً" → "ًا" before diacritization. */
    public static String tanweenPre(String text) {
        return text == null || text.isEmpty() ? text : PAT_TAN_AFTER_ALIF.matcher(text).replaceAll("\u064Bا");
    }

    /** The pausal form of a word: tanween fatha stays, ة loses its marks, other end marks go (shadda stays). */
    private static String pausalWord(String word) {
        if (PAT_WAQF_TAN_FATHA.matcher(word).find()) {
            return word;
        }
        if (PAT_WAQF_TA_MARBUTA.matcher(word).find()) {
            return PAT_WAQF_TA_MARBUTA.matcher(word).replaceAll("ة");
        }
        Matcher m = PAT_WAQF_END_MARKS.matcher(word);
        if (!m.find()) {
            return word;
        }
        String marks = m.group();
        StringBuilder kept = new StringBuilder(marks.length());
        for (int i = 0; i < marks.length(); i++) {
            if (marks.charAt(i) == SHADDA) {
                kept.append(SHADDA);
            }
        }
        return word.substring(0, m.start()) + kept;
    }
}
