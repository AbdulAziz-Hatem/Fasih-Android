package org.pbt.fasih;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads numbers with a voice chosen by the user ("voice for numbers").
 *
 * <p>Times, dates, currency amounts, percentages and plain numbers are
 * replaced by placeholder characters (U+F000–U+F7FF). Each placeholder
 * remembers its text and the voice that must read it; the bilingual segmenter
 * turns every placeholder into its own segment.</p>
 *
 * <p>Also holds the date and time expansion used by the Arabic normalizer and
 * the protected application of the default dictionary.</p>
 */
public final class NumberRoutingHelper {
    public static final char SLOT_BASE = '';
    public static final char SLOT_END = '';
    private static final int SLOT_COUNT = 2048;

    /** Every private-use character: user and number placeholders. */
    private static final char PRIVATE_USE_FIRST = '';
    private static final char PRIVATE_USE_LAST = '';

    private static final String AUTO = "context_auto";
    private static final String HOUR_LABEL = "السَّاعَةُ ";
    private static final String AND = " وَ";
    private static final String OF = " مِنْ ";
    private static final String MORNING = "صَبَاحًا";
    private static final String EVENING = "مَسَاءً";
    private static final String NOON = "ظُهْرًا";
    private static final String MIDNIGHT = "مُنْتَصَفِ اللَّيْلِ";
    private static final String PERCENT = " بِالْمِئَةِ";
    private static final String PER_MILLE = " بِالْأَلْفِ";
    private static final String POINT = " نُقْطَةٌ ";
    private static final String DECIMAL_COMMA = " فَاصِلَة ";
    private static final String DECIMAL_ZERO = " فَاصِلَة صِفْرٌ";

    private static final String TIME_SUFFIX = "(صباحاً|صباحا|مساءً|مساء|a\\.m\\.|p\\.m\\.|am|pm|ص\\.|م\\."
            + "|ص(?!\\w|[\\u0621-\\u064A\\u0670\\u0671])|م(?!\\w|[\\u0621-\\u064A\\u0670\\u0671]))";

    /** "الواحدة" .. "الثانية عشرة", indexed by hour 1..12. */
    private static final String[] DIAC_ORDINAL_HOURS = {
            "", "الوَاحِدَةُ", "الثَّانِيَةُ", "الثَّالِثَةُ", "الرَّابِعَةُ", "الخَامِسَةُ", "السَّادِسَةُ",
            "السَّابِعَةُ", "الثَّامِنَةُ", "التَّاسِعَةُ", "العَاشِرَةُ", "الحَادِيَةَ عَشْرَةَ", "الثَّانِيَةَ عَشْرَةَ"};
    private static final String[] MONTHS = {
            "", "يَنَايِرَ", "فِبْرَايِرَ", "مَارِسَ", "أَبْرِيلَ", "مَايُو", "يُونْيُو", "يُولْيُو",
            "أُغُسْطُسَ", "سِبْتَمْبَرَ", "أُكْتُوبِرَ", "نُوفَمْبِرَ", "دِيسَمْبِرَ"};

    /** [الساعة] hh:mm[:ss] [suffix] */
    private static final Pattern PAT_TIME_COLON = Pattern.compile(
            "(?:(السَّاعَةُ|السَّاعَةَ|الساعة)\\s+)?(?<!\\d)(\\d{1,2}):(\\d{2})(?::(\\d{2}))?\\s*" + TIME_SUFFIX + "?(?!\\d)",
            Pattern.CASE_INSENSITIVE);
    /** الساعة h [suffix] */
    private static final Pattern PAT_TIME_SINGLE = Pattern.compile(
            "(السَّاعَةُ|السَّاعَةَ|الساعة)\\s+(\\d{1,2})\\s*" + TIME_SUFFIX + "?(?!\\d)",
            Pattern.CASE_INSENSITIVE);
    /** h suffix ("5 مساء", "7pm") */
    private static final Pattern PAT_TIME_STANDALONE = Pattern.compile(
            "(?<![\\d:])\\b(1[0-2]|0?[1-9])\\s*" + TIME_SUFFIX + "(?![\\d:])",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern PAT_DATE_YMD = Pattern.compile(
            "\\b((?:19|20|13|14)\\d{2})([/\\-.])(\\d{1,2})\\2(\\d{1,2})\\b");
    private static final Pattern PAT_DATE_DMY_SLASH = Pattern.compile(
            "\\b(\\d{1,2})([/\\-])(\\d{1,2})\\2(\\d{2,4})\\b");
    private static final Pattern PAT_DATE_DMY_DOT = Pattern.compile(
            "(?<!\\d\\.)\\b(\\d{1,2})\\.(\\d{1,2})\\.((?:19|20|13|14)\\d{2})\\b(?!\\.\\d)");

    private static final Pattern PAT_PROTECTED_URL_EMAIL = Pattern.compile(
            "(?:https?://|ftp://|www\\.)[^\\s<>()\\[\\]{}\"«»]+"
                    + "|[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");

    /** A number grouped in thousands: "1,250" or "1,250,000" (optionally with decimals). */
    private static final String THOUSANDS = "(?:\\d{1,3}(?:[,\\u066c]\\d{3}){2,}|[1-9]\\d{0,2}[,\\u066c]\\d{3})(?:\\.\\d+)?";
    /** No digit, and no digit followed by a separator, right before. */
    private static final String NOT_AFTER_NUMBER = "(?<!\\d)(?<!\\d[.,\\u060c\\u066b\\u066c])";
    private static final String AMOUNT = "(" + THOUSANDS + "|\\d+(?:[.,\\u060c\\u066b]\\d+)?)";

    private static final Pattern PAT_THOUSANDS_STRICT = Pattern.compile("^" + THOUSANDS + "$");
    private static final Pattern PAT_PERCENT_SAFE = Pattern.compile(NOT_AFTER_NUMBER + AMOUNT + "\\s*%");
    private static final Pattern PAT_PERMILLE_SAFE = Pattern.compile(NOT_AFTER_NUMBER + AMOUNT + "\\s*‰");
    private static final Pattern PAT_PERCENT_ARABIC = Pattern.compile(NOT_AFTER_NUMBER + AMOUNT + "\\s*٪");
    private static final Pattern PAT_VERSION_V = Pattern.compile("(?i)\\b[vV](\\d+(?:\\.\\d+)*)\\b");
    /** Version-like numbers: 1.2.3 */
    private static final Pattern PAT_MULTIDOT = Pattern.compile("\\b(\\d+(?:\\.\\d+){2,})\\b");
    /** "الـ5" */
    private static final Pattern PAT_ORDINAL_AL = Pattern.compile("الـ\\s*(\\d{1,3})");
    private static final Pattern PAT_THOUSANDS_FULL = Pattern.compile(
            NOT_AFTER_NUMBER + "(" + THOUSANDS + ")(?!\\d)(?![.,\\u060c\\u066b\\u066c]\\d)");
    private static final Pattern PAT_DECIMAL = Pattern.compile("(?<!\\d[.,،٫])(\\d+)[.,،٫](\\d+)(?![.,،٫]\\d)");
    private static final Pattern PAT_INTEGER = Pattern.compile("(?<!\\d)\\d+(?!\\d)");

    private static final AtomicInteger NEXT_SLOT = new AtomicInteger(0);
    private static final ConcurrentHashMap<Integer, NumberSlot> SLOTS = new ConcurrentHashMap<>();

    /** A number already written out, and the voice that reads it. */
    public static final class NumberSlot {
        public final String text;
        public final String voice;
        public final boolean isArabic;

        public NumberSlot(String text, String voice, boolean isArabic) {
            this.text = text == null ? "" : text;
            this.voice = voice;
            this.isArabic = isArabic;
        }
    }

    /** A replacement of the characters [start, end). */
    private static final class SpanRep {
        final int start;
        final int end;
        final String replacement;

        SpanRep(int start, int end, String replacement) {
            this.start = start;
            this.end = end;
            this.replacement = replacement;
        }
    }

    private NumberRoutingHelper() {
    }

    // ---------------------------------------------------------------------
    // Slots
    // ---------------------------------------------------------------------

    public static char allocateSlot(String text, String voice, boolean isArabic) {
        int slot = (NEXT_SLOT.getAndIncrement() & Integer.MAX_VALUE) % SLOT_COUNT;
        SLOTS.put(slot, new NumberSlot(text, voice, isArabic));
        return (char) (SLOT_BASE + slot);
    }

    public static NumberSlot getSlot(char c) {
        if (c < SLOT_BASE || c > SLOT_END) {
            return null;
        }
        return SLOTS.get(c - SLOT_BASE);
    }

    public static boolean isSlotChar(char c) {
        return c >= SLOT_BASE && c <= SLOT_END && getSlot(c) != null;
    }

    public static boolean hasAnySlot(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (isSlotChar(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /** Replaces number placeholders with their text. */
    public static String resolveAllSlots(String text) {
        if (!hasAnySlot(text)) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= SLOT_BASE && c <= SLOT_END) {
                NumberSlot slot = getSlot(c);
                if (slot != null) {
                    sb.append(slot.text);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------------
    // Default dictionary
    // ---------------------------------------------------------------------

    /**
     * Applies the default dictionary rules without touching placeholders, and
     * skips matches on fully diacritized text (3+ marks) when the rule key
     * itself has no diacritics.
     */
    public static String applyDefaultRulesProtected(String text, List<DictionaryManager.CompiledRule> rules,
                                                    boolean enabled) {
        if (text == null || text.isEmpty() || !enabled || rules == null || rules.isEmpty()) {
            return text;
        }
        int len = text.length();
        boolean[] used = new boolean[len];
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c >= PRIVATE_USE_FIRST && c <= PRIVATE_USE_LAST) {
                used[i] = true;
            }
        }
        // The text as the rules' anchors are written (DictionaryManager.anchorsOf).
        String bare = DictionaryManager.canonicalBare(text);
        List<SpanRep> spans = new ArrayList<>();
        for (DictionaryManager.CompiledRule rule : rules) {
            if (rule == null || rule.pattern == null) {
                continue;
            }
            if (rule.filterChar != 0 && text.indexOf(rule.filterChar) == -1) {
                continue;
            }
            if (!containsAll(bare, rule.anchors)) {
                continue;                               // the pattern cannot match: see anchorsOf
            }
            boolean ruleHasDiacritics = hasArabicDiacritics(rule.original);
            try {
                Matcher matcher = rule.pattern.matcher(text);
                while (matcher.find()) {
                    int start = matcher.start();
                    int end = matcher.end();
                    if (start >= end || start < 0 || end > len || !isSpanFree(used, start, end)) {
                        continue;
                    }
                    if (!ruleHasDiacritics && countArabicDiacritics(text, start, end) >= 3) {
                        continue;
                    }
                    markUsed(used, start, end);
                    spans.add(new SpanRep(start, end, rule.replacement));
                }
            } catch (Exception ignored) {
                // A broken rule must not stop the others.
            }
        }
        return applySpans(text, spans);
    }

    private static boolean containsAll(String text, String[] parts) {
        for (String part : parts) {
            if (text.indexOf(part) < 0) {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------------
    // Routing numbers to a voice
    // ---------------------------------------------------------------------

    /**
     * Replaces the numbers in {@code text} with placeholders read by {@code voice}.
     *
     * @param voiceIsArabic   the number voice is Arabic: numbers are written out
     *                        (and diacritized) here; otherwise they are kept as
     *                        digits for the foreign voice
     * @param diacritize      diacritize the written-out numbers
     * @param pausalEnding    use a pausal ending on a number that ends the text
     */
    public static String routeNumbers(RHVoiceService service, String text, String voice,
                                      boolean voiceIsArabic, boolean diacritize, boolean pausalEnding) {
        if (text == null || text.isEmpty() || voice == null || voice.isEmpty() || AUTO.equalsIgnoreCase(voice)) {
            return text;
        }
        if (!BilingualHelper.hasDigit(text)) {
            return text;
        }
        // A Latin sentence keeps its numbers when the number voice is not Arabic.
        if (!voiceIsArabic && !BilingualHelper.hasArabic(text) && BilingualHelper.hasLatin(text)) {
            return text;
        }
        text = ArabicCountHelper.expandUnits(text);
        Router router = new Router(service, text, voice, voiceIsArabic, diacritize, pausalEnding);
        router.markProtected();
        if (voiceIsArabic) {
            router.routeDurations();
        }
        router.routeColonTimes();
        router.routeSingleTimes();
        router.routeStandaloneTimes();
        router.routeDates();
        router.routeCurrencies();
        router.routePercentages();
        if (voiceIsArabic) {
            router.routeArabicNumbers();
        } else {
            router.routeSecondaryNumbers();
        }
        return applySpans(text, router.spans);
    }

    /** State of one {@link #routeNumbers} call. */
    private static final class Router {
        final RHVoiceService service;
        final String text;
        /** {@link #text} with ASCII digits; same length, used for matching. */
        final String digits;
        final String voice;
        final boolean arabic;
        final boolean diacritize;
        final boolean pausalEnding;
        final int len;
        final boolean[] used;
        final List<SpanRep> spans = new ArrayList<>();

        Router(RHVoiceService service, String text, String voice, boolean arabic,
               boolean diacritize, boolean pausalEnding) {
            this.service = service;
            this.text = text;
            this.digits = BilingualSegmenter.toAsciiDigits(text);
            this.voice = voice;
            this.arabic = arabic;
            this.diacritize = diacritize;
            this.pausalEnding = pausalEnding;
            this.len = text.length();
            this.used = new boolean[len];
        }

        /** Placeholders, emoji (keycaps!), URLs and e-mail addresses are left alone. */
        void markProtected() {
            int i = 0;
            while (i < len) {
                char c = text.charAt(i);
                if (c >= PRIVATE_USE_FIRST && c <= PRIVATE_USE_LAST) {
                    used[i] = true;
                } else {
                    int emojiEnd = EmojiPipelineHelper.findEmojiRunEnd(text, i);
                    if (emojiEnd > i) {
                        markUsed(used, i, emojiEnd);
                        i = emojiEnd;
                        continue;
                    }
                }
                i++;
            }
            Matcher matcher = PAT_PROTECTED_URL_EMAIL.matcher(text);
            while (matcher.find()) {
                markUsed(used, matcher.start(), matcher.end());
            }
        }

        boolean free(Matcher matcher) {
            return isSpanFree(used, matcher.start(), matcher.end());
        }

        void add(int start, int end, String replacement) {
            markUsed(used, start, end);
            spans.add(new SpanRep(start, end, replacement));
        }

        /** Arabic words for the number, processed like the surrounding Arabic text. */
        String piece(String words, boolean atEnd) {
            return processArabicPiece(service, words, diacritize, pausalEnding && atEnd);
        }

        char slot(String content) {
            return allocateSlot(content, voice, arabic);
        }

        String hourWords(int hour) {
            return hour >= 1 && hour <= 12 ? DIAC_ORDINAL_HOURS[hour] : String.valueOf(hour);
        }

        /** The suffix as written, or its Arabic form when it is an Arabic suffix. */
        void appendRawSuffix(StringBuilder sb, String rawSuffix, String arabicSuffix) {
            if (rawSuffix == null || rawSuffix.isEmpty()) {
                return;
            }
            if (isArabicTimeSuffixText(rawSuffix) && !arabicSuffix.isEmpty()) {
                sb.append(' ').append(arabicSuffix);
            } else {
                sb.append(' ').append(rawSuffix);
            }
        }

        /** "3 س 16 د", "03:16:27", "مدة الفيديو 12:45": written out as a duration. */
        void routeDurations() {
            for (ArabicCountHelper.Duration d : ArabicCountHelper.findDurations(digits)) {
                if (isSpanFree(used, d.start, d.end)) {
                    add(d.start, d.end, String.valueOf(allocateSlot(piece(d.words, d.end == len), voice, true)));
                }
            }
        }

        void routeColonTimes() {
            Matcher m = PAT_TIME_COLON.matcher(digits);
            while (m.find()) {
                if (!free(m)) {
                    continue;
                }
                int hour = Integer.parseInt(m.group(2));
                int minute = Integer.parseInt(m.group(3));
                int second = m.group(4) != null ? Integer.parseInt(m.group(4)) : -1;
                if (hour < 0 || hour > 23 || minute < 0 || minute > 59 || second > 59) {
                    continue;
                }
                String label = m.group(1);
                String rawSuffix = m.group(5);
                String suffix = classifyArabicTimeSuffix(rawSuffix);
                if (hour == 0) {
                    if (suffix.isEmpty() && arabic) {
                        suffix = MIDNIGHT;
                    }
                    hour = 12;
                } else if (hour == 12) {
                    if (suffix.isEmpty() && arabic) {
                        suffix = NOON;
                    }
                } else if (hour > 12) {
                    hour -= 12;
                    if (suffix.isEmpty() && arabic) {
                        suffix = EVENING;
                    }
                } else if (suffix.isEmpty() && arabic && m.group(2).startsWith("0")) {
                    suffix = MORNING;
                }

                StringBuilder sb = new StringBuilder();
                if (label != null) {
                    sb.append(HOUR_LABEL);
                }
                if (arabic) {
                    StringBuilder words = new StringBuilder(hourWords(hour));
                    String minuteWords = ArabicTextNormalizer.ArNorm.getDiacMinute(minute);
                    if (!minuteWords.isEmpty()) {
                        words.append(' ').append(minuteWords);
                    }
                    String secondWords = second > 0 ? ArabicCountHelper.clockSeconds(second) : null;
                    if (secondWords != null) {
                        words.append(' ').append(secondWords);
                    }
                    boolean atEnd = suffix.isEmpty() && m.end() == len;
                    sb.append(allocateSlot(piece(words.toString(), atEnd), voice, true));
                    if (!suffix.isEmpty()) {
                        sb.append(' ').append(suffix);
                    }
                } else {
                    String time = m.group(2) + ":" + m.group(3) + (m.group(4) != null ? ":" + m.group(4) : "");
                    sb.append(allocateSlot(time, voice, false));
                    appendRawSuffix(sb, rawSuffix, suffix);
                }
                add(m.start(), m.end(), sb.toString());
            }
        }

        void routeSingleTimes() {
            Matcher m = PAT_TIME_SINGLE.matcher(digits);
            while (m.find()) {
                if (!free(m)) {
                    continue;
                }
                int hour = Integer.parseInt(m.group(2));
                if (hour < 1 || hour > 24) {
                    continue;
                }
                String rawSuffix = m.group(3);
                String suffix = classifyArabicTimeSuffix(rawSuffix);
                if (hour == 24) {
                    if (suffix.isEmpty() && arabic) {
                        suffix = MIDNIGHT;
                    }
                    hour = 12;
                } else if (hour == 12) {
                    if (suffix.isEmpty() && arabic) {
                        suffix = NOON;
                    }
                } else if (hour > 12) {
                    hour -= 12;
                    if (suffix.isEmpty() && arabic) {
                        suffix = EVENING;
                    }
                }
                StringBuilder sb = new StringBuilder(HOUR_LABEL);
                if (arabic) {
                    sb.append(allocateSlot(piece(hourWords(hour), false), voice, true));
                    if (!suffix.isEmpty()) {
                        sb.append(' ').append(suffix);
                    }
                } else {
                    sb.append(allocateSlot(m.group(2), voice, false));
                    appendRawSuffix(sb, rawSuffix, suffix);
                }
                add(m.start(), m.end(), sb.toString());
            }
        }

        void routeStandaloneTimes() {
            Matcher m = PAT_TIME_STANDALONE.matcher(digits);
            while (m.find()) {
                if (!free(m)) {
                    continue;
                }
                int hour = Integer.parseInt(m.group(1));
                String rawSuffix = m.group(2);
                String suffix = classifyArabicTimeSuffix(rawSuffix);
                StringBuilder sb = new StringBuilder();
                if (arabic) {
                    sb.append(allocateSlot(piece(hourWords(hour), false), voice, true));
                    if (!suffix.isEmpty()) {
                        sb.append(' ').append(suffix);
                    }
                } else {
                    sb.append(allocateSlot(m.group(1), voice, false));
                    appendRawSuffix(sb, rawSuffix, suffix);
                }
                add(m.start(), m.end(), sb.toString());
            }
        }

        String dateWords(int day, int month, int year) {
            return ArabicTextNormalizer.ArNorm.ordinalDefinite(day, false) + OF + MONTHS[month] + " "
                    + ArabicTextNormalizer.ArNorm.cardinal(year);
        }

        void routeDates() {
            Matcher m = PAT_DATE_YMD.matcher(digits);
            while (m.find()) {
                if (!free(m)) {
                    continue;
                }
                int year = Integer.parseInt(m.group(1));
                int month = Integer.parseInt(m.group(3));
                int day = Integer.parseInt(m.group(4));
                if (day < 1 || day > 31 || month < 1 || month > 12) {
                    continue;
                }
                String content;
                if (arabic) {
                    content = piece(dateWords(day, month, year), m.end() == len);
                } else if (".".equals(m.group(2))) {
                    content = m.group(1) + ". " + m.group(3) + ". " + m.group(4);
                } else {
                    content = m.group(0);
                }
                add(m.start(), m.end(), String.valueOf(slot(content)));
            }

            m = PAT_DATE_DMY_SLASH.matcher(digits);
            while (m.find()) {
                if (!free(m)) {
                    continue;
                }
                int day = Integer.parseInt(m.group(1));
                int month = Integer.parseInt(m.group(3));
                int year = Integer.parseInt(m.group(4));
                if (day < 1 || day > 31 || month < 1 || month > 12) {
                    continue;
                }
                String content;
                if (arabic) {
                    if (year < 100) {
                        year += year < 50 ? 2000 : 1900;
                    }
                    content = piece(dateWords(day, month, year), m.end() == len);
                } else {
                    content = m.group(0);
                }
                add(m.start(), m.end(), String.valueOf(slot(content)));
            }

            m = PAT_DATE_DMY_DOT.matcher(digits);
            while (m.find()) {
                if (!free(m)) {
                    continue;
                }
                int day = Integer.parseInt(m.group(1));
                int month = Integer.parseInt(m.group(2));
                int year = Integer.parseInt(m.group(3));
                if (day < 1 || day > 31 || month < 1 || month > 12) {
                    continue;
                }
                String content = arabic
                        ? piece(dateWords(day, month, year), m.end() == len)
                        : m.group(1) + ". " + m.group(2) + ". " + m.group(3);
                add(m.start(), m.end(), String.valueOf(slot(content)));
            }
        }

        void routeCurrencies() {
            List<ArabicCurrencyHelper.CurrencyMatch> matches = ArabicCurrencyHelper.findCurrencyMatches(digits);
            for (ArabicCurrencyHelper.CurrencyMatch match : matches) {
                if (!isSpanFree(used, match.start, match.end)) {
                    continue;
                }
                StringBuilder sb = new StringBuilder();
                if (arabic) {
                    String amount = PAT_THOUSANDS_STRICT.matcher(match.amountRaw).matches()
                            ? match.amountRaw.replace(",", "").replace("٬", "")
                            : match.amountRaw.replace(',', '.').replace('،', '.').replace('٫', '.');
                    int dot = amount.indexOf('.');
                    String whole = dot < 0 ? amount : amount.substring(0, dot);
                    sb.append(allocateSlot(piece(ArabicTextNormalizer.ArNorm.cardinal(whole), false), voice, true));
                    sb.append(' ').append(match.unitArabic);
                    if (dot >= 0) {
                        String fraction = amount.substring(dot + 1);
                        if (!fraction.isEmpty() && !isAllZeros(fraction)) {
                            // Hundredths: the first two digits of the fraction.
                            String cents = ArabicTextNormalizer.ArNorm.cardinal((fraction + "00").substring(0, 2));
                            sb.append(AND);
                            sb.append(allocateSlot(piece(cents, false), voice, true));
                        }
                    }
                } else {
                    sb.append(allocateSlot(cleanAmountForSecondary(match.amountRaw), voice, false));
                    sb.append(' ').append(match.unitArabic);
                }
                add(match.start, match.end, sb.toString());
            }
        }

        void routePercentages() {
            routePercentPattern(PAT_PERCENT_SAFE, PERCENT);
            routePercentPattern(PAT_PERCENT_ARABIC, PERCENT);
            routePercentPattern(PAT_PERMILLE_SAFE, PER_MILLE);
        }

        private void routePercentPattern(Pattern pattern, String unit) {
            Matcher m = pattern.matcher(digits);
            while (m.find()) {
                if (!free(m)) {
                    continue;
                }
                String amount = m.group(1);
                String content = arabic
                        ? piece(decimalWordsArabic(amount), false)
                        : cleanAmountForSecondary(amount);
                add(m.start(), m.end(), slot(content) + unit);
            }
        }

        /** Remaining numbers, written out in Arabic. */
        void routeArabicNumbers() {
            Matcher m = PAT_MULTIDOT.matcher(digits);
            while (m.find()) {
                if (!free(m)) {
                    continue;
                }
                String[] parts = m.group(1).split("\\.");
                StringBuilder words = new StringBuilder();
                for (int i = 0; i < parts.length; i++) {
                    if (i > 0) {
                        words.append(POINT);
                    }
                    words.append(LeadingZeroHelper.formatCardinalPreservingLeadingZeros(parts[i]));
                }
                addArabicNumber(m, words.toString());
            }
            m = PAT_ORDINAL_AL.matcher(digits);
            while (m.find()) {
                if (free(m)) {
                    addArabicNumber(m, ArabicTextNormalizer.ArNorm.ordinalDefinite(Integer.parseInt(m.group(1)), false));
                }
            }
            m = PAT_THOUSANDS_FULL.matcher(digits);
            while (m.find()) {
                if (free(m)) {
                    addArabicNumber(m, decimalWordsArabic(m.group(1)));
                }
            }
            m = PAT_DECIMAL.matcher(digits);
            while (m.find()) {
                if (free(m)) {
                    String number = m.group(0);
                    if (number.indexOf('.') > 0 && ArabicCountHelper.isVersionContext(digits, m.start(), false)) {
                        addArabicNumber(m, LeadingZeroHelper.formatCardinalPreservingLeadingZeros(m.group(1))
                                + POINT + LeadingZeroHelper.formatCardinalPreservingLeadingZeros(m.group(2)));
                    } else {
                        addArabicNumber(m, decimalWordsArabic(number));
                    }
                }
            }
            m = PAT_INTEGER.matcher(digits);
            while (m.find()) {
                if (!free(m)) {
                    continue;
                }
                ArabicCountHelper.Counted counted = ArabicCountHelper.counted(digits, m.start(), m.end());
                if (counted != null && isSpanFree(used, m.start(), counted.end)) {
                    String content = piece(counted.words, counted.end == len);
                    add(m.start(), counted.end, String.valueOf(allocateSlot(content, voice, true)));
                } else {
                    addArabicNumber(m, LeadingZeroHelper.formatCardinalPreservingLeadingZeros(m.group(0)));
                }
            }
        }

        private void addArabicNumber(Matcher m, String words) {
            String content = piece(words, m.end() == len);
            add(m.start(), m.end(), String.valueOf(allocateSlot(content, voice, true)));
        }

        /** Remaining numbers, kept as digits for the secondary voice. */
        void routeSecondaryNumbers() {
            Matcher m = PAT_THOUSANDS_FULL.matcher(digits);
            while (m.find()) {
                if (free(m)) {
                    add(m.start(), m.end(), String.valueOf(allocateSlot(cleanAmountForSecondary(m.group(1)), voice, false)));
                }
            }
            m = PAT_MULTIDOT.matcher(digits);
            while (m.find()) {
                if (free(m)) {
                    add(m.start(), m.end(), String.valueOf(allocateSlot(m.group(1), voice, false)));
                }
            }
            m = PAT_DECIMAL.matcher(digits);
            while (m.find()) {
                if (free(m)) {
                    add(m.start(), m.end(), String.valueOf(allocateSlot(cleanAmountForSecondary(m.group(0)), voice, false)));
                }
            }
        }
    }

    /** Diacritizes and finishes an Arabic number reading like other Arabic text. */
    private static String processArabicPiece(RHVoiceService service, String words,
                                             boolean diacritize, boolean pausalEnding) {
        if (words == null || words.trim().isEmpty()) {
            return words;
        }
        String result = diacritize && service != null ? service.diacritizeArabicChunk(words) : words;
        result = FasihPrepHelper.tanweenPost(result);
        if (pausalEnding && !PausePunctuationHelper.isSuppressSukunActive()) {
            result = FasihPrepHelper.tanweenPost(FasihPrepHelper.pausalEnding(result));
        }
        return FasihPrepHelper.markWasl(result);
    }

    // ---------------------------------------------------------------------
    // Date and time expansion for the Arabic normalizer
    // ---------------------------------------------------------------------

    /** Writes out dates (2024-01-15, 15/01/2024, 15.01.2024) in Arabic. */
    public static String expandDatesArNorm(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = PAT_DATE_YMD.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            int year = Integer.parseInt(m.group(1));
            int month = Integer.parseInt(m.group(3));
            int day = Integer.parseInt(m.group(4));
            String words = isValidDayMonth(day, month) ? dateWordsArNorm(day, month, year) : m.group(0);
            m.appendReplacement(sb, Matcher.quoteReplacement(words));
        }
        m.appendTail(sb);

        m = PAT_DATE_DMY_SLASH.matcher(sb.toString());
        sb = new StringBuffer();
        while (m.find()) {
            int day = Integer.parseInt(m.group(1));
            int month = Integer.parseInt(m.group(3));
            int year = Integer.parseInt(m.group(4));
            String words;
            if (isValidDayMonth(day, month)) {
                if (year < 100) {
                    year += year < 50 ? 2000 : 1900;
                }
                words = dateWordsArNorm(day, month, year);
            } else {
                words = m.group(0);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(words));
        }
        m.appendTail(sb);

        m = PAT_DATE_DMY_DOT.matcher(sb.toString());
        sb = new StringBuffer();
        while (m.find()) {
            int day = Integer.parseInt(m.group(1));
            int month = Integer.parseInt(m.group(2));
            int year = Integer.parseInt(m.group(3));
            String words = isValidDayMonth(day, month) ? dateWordsArNorm(day, month, year) : m.group(0);
            m.appendReplacement(sb, Matcher.quoteReplacement(words));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean isValidDayMonth(int day, int month) {
        return day >= 1 && day <= 31 && month >= 1 && month <= 12;
    }

    private static String dateWordsArNorm(int day, int month, int year) {
        return ArabicTextNormalizer.ArNorm.ordinalDefinite(day, false) + OF + MONTHS[month] + " "
                + ArabicTextNormalizer.ArNorm.cardinal(year);
    }

    /** Writes out times (10:30 م, الساعة 5, 7pm) in Arabic. */
    public static String expandTimesArNorm(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = PAT_TIME_COLON.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            int hour = Integer.parseInt(m.group(2));
            int minute = Integer.parseInt(m.group(3));
            int second = m.group(4) != null ? Integer.parseInt(m.group(4)) : -1;
            String words;
            if (hour < 0 || hour > 23 || minute < 0 || minute > 59 || second > 59) {
                words = m.group(0);
            } else {
                String label = m.group(1) == null ? "" : HOUR_LABEL;
                String suffix = classifyArabicTimeSuffix(m.group(5));
                if (hour == 0) {
                    if (suffix.isEmpty()) {
                        suffix = MIDNIGHT;
                    }
                    hour = 12;
                } else if (hour == 12) {
                    if (suffix.isEmpty()) {
                        suffix = NOON;
                    }
                } else if (hour > 12) {
                    hour -= 12;
                    if (suffix.isEmpty()) {
                        suffix = EVENING;
                    }
                } else if (suffix.isEmpty() && m.group(2).startsWith("0")) {
                    suffix = MORNING;
                }
                StringBuilder out = new StringBuilder();
                out.append(label).append(hourWordsArNorm(hour));
                String minuteWords = ArabicTextNormalizer.ArNorm.getDiacMinute(minute);
                if (!minuteWords.isEmpty()) {
                    out.append(' ').append(minuteWords);
                }
                String secondWords = second > 0 ? ArabicCountHelper.clockSeconds(second) : null;
                if (secondWords != null) {
                    out.append(' ').append(secondWords);
                }
                if (!suffix.isEmpty()) {
                    out.append(' ').append(suffix);
                }
                words = out.toString();
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(words));
        }
        m.appendTail(sb);

        m = PAT_TIME_SINGLE.matcher(sb.toString());
        sb = new StringBuffer();
        while (m.find()) {
            int hour = Integer.parseInt(m.group(2));
            String words;
            if (hour < 1 || hour > 24) {
                words = m.group(0);
            } else {
                String suffix = classifyArabicTimeSuffix(m.group(3));
                if (hour == 24) {
                    if (suffix.isEmpty()) {
                        suffix = MIDNIGHT;
                    }
                    hour = 12;
                } else if (hour == 12) {
                    if (suffix.isEmpty()) {
                        suffix = NOON;
                    }
                } else if (hour > 12) {
                    hour -= 12;
                    if (suffix.isEmpty()) {
                        suffix = EVENING;
                    }
                }
                words = HOUR_LABEL + hourWordsArNorm(hour) + (suffix.isEmpty() ? "" : " " + suffix);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(words));
        }
        m.appendTail(sb);

        m = PAT_TIME_STANDALONE.matcher(sb.toString());
        sb = new StringBuffer();
        while (m.find()) {
            int hour = Integer.parseInt(m.group(1));
            String suffix = classifyArabicTimeSuffix(m.group(2));
            String words = hourWordsArNorm(hour) + (suffix.isEmpty() ? "" : " " + suffix);
            m.appendReplacement(sb, Matcher.quoteReplacement(words));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String hourWordsArNorm(int hour) {
        return hour >= 1 && hour <= 12 ? DIAC_ORDINAL_HOURS[hour] : String.valueOf(hour);
    }

    /** "ص", "صباحا", "am" → morning; "م", "مساء", "pm" → evening; otherwise "". */
    private static String classifyArabicTimeSuffix(String suffix) {
        if (suffix == null || suffix.isEmpty()) {
            return "";
        }
        String lower = suffix.toLowerCase();
        if (lower.contains("ص") || lower.contains("am") || lower.contains("a.m")) {
            return MORNING;
        }
        if (lower.contains("م") || lower.contains("pm") || lower.contains("p.m")) {
            return EVENING;
        }
        return "";
    }

    private static boolean isArabicTimeSuffixText(String suffix) {
        if (suffix == null || suffix.isEmpty()) {
            return false;
        }
        return suffix.contains("ص") || suffix.contains("م") || suffix.contains("صباح") || suffix.contains("مساء");
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    /** "1,250.5" → "ألف ومئتان وخمسون فاصلة خمسة". */
    private static String decimalWordsArabic(String number) {
        String ascii = BilingualSegmenter.toAsciiDigits(number);
        String wholePart;
        String fraction;
        if (PAT_THOUSANDS_STRICT.matcher(ascii).matches()) {
            String plain = ascii.replace(",", "").replace("٬", "");
            int dot = plain.indexOf('.');
            if (dot < 0) {
                return LeadingZeroHelper.formatCardinalPreservingLeadingZeros(plain);
            }
            wholePart = plain.substring(0, dot);
            fraction = plain.substring(dot + 1);
        } else {
            String[] parts = ascii.split("[.,\\u060c\\u066b]", 2);
            if (parts.length != 2) {
                return LeadingZeroHelper.formatCardinalPreservingLeadingZeros(ascii);
            }
            wholePart = parts[0];
            fraction = parts[1];
        }
        String whole = LeadingZeroHelper.formatCardinalPreservingLeadingZeros(wholePart);
        if ("0".equals(fraction) || "00".equals(fraction)) {
            return whole + DECIMAL_ZERO;
        }
        return whole + DECIMAL_COMMA + ArabicTextNormalizer.ArNorm.spellDigits(fraction);
    }

    /** Amount for a foreign voice: ASCII digits, "." as decimal point, "," only for thousands. */
    private static String cleanAmountForSecondary(String amount) {
        if (amount == null || amount.isEmpty()) {
            return amount;
        }
        String ascii = BilingualSegmenter.toAsciiDigits(amount);
        boolean grouped = PAT_THOUSANDS_STRICT.matcher(ascii).matches();
        String result = ascii.replace('٬', ',');
        if (grouped) {
            return result;
        }
        return result.replace('٫', '.').replace('،', '.').replace(',', '.');
    }

    private static boolean hasArabicDiacritics(String text) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'ً' && c <= 'ْ') || c == 'ٰ') {
                return true;
            }
        }
        return false;
    }

    private static int countArabicDiacritics(String text, int start, int end) {
        int count = 0;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c >= 'ً' && c <= 'ْ') {
                count++;
            }
        }
        return count;
    }

    private static boolean isAllZeros(String digits) {
        for (int i = 0; i < digits.length(); i++) {
            if (digits.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }

    private static boolean isSpanFree(boolean[] used, int start, int end) {
        if (start < 0 || end > used.length || start >= end) {
            return false;
        }
        for (int i = start; i < end; i++) {
            if (used[i]) {
                return false;
            }
        }
        return true;
    }

    private static void markUsed(boolean[] used, int start, int end) {
        for (int i = start; i < end; i++) {
            used[i] = true;
        }
    }

    /** Replaces the spans (sorted by start) in {@code text}. */
    private static String applySpans(String text, List<SpanRep> spans) {
        if (spans.isEmpty()) {
            return text;
        }
        if (spans.size() > 1) {
            Collections.sort(spans, (a, b) -> Integer.compare(a.start, b.start));
        }
        int len = text.length();
        StringBuilder sb = new StringBuilder(len + 32);
        int last = 0;
        for (SpanRep span : spans) {
            sb.append(text, last, span.start);
            sb.append(span.replacement);
            last = span.end;
        }
        sb.append(text, last, len);
        return sb.toString();
    }
}
