package org.pbt.fasih;

import java.text.Normalizer;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads diacritics and symbols that were typed on their own.
 *
 * <p>When the user moves through text character by character, or a chunk
 * starts with a lone mark, the mark has no letter to sit on; it is read by
 * name ("تَنْوِينُ فَتْحٍ", "شَدَّةٌ مَفْتُوحَةٌ"). Likewise a lone symbol at the
 * start of a chunk or between commas is read by its name.</p>
 */
public final class KeyboardDiacriticHelper {
    private static final char DOTTED_CIRCLE = '\u25CC';
    private static final char SHADDA = '\u0651';
    private static final char TATWEEL = '\u0640';

    /** Names of marks that are not in the user's or the default dictionary. */
    private static final Map<Character, String> EXTRA_DIACRITICS;

    /** A lone mark (optionally on a placeholder circle) between separators. */
    private static final Pattern PAT_LEADING_ORPHAN_DIAC =
            Pattern.compile("(^|[\\s\\u00A0\\u060C,.;\\u061B:!?()\\[\\]{}\"\\u00AB\\u00BB\\n\\u200E\\u200F])([\\u200B-\\u200F\\u061C\\uFEFF\\u25CC\\u25CB\\u25EF\\u25A1\\u25A2\\u0640]*[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06ED]+)(?=$|[\\s\\u00A0\\u060C,.;\\u061B:!?()\\[\\]{}\"\\u00AB\\u00BB\\n\\u200E\\u200F])");
    /** The first token of the text when a comma or line break follows it. */
    private static final Pattern PAT_LEADING_TOKEN_BEFORE_COMMA_OR_NL =
            Pattern.compile("^([\\s\\u00A0\\u200B-\\u200F\\uFEFF\\u061C]*)([^\\s\\u060C,]+?)(?=[\\u200B-\\u200F\\uFEFF\\u061C]*(?:\\s*[\\u060C,]\\s*|\\s*\\n|$))");
    /** A comma at the very start that is itself followed by a comma. */
    private static final Pattern PAT_LEADING_COMMA_TOKEN =
            Pattern.compile("^([\\s\\u00A0\\u200B-\\u200F\\uFEFF\\u061C]*)([\\u060C,])(?=[\\u200B-\\u200F\\uFEFF\\u061C]*\\s*[\\u060C,]\\s+\\S)");
    /** A comma at the very start used as a separator. */
    private static final Pattern PAT_LEADING_SEPARATOR_COMMA =
            Pattern.compile("^([\\s\\u00A0\\u200B-\\u200F\\uFEFF\\u061C]*)[\\u060C,]\\s+(?=[^\\s\\u060C,])");
    /** A punctuation mark or symbol at the very start, followed by a space. */
    private static final Pattern PAT_LEADING_PUNCT_BEFORE_SPACE =
            Pattern.compile("^([\\s\\u00A0\\u200B-\\u200F\\uFEFF\\u061C]*)([\\u061F?!\\u2026+=@#%&_~^`|\\\\/<>()\\[\\]{}\\u00AB\\u00BB\"'\\u0640]|\\.\\.\\.)(?=[\\u200B-\\u200F\\uFEFF\\u061C]*\\s+\\S)");
    /** A token between two commas. */
    private static final Pattern PAT_MID_COMMA_TOKEN =
            Pattern.compile("([\\u060C,]\\s+)([^\\s\\u060C,]+)(?=\\s*[\\u060C,])");
    /** A token after the last comma. */
    private static final Pattern PAT_END_COMMA_TOKEN =
            Pattern.compile("([\\u060C,]\\s+)([^\\s\\u060C,]+)(?=\\s*$)");

    static {
        Map<Character, String> names = new HashMap<>();
        names.put(TATWEEL, "كَشِيدَةٌ");
        names.put('\u064B', "تَنْوِينُ فَتْحٍ");
        names.put('\u064C', "تَنْوِينُ ضَمٍّ");
        names.put('\u064D', "تَنْوِينُ كَسْرٍ");
        names.put('\u064E', "فَتْحَةٌ");
        names.put('\u064F', "ضَمَّةٌ");
        names.put('\u0650', "كَسْرَةٌ");
        names.put(SHADDA, "شَدَّةٌ");
        names.put('\u0652', "سُكُونٌ");
        names.put('\u0653', "مَدَّةٌ");
        names.put('\u0654', "هَمْزَةٌ عُلْيَا");
        names.put('\u0655', "هَمْزَةٌ سُفْلَى");
        names.put('\u0656', "أَلِفٌ خَنْجَرِيَّةٌ سُفْلَى");
        names.put('\u0657', "ضَمَّةٌ مَقْلُوبَةٌ");
        names.put('\u0658', "نُونُ غُنَّةٍ");
        names.put('\u0659', "فَتْحَةٌ مَائِلَةٌ");
        names.put('\u065A', "حَرَكَةٌ مَائِلَةٌ");
        names.put('\u065B', "حَرَكَةٌ مَقْلُوبَةٌ");
        names.put('\u065C', "إِمَالَةٌ");
        names.put('\u065D', "ضَمَّةٌ مَعْكُوسَةٌ");
        names.put('\u065E', "فَتْحَةٌ بِنُقْطَتَيْنِ");
        names.put('\u065F', "هَمْزَةُ وَصْلٍ سُفْلَى");
        names.put('\u0670', "أَلِفٌ خَنْجَرِيَّةٌ");
        names.put('\u0618', "فَتْحَةٌ صَغِيرَةٌ");
        names.put('\u0619', "ضَمَّةٌ صَغِيرَةٌ");
        names.put('\u061A', "كَسْرَةٌ صَغِيرَةٌ");
        EXTRA_DIACRITICS = Collections.unmodifiableMap(names);
    }

    private KeyboardDiacriticHelper() {
    }

    /**
     * Like {@link #expandStandaloneMarksInContext(String)} but leaves SSML tags
     * untouched and only expands the text between them.
     */
    public static String expandInSsmlOrContext(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        int lt = text.indexOf('<');
        boolean looksLikeSsml = lt >= 0 && text.indexOf('>') > lt
                && (text.contains("<speak") || text.contains("<prosody") || text.contains("<say-as"));
        if (!looksLikeSsml) {
            return expandStandaloneMarksInContext(text);
        }
        StringBuilder sb = new StringBuilder(text.length() + 24);
        int len = text.length();
        int pos = 0;
        while (pos < len) {
            int tagStart = text.indexOf('<', pos);
            if (tagStart < 0) {
                sb.append(expandSsmlSegment(text.substring(pos)));
                break;
            }
            if (tagStart > pos) {
                sb.append(expandSsmlSegment(text.substring(pos, tagStart)));
            }
            int tagEnd = text.indexOf('>', tagStart);
            if (tagEnd < 0) {
                sb.append(text.substring(tagStart));
                break;
            }
            pos = tagEnd + 1;
            sb.append(text, tagStart, pos);
        }
        return sb.toString();
    }

    private static String lookupDirect(String key, Map<String, String> charNames, Map<String, String> symbolNames,
                                       Map<String, String> diacriticNames) {
        if (key == null || key.isEmpty()) {
            return null;
        }
        if (diacriticNames != null && diacriticNames.containsKey(key)) {
            return diacriticNames.get(key);
        }
        if (charNames != null && charNames.containsKey(key)) {
            return charNames.get(key);
        }
        if (symbolNames != null && symbolNames.containsKey(key)) {
            return symbolNames.get(key);
        }
        return null;
    }
    // ---------------------------------------------------------------------
    // Expanding lone marks and symbols in running text
    // ---------------------------------------------------------------------

    private static String expandSsmlSegment(String segment) {
        if (segment == null || segment.trim().isEmpty()) {
            return segment;
        }
        String single = ArabicTextNormalizer.getSingleCharName(segment);
        if (single != null && !single.isEmpty()) {
            return single;
        }
        return expandStandaloneMarksInContext(segment);
    }

    /**
     * Replaces lone marks and symbols with their names where they stand on
     * their own: at the start of the text, between commas, or after the last
     * comma.
     */
    public static String expandStandaloneMarksInContext(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }

        // A leading comma: read it ("،، نص") or drop it as a separator ("، نص").
        Matcher m = PAT_LEADING_COMMA_TOKEN.matcher(text);
        if (m.find()) {
            String name = resolveNonLetterMarkName(m.group(2));
            if (name != null) {
                text = m.group(1) + name + text.substring(m.end(2));
            }
        } else {
            m = PAT_LEADING_SEPARATOR_COMMA.matcher(text);
            if (m.find()) {
                text = m.group(1) + text.substring(m.end());
            }
        }

        // The first token, or a leading symbol followed by a space.
        boolean leadingDone = false;
        m = PAT_LEADING_TOKEN_BEFORE_COMMA_OR_NL.matcher(text);
        if (m.find()) {
            String name = resolveNonLetterMarkName(m.group(2));
            if (name != null) {
                text = m.group(1) + name + text.substring(m.end(2));
                leadingDone = true;
            }
        }
        if (!leadingDone) {
            m = PAT_LEADING_PUNCT_BEFORE_SPACE.matcher(text);
            if (m.find()) {
                String name = resolveNonLetterMarkName(m.group(2));
                if (name != null) {
                    // A comma after the name gives a short pause before the text.
                    text = m.group(1) + name + "،" + text.substring(m.end(2));
                }
            }
        }

        // Orphan marks between separators.
        m = PAT_LEADING_ORPHAN_DIAC.matcher(text);
        if (m.find()) {
            StringBuffer sb = new StringBuffer(text.length() + 16);
            do {
                String name = resolveNonLetterMarkName(m.group(2));
                String replacement;
                if (name == null) {
                    replacement = m.group(0);
                } else {
                    int end = m.end();
                    boolean needsPause = end < text.length()
                            && text.charAt(end) != '،' && text.charAt(end) != ',' && text.charAt(end) != '\n';
                    replacement = m.group(1) + name + (needsPause ? "،" : "");
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            } while (m.find());
            m.appendTail(sb);
            text = sb.toString();
        }

        // Tokens between commas.
        m = PAT_MID_COMMA_TOKEN.matcher(text);
        if (m.find()) {
            StringBuffer sb = new StringBuffer(text.length() + 16);
            do {
                String name = resolveNonLetterMarkName(m.group(2));
                String replacement = name != null ? m.group(1) + name : m.group(0);
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            } while (m.find());
            m.appendTail(sb);
            text = sb.toString();
        }

        // The token after the last comma.
        m = PAT_END_COMMA_TOKEN.matcher(text);
        if (m.find()) {
            String name = resolveNonLetterMarkName(m.group(2));
            if (name != null) {
                text = text.substring(0, m.start(2)) + name + text.substring(m.end(2));
            }
        }
        return nameLoneLetters(text);
    }

    // ---------------------------------------------------------------------
    // Letters standing on their own
    // ---------------------------------------------------------------------

    /** Punctuation that can stand around a lone letter ("ل, تم حذف", "(ب)", "أ- المقدمة", «ج»). */
    private static final String LONE_SEPARATORS = ",\u060C;\u061B:!?\u061F()[]{}\u00AB\u00BB\"'\u201C\u201D\u2018\u2019"
            + "-\u2010\u2011\u2012\u2013\u2014\u2015*\u2022\u00B7|";

    /**
     * Names every Arabic letter that stands on its own in the text, as screen readers send it
     * while typing, deleting or moving through text ("ل, تم حذف" → "لَام, تم حذف",
     * "ل , مربع تعديل" → "لَام , مربع تعديل"): a letter without marks, with only spaces,
     * punctuation, tatweel or invisible marks on either side. Left as written: the conjunction
     * و before a word ("أحمد و محمد"), a letter next to a number ("2024 م", "10 ص", "3 س 16 د"),
     * abbreviations with a dot ("د. محمد", "ق.م", "ص.ب"), "/" expressions, and a prefix written
     * with tatweel before its word ("لـ أحمد"). A request that is only a letter and a dot ("ب.")
     * is named by the service before the text is cut into sentences.
     */
    public static String nameLoneLetters(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        StringBuilder out = null;
        int last = 0;
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            // Most letters are inside words: skip them without looking further.
            if (!isArabicLetterChar(c) || i > 0 && isWordInterior(text.charAt(i - 1))
                    || i + 1 < n && isWordInterior(text.charAt(i + 1))
                    || ArabicTextNormalizer.foldedLetterOrNull(text, i) == null) {
                i++;
                continue;
            }
            int start = i;
            int end = i + 1;
            boolean tatweel = false;
            while (start > 0 && isFiller(text.charAt(start - 1))) {
                tatweel |= text.charAt(start - 1) == TATWEEL;
                start--;
            }
            while (end < n && isFiller(text.charAt(end))) {
                tatweel |= text.charAt(end) == TATWEEL;
                end++;
            }
            if (isLoneLetter(text, start, end, i, tatweel)) {
                String name = ArabicTextNormalizer.getSingleCharName(ArabicTextNormalizer.foldedLetterOrNull(text, i));
                if (name != null && !name.isEmpty()) {
                    if (out == null) {
                        out = new StringBuilder(n + 16);
                    }
                    out.append(text, last, start).append(FasihPrepHelper.alifFatha(name));
                    last = end;
                }
            }
            i = Math.max(end, i + 1);
        }
        if (out == null) {
            return text;
        }
        out.append(text, last, n);
        return out.toString();
    }

    private static boolean isLoneLetter(String text, int start, int end, int letterAt, boolean tatweel) {
        int n = text.length();
        // Before: the start, a space, or punctuation (a dot only when no letter is just before it: "ق.م").
        if (start > 0) {
            char b = text.charAt(start - 1);
            if (b == '.') {
                if (start > 1 && isArabicLetterChar(text.charAt(start - 2))) {
                    return false;
                }
            } else if (!isSpace(b) && LONE_SEPARATORS.indexOf(b) < 0) {
                return false;
            }
        }
        // After: the end, a space, or punctuation (a dot not followed by a word: "د. محمد", "ق.م").
        if (end < n) {
            char a = text.charAt(end);
            if (a == '.') {
                // One dot after a letter makes an abbreviation ("د. محمد", "ص. 15", "م.٣"), even when
                // the text was cut after it; an ellipsis does not.
                if (end + 1 >= n || text.charAt(end + 1) != '.') {
                    return false;
                }
            } else if (!isSpace(a) && LONE_SEPARATORS.indexOf(a) < 0) {
                return false;
            }
        }
        // A number on either side, across spaces only: "2024 م", "10 ص", "ص 15", "3 س 16 د".
        char before = neighbour(text, start - 1, -1);
        char after = neighbour(text, end, 1);
        if (isNumberChar(before) || isNumberChar(after)) {
            return false;
        }
        // A letter in brackets of its own is a label: "(ب)", "[و]".
        if (start > 0 && end < n && OPENING.indexOf(text.charAt(start - 1)) >= 0
                && CLOSING.indexOf(text.charAt(end)) >= 0) {
            return true;
        }
        // A word after it, across spaces, brackets and quotes: the conjunctions و and ف ("أحمد و محمد",
        // "حر و ( نوى )"), ب ل ك before a bracketed phrase ("ب ( انفراده )"), and a prefix written
        // with tatweel ("لـ أحمد") belong to that word.
        int k = end;
        boolean bracket = false;
        while (k < n && (isSpace(text.charAt(k)) || OPENING.indexOf(text.charAt(k)) >= 0
                || CLOSING.indexOf(text.charAt(k)) >= 0)) {
            bracket |= !isSpace(text.charAt(k));
            k++;
        }
        if (k > end && k < n && isWordOrNumber(text.charAt(k))) {
            String letter = ArabicTextNormalizer.foldedLetterOrNull(text, letterAt);
            if (tatweel || "\u0648".equals(letter) || "\u0641".equals(letter)) {
                return false;
            }
            if (bracket && ("\u0628".equals(letter) || "\u0644".equals(letter) || "\u0643".equals(letter))) {
                return false;
            }
        }
        return true;
    }

    private static final String OPENING = "([{\u00AB\"'\u201C\u2018";
    private static final String CLOSING = ")]}\u00BB\"'\u201D\u2019";

    private static boolean isWordOrNumber(char c) {
        return isArabicLetterChar(c) || isWordLike(c) || isNumberChar(c);
    }

    /**
     * The first character from {@code index} in direction {@code step}, skipping spaces and the
     * marks of a keycap ("1️⃣"), or 0 at the edge.
     */
    private static char neighbour(String text, int index, int step) {
        int k = index;
        while (k >= 0 && k < text.length() && (isSpace(text.charAt(k)) || text.charAt(k) == '\uFE0F'
                || text.charAt(k) == '\u20E3')) {
            k += step;
        }
        return k >= 0 && k < text.length() ? text.charAt(k) : 0;
    }

    /** A letter or mark that makes a neighbouring letter part of a word. */
    private static boolean isWordInterior(char c) {
        return c != TATWEEL && (isArabicLetterChar(c) || isArabicDiacriticOrMark(c) || Character.isLetterOrDigit(c));
    }

    private static boolean isFiller(char c) {
        return c == TATWEEL || Character.getType(c) == Character.FORMAT;
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static boolean isArabicLetterChar(char c) {
        return (c >= '\u0621' && c <= '\u064A') || (c >= '\u0671' && c <= '\u06D3')
                || (c >= '\uFB50' && c <= '\uFDFF') || (c >= '\uFE70' && c <= '\uFEFC');
    }

    /** A user-dictionary or number placeholder, or a Latin letter: a word. */
    private static boolean isWordLike(char c) {
        return Character.getType(c) == Character.PRIVATE_USE || Character.isLetter(c);
    }

    private static boolean isNumberChar(char c) {
        if (c == 0) {
            return false;
        }
        int type = Character.getType(c);
        return type == Character.DECIMAL_DIGIT_NUMBER || type == Character.OTHER_NUMBER
                || type == Character.LETTER_NUMBER || NumberRoutingHelper.isSlotChar(c);
    }

    /**
     * Name of a token without letters or digits: a single symbol, a mark, or
     * the same symbol repeated two or three times ("!!", "؟؟؟").
     */
    private static String resolveNonLetterMarkName(String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        String visible = stripInvisible(token);
        if (visible.isEmpty()) {
            return null;
        }
        for (int i = 0; i < visible.length(); ) {
            int cp = Character.codePointAt(visible, i);
            if (cp != TATWEEL && Character.isLetterOrDigit(cp)) {
                return null;
            }
            i += Character.charCount(cp);
        }
        if ("۔".equals(visible)) {
            return "نُقْطَةٌ";
        }
        if (isEllipsis(visible)) {
            // In running text an ellipsis is a pause; its name is read only when it is all there is.
            return null;
        }
        String single = ArabicTextNormalizer.getSingleCharName(visible);
        if (single != null && !single.isEmpty()) {
            return single;
        }
        if (visible.length() >= 2 && visible.length() <= 3) {
            char first = visible.charAt(0);
            // "--", "==", "//" are dividers, not repeated symbols.
            if (first != '-' && first != '=' && first != '/') {
                for (int i = 1; i < visible.length(); i++) {
                    if (visible.charAt(i) != first) {
                        return null;
                    }
                }
                return ArabicTextNormalizer.getSingleCharName(String.valueOf(first));
            }
        }
        return null;
    }

    /** "..", "...", "…" and longer runs of dots. */
    static boolean isEllipsis(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        if (text.indexOf('\u2026') >= 0) {
            return text.replace("\u2026", "").replace(".", "").isEmpty();
        }
        return text.length() >= 2 && text.replace(".", "").isEmpty();
    }

    // ---------------------------------------------------------------------
    // Naming diacritics
    // ---------------------------------------------------------------------

    public static boolean isArabicDiacriticOrMark(char c) {
        return c == TATWEEL || c == 'ٰ'
                || (c >= 'ؐ' && c <= 'ؚ')
                || (c >= 'ً' && c <= 'ٟ')
                || (c >= 'ۖ' && c <= 'ۭ');
    }

    /**
     * Name of a mark or combination of marks ("َّ" → "شَدَّةٌ مَفْتُوحَةٌ"),
     * possibly written on a dotted circle.
     *
     * @param charNames      names of single characters
     * @param symbolNames    names of symbols
     * @param diacriticNames names of diacritics (checked first)
     * @return the spoken name, or null when the text is not only marks
     */
    public static String resolveDiacriticOrPlaceholder(String text, Map<String, String> charNames,
                                                       Map<String, String> symbolNames,
                                                       Map<String, String> diacriticNames) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        String visible = stripInvisible(text);
        if (visible.isEmpty()) {
            return null;
        }
        String direct = lookupDirect(visible, charNames, symbolNames, diacriticNames);
        if (direct != null) {
            return direct;
        }
        String composed = Normalizer.normalize(visible, Normalizer.Form.NFC);
        if (!composed.equals(visible)) {
            direct = lookupDirect(composed, charNames, symbolNames, diacriticNames);
            if (direct != null) {
                return direct;
            }
        }

        boolean hadDottedCircle = visible.indexOf(DOTTED_CIRCLE) >= 0;
        StringBuilder withoutCarriers = new StringBuilder(visible.length());
        for (int i = 0; i < visible.length(); i++) {
            char c = visible.charAt(i);
            if (!isPlaceholderCarrier(c)) {
                withoutCarriers.append(c);
            }
        }
        String marks = withoutCarriers.toString();
        if (marks.isEmpty()) {
            return hadDottedCircle ? "دَائِرَةٌ مُنَقَّطَةٌ" : null;
        }
        direct = lookupDirect(marks, charNames, symbolNames, diacriticNames);
        if (direct != null) {
            return direct;
        }
        for (int i = 0; i < marks.length(); i++) {
            if (!isArabicDiacriticOrMark(marks.charAt(i))) {
                return null;
            }
        }
        marks = marks.replace(String.valueOf(TATWEEL), "");
        if (marks.isEmpty()) {
            return nameSingleMark(TATWEEL, charNames, diacriticNames);
        }
        direct = lookupDirect(marks, charNames, symbolNames, diacriticNames);
        if (direct != null) {
            return direct;
        }
        if (marks.length() == 1) {
            return nameSingleMark(marks.charAt(0), charNames, diacriticNames);
        }
        if (marks.length() == 2) {
            char a = marks.charAt(0);
            char b = marks.charAt(1);
            if (a == SHADDA || b == SHADDA) {
                String combo = nameShaddaCombo(a == SHADDA ? b : a);
                if (combo != null) {
                    return combo;
                }
            }
        }
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < marks.length(); i++) {
            String name = nameSingleMark(marks.charAt(i), charNames, diacriticNames);
            if (name == null) {
                return null;
            }
            if (names.length() > 0) {
                names.append(' ');
            }
            names.append(name);
        }
        return names.toString();
    }

    private static String nameSingleMark(char mark, Map<String, String> charNames,
                                         Map<String, String> diacriticNames) {
        String key = String.valueOf(mark);
        if (diacriticNames != null && diacriticNames.containsKey(key)) {
            return diacriticNames.get(key);
        }
        if (charNames != null && charNames.containsKey(key)) {
            return charNames.get(key);
        }
        return EXTRA_DIACRITICS.get(mark);
    }

    /** Shadda together with a vowel or tanween. */
    private static String nameShaddaCombo(char vowel) {
        switch (vowel) {
            case 'ً':
                return "شَدَّةٌ مَعَ تَنْوِينِ فَتْحٍ";
            case 'ٌ':
                return "شَدَّةٌ مَعَ تَنْوِينِ ضَمٍّ";
            case 'ٍ':
                return "شَدَّةٌ مَعَ تَنْوِينِ كَسْرٍ";
            case 'َ':
                return "شَدَّةٌ مَفْتُوحَةٌ";
            case 'ُ':
                return "شَدَّةٌ مَضْمُومَةٌ";
            case 'ِ':
                return "شَدَّةٌ مَكْسُورَةٌ";
            default:
                return null;
        }
    }

    /** Circles and squares used to show a mark on its own (◌َ). */
    private static boolean isPlaceholderCarrier(char c) {
        return c == DOTTED_CIRCLE || c == '○' || c == '◯' || c == '□' || c == '▢';
    }

    private static boolean isInvisibleOrSpace(char c) {
        if (Character.isWhitespace(c)) {
            return true;
        }
        switch (c) {
            case ' ':
            case '­':
            case '؜':
            case '﻿':
            case '︎':
            case '️':
                return true;
            default:
                return (c >= '​' && c <= '‏')
                        || (c >= '‪' && c <= '‮')
                        || (c >= '⁠' && c <= '⁩');
        }
    }

    private static String stripInvisible(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!isInvisibleOrSpace(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
