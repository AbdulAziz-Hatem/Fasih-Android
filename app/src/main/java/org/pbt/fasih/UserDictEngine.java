package org.pbt.fasih;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Applies the user dictionary.
 *
 * <p>Each entry is compiled to a pattern that ignores diacritics and tatweel
 * unless the user wrote diacritics, in which case those must match. Matches
 * are replaced by placeholder characters from the private use area
 * (U+E800–U+EFFF) so later preprocessing (numbers, symbols, diacritization)
 * cannot change the user's replacement. The placeholders are resolved back to
 * the replacement text right before synthesis.</p>
 */
public final class UserDictEngine {
    public static final char PLACEHOLDER_BASE = '';
    public static final char PLACEHOLDER_END = '';
    private static final int SLOT_COUNT = 2048;

    private static final String AR_DIACRITICS_CLASS = "[\\u064B-\\u065F\\u0670]";
    private static final String AR_STRIP_CLASS = "[\\u064B-\\u065F\\u0670\\u0640]";
    /** A letter or mark that would make a match start inside a word. */
    private static final String AR_PRECEDING = "[\\u0621-\\u064A\\u0670\\u0671\\u064B-\\u065F\\u0640]";
    /** A letter that would make a match end inside a word. */
    private static final String AR_FOLLOWING = "[\\u0621-\\u064A\\u0670\\u0671]";

    private static final Pattern PAT_HAS_AR_DIAC = Pattern.compile("[\\u064B-\\u0652\\u0670]");
    private static final Pattern PAT_USER_PUA = Pattern.compile("[\\uE800-\\uEFFF]");

    private static final char SHADDA = 'ّ';
    private static final char TATWEEL = 'ـ';
    private static final char ZWJ = '‍';

    private static final AtomicInteger NEXT_SLOT = new AtomicInteger(0);
    private static final ConcurrentHashMap<Integer, ProtectedReplacement> SLOTS = new ConcurrentHashMap<>();

    private UserDictEngine() {
    }

    /** A user entry ready for matching. */
    public static final class CompiledUserRule {
        public final String original;
        public final String replacement;
        public final Pattern pattern;
        /** Length of the key without diacritics; longer keys win. */
        public final int strippedLength;
        public final int diacriticCount;
        /** Position in the user's list, for stable ordering. */
        public final int order;
        public final boolean isPureSymbolOrEmoji;

        public CompiledUserRule(String original, String replacement, Pattern pattern, int strippedLength,
                                int diacriticCount, int order, boolean isPureSymbolOrEmoji) {
            this.original = original;
            this.replacement = replacement;
            this.pattern = pattern;
            this.strippedLength = strippedLength;
            this.diacriticCount = diacriticCount;
            this.order = order;
            this.isPureSymbolOrEmoji = isPureSymbolOrEmoji;
        }
    }

    /** The text a placeholder stands for, with what kind of characters it has. */
    public static final class ProtectedReplacement {
        public final String replacement;
        public final boolean hasArabicDiacritics;
        public final boolean hasArabicLetters;
        public final boolean hasLatin;
        public final boolean hasDigits;
        public final boolean isPureSymbolOrEmoji;

        public ProtectedReplacement(String replacement) {
            this.replacement = replacement != null ? replacement : "";
            boolean diacritics = false;
            boolean arabic = false;
            boolean latin = false;
            boolean digits = false;
            for (int i = 0; i < this.replacement.length(); i++) {
                char c = this.replacement.charAt(i);
                if ((c >= 'ً' && c <= 'ْ') || c == 'ٰ') {
                    diacritics = true;
                } else if ((c >= 'ء' && c <= 'ي') || c == 'ٱ') {
                    arabic = true;
                } else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                    latin = true;
                } else if (BilingualSegmenter.isDigit(c)) {
                    digits = true;
                }
            }
            this.hasArabicDiacritics = diacritics;
            this.hasArabicLetters = arabic;
            this.hasLatin = latin;
            this.hasDigits = digits;
            this.isPureSymbolOrEmoji = !arabic && !latin && !digits && !diacritics;
        }
    }

    private static final class SpanMatch {
        final int start;
        final int end;
        final String replacement;

        SpanMatch(int start, int end, String replacement) {
            this.start = start;
            this.end = end;
            this.replacement = replacement;
        }
    }

    // ---------------------------------------------------------------------
    // Placeholders
    // ---------------------------------------------------------------------

    /** Stores {@code replacement} in the next slot (round robin) and returns its placeholder. */
    public static char allocateSlot(String replacement) {
        int slot = (NEXT_SLOT.getAndIncrement() & Integer.MAX_VALUE) % SLOT_COUNT;
        SLOTS.put(slot, new ProtectedReplacement(replacement));
        return (char) (PLACEHOLDER_BASE + slot);
    }

    public static ProtectedReplacement getSlot(char c) {
        if (c >= PLACEHOLDER_BASE && c <= PLACEHOLDER_END) {
            return SLOTS.get(c - PLACEHOLDER_BASE);
        }
        return null;
    }

    private static boolean isPlaceholder(char c) {
        return c >= PLACEHOLDER_BASE && c <= PLACEHOLDER_END;
    }

    public static boolean containsUserPlaceholder(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (isPlaceholder(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    public static boolean isSinglePlaceholder(String text) {
        if (text == null) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.length() != 1) {
            return false;
        }
        char c = trimmed.charAt(0);
        return isPlaceholder(c) && getSlot(c) != null;
    }

    /** Replaces every placeholder (user and number slots) with its text. */
    public static String resolveAllPlaceholders(String text) {
        if (!containsUserPlaceholder(text)) {
            return NumberRoutingHelper.resolveAllSlots(text);
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isPlaceholder(c)) {
                ProtectedReplacement slot = getSlot(c);
                if (slot != null) {
                    sb.append(slot.replacement);
                }
            } else {
                sb.append(c);
            }
        }
        return NumberRoutingHelper.resolveAllSlots(sb.toString());
    }

    /**
     * Opens up placeholders whose text still needs preprocessing: symbols in
     * the replacement stay protected, while letters and digits are exposed
     * so the bilingual segmenter and number reading can handle them.
     */
    public static String prepareForPreprocessing(String text) {
        if (!containsUserPlaceholder(text)) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!isPlaceholder(c)) {
                sb.append(c);
                continue;
            }
            ProtectedReplacement slot = getSlot(c);
            if (slot == null) {
                continue;
            }
            if (slot.isPureSymbolOrEmoji) {
                sb.append(c);
            } else if (slot.hasArabicDiacritics) {
                // Diacritized by the user: keep it exactly, but let Latin and digits through.
                if (!slot.hasLatin && !slot.hasDigits) {
                    sb.append(c);
                } else {
                    sb.append(splitAndProtectDiacritizedMixed(slot.replacement));
                }
            } else {
                sb.append(protectSymbolsOnly(slot.replacement));
            }
        }
        return sb.toString();
    }

    /** Protects runs of symbols; letters, digits, spaces and punctuation pass through. */
    private static String protectSymbolsOnly(String text) {
        StringBuilder out = new StringBuilder(text.length());
        StringBuilder symbols = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            int count = Character.charCount(cp);
            char c = text.charAt(i);
            boolean plain = Character.isWhitespace(cp)
                    || isArabicBaseLetter(c) || isArabicDiacritic(c) || isAsciiWordChar(c)
                    || BilingualSegmenter.isDigit(c)
                    || c == '.' || c == ',' || c == '،' || c == ';' || c == '؛'
                    || c == '!' || c == '?' || c == '؟' || c == ':';
            if (plain) {
                if (symbols.length() > 0) {
                    out.append(allocateSlot(symbols.toString()));
                    symbols.setLength(0);
                }
                out.appendCodePoint(cp);
            } else {
                symbols.appendCodePoint(cp);
            }
            i += count;
        }
        if (symbols.length() > 0) {
            out.append(allocateSlot(symbols.toString()));
        }
        return out.toString();
    }

    /**
     * Keeps the diacritized Arabic parts protected, lets Latin letters through
     * and protects numbers already read out in Arabic.
     */
    private static String splitAndProtectDiacritizedMixed(String text) {
        StringBuilder out = new StringBuilder(text.length());
        StringBuilder arabic = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            int cp = Character.codePointAt(text, i);
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                if (arabic.length() > 0) {
                    out.append(allocateSlot(arabic.toString()));
                    arabic.setLength(0);
                }
                out.append(c);
                i++;
            } else if (BilingualSegmenter.isDigit(c)) {
                if (arabic.length() > 0) {
                    out.append(allocateSlot(arabic.toString()));
                    arabic.setLength(0);
                }
                int end = ArabicNumberHelper.scanDigitOrThousandsEnd(text, i);
                out.append(allocateSlot(ArabicTextNormalizer.normalize(text.substring(i, end), false)));
                i = end;
            } else {
                arabic.appendCodePoint(cp);
                i += Character.charCount(cp);
            }
        }
        if (arabic.length() > 0) {
            out.append(allocateSlot(arabic.toString()));
        }
        return out.toString();
    }

    // ---------------------------------------------------------------------
    // Compiling and applying rules
    // ---------------------------------------------------------------------

    /**
     * Compiles the user entries, longest key first; among equal lengths,
     * diacritized keys before plain ones, then by the user's order.
     */
    public static List<CompiledUserRule> compileRules(List<DictionaryManager.UserEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return Collections.emptyList();
        }
        List<CompiledUserRule> rules = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            DictionaryManager.UserEntry entry = entries.get(i);
            if (entry == null) {
                continue;
            }
            String original = entry.getOriginal();
            String replacement = entry.getReplacement();
            if (original == null || original.trim().isEmpty() || replacement == null || replacement.trim().isEmpty()) {
                continue;
            }
            String key = ArabicSymbolHelper.cleanInvisible(original).trim();
            if (key.isEmpty()) {
                key = original.trim();
            }
            String stripped = key.replaceAll(AR_STRIP_CLASS, "").trim();
            int diacritics = 0;
            for (int k = 0; k < key.length(); k++) {
                if (isArabicDiacritic(key.charAt(k))) {
                    diacritics++;
                }
            }
            boolean symbolOnly = isPureSymbolOrEmojiString(key);
            Pattern pattern = buildUserPattern(key, symbolOnly);
            if (pattern != null) {
                rules.add(new CompiledUserRule(key, replacement, pattern, stripped.length(), diacritics, i, symbolOnly));
            }
        }
        Collections.sort(rules, (a, b) -> {
            int byLength = Integer.compare(b.strippedLength, a.strippedLength);
            if (byLength != 0) {
                return byLength;
            }
            boolean aDiacritized = a.diacriticCount > 0;
            boolean bDiacritized = b.diacriticCount > 0;
            if (aDiacritized != bDiacritized) {
                return bDiacritized ? 1 : -1;
            }
            int byDiacritics = Integer.compare(b.diacriticCount, a.diacriticCount);
            if (byDiacritics != 0) {
                return byDiacritics;
            }
            return Integer.compare(a.order, b.order);
        });
        return rules;
    }

    /** Applies the rules and protects each replacement with a placeholder. */
    public static String applyProtected(String text, List<CompiledUserRule> rules) {
        if (text == null || text.isEmpty() || rules == null || rules.isEmpty()) {
            return text;
        }
        List<SpanMatch> matches = findNonOverlappingMatches(text, rules);
        if (matches.isEmpty()) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        int last = 0;
        for (SpanMatch match : matches) {
            sb.append(text, last, match.start);
            sb.append(allocateSlot(match.replacement));
            last = match.end;
        }
        sb.append(text, last, text.length());
        return sb.toString();
    }

    /** Applies the rules and inserts the replacement text directly. */
    public static String applyDirect(String text, List<CompiledUserRule> rules) {
        if (text == null || text.isEmpty() || rules == null || rules.isEmpty()) {
            return text;
        }
        List<SpanMatch> matches = findNonOverlappingMatches(text, rules);
        if (matches.isEmpty()) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        int last = 0;
        for (SpanMatch match : matches) {
            sb.append(text, last, match.start);
            sb.append(match.replacement);
            last = match.end;
        }
        sb.append(text, last, text.length());
        return sb.toString();
    }

    /** Matches of all rules in priority order; a character is used by one match only. */
    private static List<SpanMatch> findNonOverlappingMatches(String text, List<CompiledUserRule> rules) {
        int len = text.length();
        boolean[] taken = new boolean[len];
        List<SpanMatch> matches = new ArrayList<>();
        for (CompiledUserRule rule : rules) {
            if (rule.pattern == null) {
                continue;
            }
            Matcher matcher = rule.pattern.matcher(text);
            while (matcher.find()) {
                int start = matcher.start();
                int end = matcher.end();
                if (start >= end || start < 0 || end > len) {
                    continue;
                }
                if (rule.isPureSymbolOrEmoji && isInsideEmojiSequence(text, start, end, rule.original)) {
                    continue;
                }
                boolean overlaps = false;
                for (int k = start; k < end; k++) {
                    if (taken[k]) {
                        overlaps = true;
                        break;
                    }
                }
                if (overlaps) {
                    continue;
                }
                for (int k = start; k < end; k++) {
                    taken[k] = true;
                }
                matches.add(new SpanMatch(start, end, rule.replacement));
            }
        }
        if (matches.size() > 1) {
            Collections.sort(matches, (a, b) -> Integer.compare(a.start, b.start));
        }
        return matches;
    }

    /** A symbol rule must not match one part of a joined emoji, keycap or skin-toned emoji. */
    private static boolean isInsideEmojiSequence(String text, int start, int end, String original) {
        if (start > 0 && text.charAt(start - 1) == ZWJ) {
            return true;
        }
        if (end < text.length()) {
            char next = text.charAt(end);
            if (original.charAt(original.length() - 1) != ZWJ && next == ZWJ) {
                return true;
            }
            if (next == '⃣') {
                return true;
            }
            // Skin tone modifier U+1F3FB..U+1F3FF as a surrogate pair.
            if (end + 1 < text.length() && next == '\uD83C') {
                char low = text.charAt(end + 1);
                if (low >= '\uDFFB' && low <= '\uDFFF') {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Builds the matching pattern for a dictionary key.
     *
     * @param symbolOnly the key has no letters or digits: match it literally,
     *                   but never inside a longer emoji sequence
     */
    public static Pattern buildUserPattern(String key, boolean symbolOnly) {
        if (key == null || key.isEmpty()) {
            return null;
        }
        if (symbolOnly) {
            return buildSymbolPattern(key);
        }

        String normalized = normalizeForDuplicateCheck(key);
        if (normalized.isEmpty()) {
            return null;
        }
        boolean keyHasDiacritics = PAT_HAS_AR_DIAC.matcher(normalized).find();

        // Split into base characters, each with the diacritics written after it.
        List<Character> bases = new ArrayList<>();
        List<String> marks = new ArrayList<>();
        boolean hasArabic = false;
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (isArabicDiacritic(c)) {
                if (!marks.isEmpty()) {
                    int last = marks.size() - 1;
                    marks.set(last, marks.get(last) + c);
                }
            } else {
                bases.add(c);
                marks.add("");
                if (isArabicBaseLetter(c)) {
                    hasArabic = true;
                }
            }
        }
        if (bases.isEmpty()) {
            return null;
        }

        StringBuilder regex = new StringBuilder();
        char first = bases.get(0);
        if (isArabicBaseLetter(first)) {
            regex.append("(?<!").append(AR_PRECEDING).append(")");
        } else if (isAsciiWordChar(first)) {
            regex.append("(?<![a-zA-Z0-9_])");
        }
        for (int i = 0; i < bases.size(); i++) {
            char c = bases.get(i);
            String letterMarks = marks.get(i);
            if (c == ' ') {
                regex.append("\\s+");
            } else if (!isArabicBaseLetter(c)) {
                regex.append(Pattern.quote(String.valueOf(c)));
            } else if (!keyHasDiacritics) {
                // Plain key: any diacritics and tatweel in the text are allowed.
                regex.append(arabicCharExactClass(c)).append(AR_STRIP_CLASS).append('*');
            } else {
                // Diacritized key: the text must carry exactly the user's marks.
                regex.append(arabicCharExactClass(c)).append("\\u0640*");
                if (letterMarks.isEmpty()) {
                    regex.append("(?!").append(AR_DIACRITICS_CLASS).append(")");
                    continue;
                }
                boolean hasShadda = letterMarks.indexOf(SHADDA) >= 0;
                StringBuilder vowels = new StringBuilder();
                for (int k = 0; k < letterMarks.length(); k++) {
                    char mark = letterMarks.charAt(k);
                    if (mark != SHADDA) {
                        vowels.append(mark);
                    }
                }
                if (hasShadda && vowels.length() > 0) {
                    // Shadda may be typed before or after the vowel.
                    String quoted = Pattern.quote(vowels.toString());
                    regex.append("(?:\\u0651\\u0640*").append(quoted)
                            .append("|").append(quoted).append("\\u0640*\\u0651)");
                } else {
                    regex.append(Pattern.quote(letterMarks));
                }
                regex.append("\\u0640*(?!").append(AR_DIACRITICS_CLASS).append(")");
            }
        }
        char last = bases.get(bases.size() - 1);
        if (isArabicBaseLetter(last)) {
            regex.append("(?!").append(AR_STRIP_CLASS).append("*").append(AR_FOLLOWING).append(")");
        } else if (isAsciiWordChar(last)) {
            regex.append("(?![a-zA-Z0-9_])");
        }
        try {
            // Keys without Arabic letters match case-insensitively.
            return Pattern.compile(regex.toString(), hasArabic ? 0 : Pattern.CASE_INSENSITIVE);
        } catch (Exception e) {
            return null;
        }
    }

    private static Pattern buildSymbolPattern(String key) {
        StringBuilder regex = new StringBuilder("(?<!\\u200D)");
        // Single separators must not match inside times, URLs or numbers.
        boolean separator = key.length() == 1
                && (key.charAt(0) == '/' || key.charAt(0) == ':' || key.charAt(0) == '+' || key.charAt(0) == '.');
        if (separator) {
            regex.append("(?<![A-Za-z0-9:/])");
        }
        regex.append(Pattern.quote(key));
        if (separator) {
            regex.append("(?![A-Za-z0-9:/])");
        }
        char last = key.charAt(key.length() - 1);
        if (last != ZWJ && last != '︎' && last != '️' && last != '⃣') {
            regex.append("(?!\\u200D|\\u20E3|\\uFE0E|\\uFE0F|\\uD83C[\\uDFFB-\\uDFFF])");
        }
        try {
            return Pattern.compile(regex.toString());
        } catch (Exception e) {
            return null;
        }
    }

    private static String arabicCharExactClass(char c) {
        if (c == 'ا' || c == 'ٱ') {
            return "[اٱ]";
        }
        return Pattern.quote(String.valueOf(c));
    }

    /**
     * Canonical form used to detect duplicate keys: invisible characters and
     * tatweel removed, and within each run of diacritics the shadda first.
     */
    public static String normalizeForDuplicateCheck(String text) {
        if (text == null) {
            return "";
        }
        String cleaned = ArabicSymbolHelper.cleanInvisible(text).trim().replace(String.valueOf(TATWEEL), "");
        StringBuilder sb = new StringBuilder(cleaned.length());
        int i = 0;
        while (i < cleaned.length()) {
            char c = cleaned.charAt(i);
            if (!isArabicDiacritic(c)) {
                sb.append(c);
                i++;
                continue;
            }
            StringBuilder others = new StringBuilder();
            boolean shadda = false;
            while (i < cleaned.length() && isArabicDiacritic(cleaned.charAt(i))) {
                char mark = cleaned.charAt(i);
                if (mark == SHADDA) {
                    shadda = true;
                } else {
                    others.append(mark);
                }
                i++;
            }
            if (shadda) {
                sb.append(SHADDA);
            }
            sb.append(others);
        }
        return sb.toString();
    }

    /** Removes invisible characters before the dictionaries run (single characters are kept). */
    public static String cleanBeforeDictionaries(String text) {
        if (text == null || text.isEmpty() || text.length() == 1) {
            return text;
        }
        String cleaned = ArabicSymbolHelper.cleanInvisible(text);
        return cleaned.isEmpty() ? text : cleaned;
    }

    // ---------------------------------------------------------------------
    // Character classes
    // ---------------------------------------------------------------------

    private static boolean isPureSymbolOrEmojiString(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isArabicBaseLetter(c) || isArabicDiacritic(c) || isAsciiWordChar(c)) {
                return false;
            }
        }
        return !text.isEmpty();
    }

    private static boolean isWhitespaceOrZero(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isArabicBaseLetter(char c) {
        return (c >= 'ء' && c <= 'ي') || c == 'ٱ';
    }

    private static boolean isArabicDiacritic(char c) {
        return (c >= 'ً' && c <= 'ٟ') || c == 'ٰ';
    }

    private static boolean isAsciiWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }
}
