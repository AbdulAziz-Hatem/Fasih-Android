package org.pbt.fasih;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads symbols and punctuation according to the punctuation level the user chose.
 *
 * <ul>
 *   <li><b>None</b>: no symbol is named; symbols the engine might read are removed, and a mention
 *       or hashtag is read as its word ("@ahmed" → "ahmed").</li>
 *   <li><b>Some</b> (default): symbols such as # @ & * + = / are named. A symbol attached to a
 *       word is named in that word's language ("@ahmed" → "at ahmed", "#رمضان_كريم" →
 *       "هاشتاغ رمضان كريم"); one standing alone is named in Arabic. Punctuation only pauses.</li>
 *   <li><b>Most</b>: brackets, quotation marks and dashes are named too.</li>
 *   <li><b>All</b>: sentence punctuation (. , ? ! : ;) is named as well. It still pauses.</li>
 * </ul>
 *
 * C#, F# and C++ are read the way programmers say them at every level. URLs, e-mail addresses,
 * phone numbers and symbols between digits (dates, times, decimals, arithmetic, which have their
 * own readers) are left untouched. When the secondary voice has its own settings, symbols named
 * in a Latin-script word follow the secondary voice's level.
 */
public final class SymbolReadingHelper {

    public static final String PREF_LEVEL = "punctuation_level";
    public static final String PREF_SECONDARY_LEVEL = "sec_punctuation_level";

    public static final int LEVEL_NONE = 0;
    public static final int LEVEL_SOME = 1;
    public static final int LEVEL_MOST = 2;
    public static final int LEVEL_ALL = 3;
    /** Stored values, in level order. */
    public static final String[] LEVEL_VALUES = {"none", "some", "most", "all"};
    public static final String DEFAULT_LEVEL = "some";

    private SymbolReadingHelper() {
    }

    /** Named from "some" up. */
    private static final String SYMBOLS = "#@&*+=~|^\\/<>_";
    /** Named from "most" up. */
    private static final String BRACKETS_AND_QUOTES = "()[]{}\"«»“”„–—-";
    /** Named at "all". */
    private static final String SENTENCE_PUNCTUATION = ".,?!:;،؛؟…";

    private static final Pattern PROTECTED = Pattern.compile(
            "(?i)\\b(?:https?://|ftp://|www\\.)\\S+|[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+"
                    + "|" + PhoneNumberHelper.MARK_START + "[^" + PhoneNumberHelper.MARK_END + "]*"
                    + PhoneNumberHelper.MARK_END);
    private static final Pattern PROGRAMMING = Pattern.compile("(?<![\\p{L}\\p{N}_])([CFJcfj])(#|\\+\\+)(?![\\p{L}\\p{N}_+#])");
    private static final Pattern MENTION = Pattern.compile("(?<![\\p{L}\\p{N}_@#])([@#])([\\p{L}\\p{M}][\\p{L}\\p{M}\\p{N}_]*)");

    /** Reads the levels from the settings and applies them. */
    public static String apply(Context context, String text) {
        int primary = LEVEL_SOME;
        int secondary = LEVEL_SOME;
        if (context != null) {
            try {
                SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
                primary = levelOf(prefs.getString(PREF_LEVEL, DEFAULT_LEVEL));
                // As on the settings screens: separate only when a secondary voice is installed.
                boolean separate = prefs.getBoolean("use_bilingual", true)
                        && prefs.getBoolean("separate_secondary_settings", false)
                        && !VoiceCatalog.getInstalledSecondaryVoices(context).isEmpty();
                secondary = separate ? levelOf(prefs.getString(PREF_SECONDARY_LEVEL, DEFAULT_LEVEL)) : primary;
            } catch (Throwable ignored) {
            }
        }
        return apply(text, primary, secondary);
    }

    /** The level for a stored value; unknown values mean the default. */
    public static int levelOf(String value) {
        for (int i = 0; i < LEVEL_VALUES.length; i++) {
            if (LEVEL_VALUES[i].equals(value)) {
                return i;
            }
        }
        return LEVEL_SOME;
    }

    /**
     * Returns {@code text} with symbols read at the given levels, or the same object when there is
     * nothing to do. {@code secondaryLevel} applies to symbols named in a Latin-script word.
     */
    public static String apply(String text, int primaryLevel, int secondaryLevel) {
        int highest = Math.max(primaryLevel, secondaryLevel);
        if (text == null || text.isEmpty() || !containsHandled(text, highest)) {
            return text;
        }
        Levels levels = new Levels(primaryLevel, secondaryLevel);
        StringBuilder out = new StringBuilder(text.length() + 32);
        Matcher protectedMatcher = PROTECTED.matcher(text);
        int pos = 0;
        while (protectedMatcher.find()) {
            out.append(readSegment(text, pos, protectedMatcher.start(), levels));
            out.append(protectedMatcher.group());
            pos = protectedMatcher.end();
        }
        out.append(readSegment(text, pos, text.length(), levels));
        String result = out.toString();
        return result.equals(text) ? text : result;
    }

    private static final class Levels {
        final int primary;
        final int secondary;

        Levels(int primary, int secondary) {
            this.primary = primary;
            this.secondary = secondary;
        }

        int forScript(Script script) {
            return script == Script.LATIN ? secondary : primary;
        }
    }

    /** The lowest level at which {@code c} is named, or -1 when it is never named. */
    private static int levelNeeded(char c) {
        if (SYMBOLS.indexOf(c) >= 0) {
            return LEVEL_SOME;
        }
        if (BRACKETS_AND_QUOTES.indexOf(c) >= 0) {
            return LEVEL_MOST;
        }
        if (SENTENCE_PUNCTUATION.indexOf(c) >= 0) {
            return LEVEL_ALL;
        }
        return -1;
    }

    private static boolean containsHandled(String text, int highestLevel) {
        for (int i = 0; i < text.length(); i++) {
            int needed = levelNeeded(text.charAt(i));
            // At "none" the symbols are still looked at: they are removed.
            if (needed == LEVEL_SOME || needed > 0 && needed <= highestLevel) {
                return true;
            }
        }
        return false;
    }

    /** Reads text[start, end); the characters around it decide spacing and language at its edges. */
    private static String readSegment(String text, int start, int end, Levels levels) {
        String segment = text.substring(start, end);
        if (segment.isEmpty()) {
            return segment;
        }
        char prevChar = start > 0 ? text.charAt(start - 1) : ' ';
        char nextChar = end < text.length() ? text.charAt(end) : ' ';
        // 1. C#, F#, C++ (names, not punctuation: read at every level)
        Matcher m = PROGRAMMING.matcher(segment);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String name = m.group(1).toUpperCase(Locale.ROOT)
                    + ("#".equals(m.group(2)) ? " sharp" : " plus plus");
            m.appendReplacement(sb, Matcher.quoteReplacement(name));
        }
        m.appendTail(sb);
        segment = sb.toString();

        // 2. @mention and #hashtag
        m = MENTION.matcher(segment);
        sb = new StringBuffer();
        while (m.find()) {
            String symbol = m.group(1);
            String word = m.group(2);
            Script script = scriptOf(word);
            String spokenWord = "#".equals(symbol) ? word.replace('_', ' ').trim() : word;
            String replacement;
            if (levels.forScript(script) == LEVEL_NONE) {
                replacement = spokenWord;
            } else {
                String name = "@".equals(symbol) ? mentionWord(script) : hashtagWord(script);
                replacement = name == null ? m.group() : name + " " + spokenWord;
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        segment = sb.toString();

        // 3. Remaining symbols and punctuation, one by one
        StringBuilder out = new StringBuilder(segment.length() + 16);
        // Stands for the text before the segment, so a name never sticks to it.
        out.append(prevChar);
        int i = 0;
        while (i < segment.length()) {
            char c = segment.charAt(i);
            int needed = levelNeeded(c);
            if (needed < 0) {
                out.append(c);
                i++;
                continue;
            }
            // A run of dots is one ellipsis.
            int runEnd = i + 1;
            if (c == '.') {
                while (runEnd < segment.length() && segment.charAt(runEnd) == '.') {
                    runEnd++;
                }
            }
            String original = segment.substring(i, runEnd);
            char before = i > 0 ? segment.charAt(i - 1) : prevChar;
            char after = runEnd < segment.length() ? segment.charAt(runEnd) : nextChar;
            readSymbol(out, c, original, runEnd - i, before, after, segment, i, needed, levels);
            i = runEnd;
        }
        return out.substring(1);
    }

    private static void readSymbol(StringBuilder out, char c, String original, int runLength, char before, char after,
                                   String segment, int index, int needed, Levels levels) {
        if (isNumberPart(c, segment, index, before, after) || isWordInternal(c, before, after)
                || isUnitRate(c, segment, index)) {
            out.append(original);                                // read with the number or the word
            return;
        }
        boolean alone = Character.isWhitespace(before) && Character.isWhitespace(after);
        Script script;
        if (alone) {
            script = Script.ARABIC;                              // standing alone: Arabic name
        } else if (Character.isLetter(after) && !isClosing(c)) {
            script = scriptOf(String.valueOf(after));
        } else if (Character.isLetter(before)) {
            script = scriptOf(String.valueOf(before));
        } else if (Character.isLetter(after)) {
            script = scriptOf(String.valueOf(after));
        } else {
            script = nearestLetterScript(segment, index);        // "at 10:30, then" → the sentence's language
        }
        int level = levels.forScript(script);

        if (level == LEVEL_NONE && needed == LEVEL_SOME) {
            // Removed so that the engine does not read it either.
            boolean spaceBefore = Character.isWhitespace(out.charAt(out.length() - 1));
            if (spaceBefore && Character.isWhitespace(after) && out.length() > 1) {
                out.setLength(out.length() - 1);                 // "a + b" → "a b"
            } else if (!spaceBefore && !Character.isWhitespace(after)) {
                out.append(' ');                                 // "x+y" → "x y"
            }
            return;
        }
        if (level < needed || !alone && needed == LEVEL_SOME && script == Script.OTHER
                || !alone && needed == LEVEL_SOME && !Character.isLetter(before) && !Character.isLetter(after)) {
            out.append(original);                                // only a pause, or left to the engine
            return;
        }
        String name = runLength > 1 || c == '…'
                ? (script == Script.LATIN ? "dot dot dot" : arabicName('…'))
                : script == Script.LATIN ? englishName(c) : script == Script.ARABIC ? arabicName(c) : null;
        if (name == null) {
            out.append(original);
            return;
        }
        if (needed == LEVEL_SOME) {
            appendName(out, name, after);                        // the name replaces the symbol
        } else {
            appendName(out, name, ' ');
            out.append(original);                                // the punctuation still pauses
        }
    }

    /** The script of the closest letter before {@code index} (else after it); Arabic when there is none. */
    private static Script nearestLetterScript(String segment, int index) {
        for (int i = index - 1; i >= 0; i--) {
            if (Character.isLetter(segment.charAt(i))) {
                return scriptOf(String.valueOf(segment.charAt(i)));
            }
        }
        for (int i = index + 1; i < segment.length(); i++) {
            if (Character.isLetter(segment.charAt(i))) {
                return scriptOf(String.valueOf(segment.charAt(i)));
            }
        }
        return Script.ARABIC;
    }

    /** Symbols that belong to a number: 5 + 3, 10/12, 3.5, 1,000, 10:30, 2020-01-05, -5. */
    private static boolean isNumberPart(char c, String segment, int index, char before, char after) {
        if (SENTENCE_PUNCTUATION.indexOf(c) >= 0) {
            // 3.5, 1,000, 10:30 have no spaces; "10, 20" is a list and the comma is punctuation.
            if (Character.isDigit(before) && Character.isDigit(after)) {
                return true;
            }
        } else if (isBetweenDigits(segment, index)) {
            return true;
        }
        if (c == '_' && (Character.isDigit(before) || Character.isDigit(after))) {
            return true;
        }
        // A minus sign or decimal point directly before a number.
        return (c == '-' || c == '.' || c == '+') && Character.isDigit(after) && !Character.isLetterOrDigit(before);
    }

    private static final Pattern UNIT_BEFORE_RATE = Pattern.compile("[0-9\\u0660-\\u0669\\u06F0-\\u06F9][ \\u00A0]?[كمغت]\\.بت?$");

    private static final Pattern LATIN_UNIT_BEFORE_RATE = Pattern.compile(
            "[0-9][ \\u00A0]?(?:[kKMG]B|[KMG]b|kb|[kKMG]bit|[KMG]o|m)$");
    private static final Pattern LATIN_UNIT_BEFORE_HOUR = Pattern.compile("[0-9][ \\u00A0]?km$");

    /**
     * The slash of a rate, read with its unit: "2 م.ب/ث" by the Arabic normalizer, "5 MB/s" and
     * "120 km/h" by the voice's own language.
     */
    private static boolean isUnitRate(char c, String segment, int index) {
        if (c != '/' || index + 1 >= segment.length()) {
            return false;
        }
        char next = segment.charAt(index + 1);
        if (next != 'ث' && next != 's' && next != 'h') {
            return false;
        }
        if (index + 2 < segment.length() && Character.isLetterOrDigit(segment.charAt(index + 2))) {
            return false;
        }
        String before = segment.substring(Math.max(0, index - 8), index);
        if (next == 'ث') {
            return UNIT_BEFORE_RATE.matcher(before).find();
        }
        return (next == 's' ? LATIN_UNIT_BEFORE_RATE : LATIN_UNIT_BEFORE_HOUR).matcher(before).find();
    }

    /** Hyphens and apostrophe-like marks inside a word (well-known, e-mail) are not punctuation. */
    private static boolean isWordInternal(char c, char before, char after) {
        return c == '-' && Character.isLetterOrDigit(before) && Character.isLetterOrDigit(after);
    }

    private static boolean isClosing(char c) {
        return ")]}»”".indexOf(c) >= 0 || SENTENCE_PUNCTUATION.indexOf(c) >= 0;
    }

    private static void appendName(StringBuilder out, String name, char next) {
        if (out.length() > 0 && !Character.isWhitespace(out.charAt(out.length() - 1))) {
            out.append(' ');
        }
        out.append(name);
        if (!Character.isWhitespace(next)) {
            out.append(' ');
        }
    }

    /** Digits on both sides, spaces allowed in between (5 + 3, 10/12, 3*4). */
    private static boolean isBetweenDigits(String s, int index) {
        int left = index - 1;
        while (left >= 0 && s.charAt(left) == ' ') {
            left--;
        }
        int right = index + 1;
        while (right < s.length() && (s.charAt(right) == ' ' || s.charAt(right) == s.charAt(index) && s.charAt(right) == '.')) {
            right++;
        }
        return left >= 0 && right < s.length() && Character.isDigit(s.charAt(left)) && Character.isDigit(s.charAt(right));
    }

    private enum Script { ARABIC, LATIN, CYRILLIC, OTHER }

    private static Script scriptOf(String word) {
        for (int i = 0; i < word.length(); i++) {
            Character.UnicodeScript script = Character.UnicodeScript.of(word.codePointAt(i));
            if (script == Character.UnicodeScript.ARABIC) {
                return Script.ARABIC;
            }
            if (script == Character.UnicodeScript.LATIN) {
                return Script.LATIN;
            }
            if (script == Character.UnicodeScript.CYRILLIC) {
                return Script.CYRILLIC;
            }
            if (Character.isLetter(word.codePointAt(i))) {
                return Script.OTHER;
            }
        }
        return Script.OTHER;
    }

    private static String mentionWord(Script script) {
        switch (script) {
            case ARABIC: return "آت";
            case LATIN: return "at";
            case CYRILLIC: return "собака";
            default: return null;
        }
    }

    private static String hashtagWord(Script script) {
        switch (script) {
            case ARABIC: return "هاشتاغ";
            case LATIN: return "hashtag";
            case CYRILLIC: return "хэштег";
            default: return null;
        }
    }

    /** The name the default dictionary gives the symbol (the same one heard when typing it), else ours. */
    private static String arabicName(char c) {
        try {
            String name = DictionaryManager.getSymbols().get(String.valueOf(c));
            if (name != null && !name.trim().isEmpty()) {
                return name.trim();
            }
        } catch (Throwable ignored) {
        }
        switch (c) {
            case '#': return "مُرَبَّع";
            case '@': return "آت";
            case '&': return "عَلَامَةُ الْعَطْف";
            case '*': return "نَجْمَة";
            case '+': return "زَائِد";
            case '=': return "يُسَاوِي";
            case '~': return "عَلَامَةُ التَّقْرِيب";
            case '|': return "خَطٌّ عَمُودِيّ";
            case '^': return "عَلَامَةُ الْأُسّ";
            case '\\': return "شَرْطَةٌ مَائِلَةٌ عَكْسِيَّة";
            case '/': return "شَرْطَةٌ مَائِلَة";
            case '<': return "أَصْغَرُ مِنْ";
            case '>': return "أَكْبَرُ مِنْ";
            case '_': return "شَرْطَةٌ سُفْلِيَّة";
            case '(': return "قَوْسٌ مَفْتُوح";
            case ')': return "قَوْسٌ مُغْلَق";
            case '[': return "قَوْسٌ مَعْقُوفٌ مَفْتُوح";
            case ']': return "قَوْسٌ مَعْقُوفٌ مُغْلَق";
            case '{': return "حَاصِرَةٌ مَفْتُوحَة";
            case '}': return "حَاصِرَةٌ مُغْلَقَة";
            case '"': return "عَلَامَةُ تَنْصِيص";
            case '«': case '“': case '„': return "فَتْحُ تَنْصِيص";
            case '»': case '”': return "إِغْلَاقُ تَنْصِيص";
            case '-': return "شَرْطَة";
            case '–': return "شَرْطَةٌ قَصِيرَة";
            case '—': return "شَرْطَةٌ طَوِيلَة";
            case '.': return "نُقْطَة";
            case ',': case '،': return "فَاصِلَة";
            case '?': case '؟': return "عَلَامَةُ اسْتِفْهَام";
            case '!': return "عَلَامَةُ تَعَجُّب";
            case ':': return "نُقْطَتَان";
            case ';': case '؛': return "فَاصِلَةٌ مَنْقُوطَة";
            case '…': return "عَلَامَةُ الْحَذْف";
            default: return String.valueOf(c);
        }
    }

    private static String englishName(char c) {
        switch (c) {
            case '#': return "hash";
            case '@': return "at";
            case '&': return "and";
            case '*': return "star";
            case '+': return "plus";
            case '=': return "equals";
            case '~': return "tilde";
            case '|': return "bar";
            case '^': return "caret";
            case '\\': return "backslash";
            case '/': return "slash";
            case '<': return "less than";
            case '>': return "greater than";
            case '_': return "underscore";
            case '(': return "left paren";
            case ')': return "right paren";
            case '[': return "left bracket";
            case ']': return "right bracket";
            case '{': return "left brace";
            case '}': return "right brace";
            case '"': return "quote";
            case '«': case '“': case '„': return "open quote";
            case '»': case '”': return "close quote";
            case '-': return "dash";
            case '–': return "en dash";
            case '—': return "em dash";
            case '.': return "dot";
            case ',': case '،': return "comma";
            case '?': case '؟': return "question mark";
            case '!': return "exclamation mark";
            case ':': return "colon";
            case ';': case '؛': return "semicolon";
            case '…': return "dot dot dot";
            default: return String.valueOf(c);
        }
    }
}
