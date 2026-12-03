package org.pbt.fasih;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads amounts of money in Arabic: "50 $", "$50", "50 دولار", "USD 50", "50 ر.س" and the
 * abbreviations written alone ("ر.س" → "ريال سعودي"). The curated list below is extended by the
 * "currency" entries of the default dictionary.
 */
public final class ArabicCurrencyHelper {

    private static final String WORD_LEFT_BOUNDARY = "(?<![A-Za-z0-9_\\u0621-\\u064A\\u064B-\\u065F\\u0670\\u0671])";
    private static final String WORD_RIGHT_BOUNDARY = "(?![A-Za-z0-9_\\u0621-\\u064A\\u064B-\\u065F\\u0660-\\u0669\\u0670\\u0671\\u06F0-\\u06F9])";

    /** ISO codes that are also ordinary words or names, so they are only read after a number. */
    private static final Set<String> AMBIGUOUS_PRE_CODES = Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList("TRY", "MAD")));

    /** Abbreviations read on their own, without a number. */
    private static final Map<String, String> STANDALONE_DOTTED;
    private static final Pattern STANDALONE_DOTTED_PATTERN;

    /** Currency tables and patterns, replaced as a whole so readers never see a half-built set. */
    private static final class Tables {
        final Map<String, String> all;          // every currency, longest name first
        final Map<String, String> beforeNumber; // currencies that may also come before the number
        final Pattern afterNumberPattern;
        final Pattern beforeNumberPattern;      // null when no currency may come first

        Tables(Map<String, String> all, Map<String, String> beforeNumber) {
            this.all = all;
            this.beforeNumber = beforeNumber;
            this.afterNumberPattern = compileAfterNumber(new ArrayList<>(all.keySet()));
            this.beforeNumberPattern = beforeNumber.isEmpty() ? null : compileBeforeNumber(new ArrayList<>(beforeNumber.keySet()));
        }
    }

    private static volatile Tables tables;
    private static volatile int lastDictCurrencyCount = -1;

    /** An amount of money found in a text. */
    public static final class CurrencyMatch {
        public final int start;
        public final int end;
        public final String amountRaw;
        public final String unitArabic;

        public CurrencyMatch(int start, int end, String amountRaw, String unitArabic) {
            this.start = start;
            this.end = end;
            this.amountRaw = amountRaw;
            this.unitArabic = unitArabic;
        }
    }

    static {
        Map<String, String> dotted = new LinkedHashMap<>();
        putWithDot(dotted, "ر.س", "رِيَال سُعُودِي");
        putWithDot(dotted, "ر.ي", "رِيَال يَمَنِي");
        putWithDot(dotted, "د.إ", "دِرْهَم إِمَارَاتِي");
        putWithDot(dotted, "ج.م", "جُنَيْه مِصْرِي");
        putWithDot(dotted, "د.ك", "دِينَار كُوَيْتِي");
        putWithDot(dotted, "ر.ق", "رِيَال قَطَرِي");
        putWithDot(dotted, "ر.ع", "رِيَال عُمَانِي");
        putWithDot(dotted, "د.ب", "دِينَار بَحْرَيْنِي");
        putWithDot(dotted, "د.أ", "دِينَار أُرْدُنِي");
        putWithDot(dotted, "د.ع", "دِينَار عِرَاقِي");
        putWithDot(dotted, "ل.ل", "لِيرَة لُبْنَانِيَّة");
        putWithDot(dotted, "ل.س", "لِيرَة سُورِيَّة");
        putWithDot(dotted, "د.م", "دِرْهَم مَغْرِبِي");
        putWithDot(dotted, "د.ت", "دِينَار تُونُسِي");
        putWithDot(dotted, "د.ج", "دِينَار جَزَائِرِي");
        putWithDot(dotted, "د.ل", "دِينَار لِيبِي");
        putWithDot(dotted, "ج.س", "جُنَيْه سُودَانِي");
        putWithDot(dotted, "أ.م", "أُوقِيَّة مُورِيتَانِيَّة");        STANDALONE_DOTTED = Collections.unmodifiableMap(dotted);
        STANDALONE_DOTTED_PATTERN = compileStandaloneDotted();
        tables = buildTables(Collections.<String, String>emptyMap());
    }

    private ArabicCurrencyHelper() {
    }

    /** Reads every amount of money and standalone abbreviation in {@code text}. */
    public static String xCurrency(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        Tables t = currentTables();
        String out = replaceAmounts(text, t.afterNumberPattern, t.all, 2, 1);
        if (t.beforeNumberPattern != null) {
            out = replaceAmounts(out, t.beforeNumberPattern, t.beforeNumber, 1, 2);
        }
        return replaceStandaloneDotted(out);
    }

    /** Reads abbreviations such as "ر.س" written without a number. */
    public static String xStandaloneDotted(String text) {
        if (text == null || text.isEmpty() || text.indexOf('.') < 0) {
            return text;
        }
        currentTables();
        return replaceStandaloneDotted(text);
    }

    /** The amounts of money in {@code text}, in order, without overlaps (after-number forms win). */
    public static List<CurrencyMatch> findCurrencyMatches(String text) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyList();
        }
        Tables t = currentTables();
        List<CurrencyMatch> matches = new ArrayList<>();
        boolean[] taken = new boolean[text.length()];
        Matcher m = t.afterNumberPattern.matcher(text);
        while (m.find()) {
            String unit = t.all.get(m.group(2));
            if (unit != null && m.start() < m.end()) {
                matches.add(new CurrencyMatch(m.start(), m.end(), m.group(1), unit));
                markTaken(taken, m.start(), m.end());
            }
        }
        if (t.beforeNumberPattern != null) {
            m = t.beforeNumberPattern.matcher(text);
            while (m.find()) {
                int start = m.start();
                int end = m.end();
                if (start >= end || isAnyTaken(taken, start, end)) {
                    continue;
                }
                String unit = t.beforeNumber.get(m.group(1));
                if (unit != null) {
                    matches.add(new CurrencyMatch(start, end, m.group(2), unit));
                    markTaken(taken, start, end);
                }
            }
        }
        if (matches.size() > 1) {
            Collections.sort(matches, (a, b) -> Integer.compare(a.start, b.start));
        }
        return matches;
    }

    private static void markTaken(boolean[] taken, int start, int end) {
        for (int i = start; i < end; i++) {
            taken[i] = true;
        }
    }

    private static boolean isAnyTaken(boolean[] taken, int start, int end) {
        for (int i = start; i < end; i++) {
            if (taken[i]) {
                return true;
            }
        }
        return false;
    }

    /** Replaces each match by its reading; unknown currencies are left as written. */
    private static String replaceAmounts(String text, Pattern pattern, Map<String, String> units,
                                         int currencyGroup, int amountGroup) {
        Matcher m = pattern.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuffer out = new StringBuffer();
        do {
            String unit = units.get(m.group(currencyGroup));
            String reading = unit != null ? ArabicNumberHelper.amountWords(m.group(amountGroup), unit) : m.group();
            m.appendReplacement(out, Matcher.quoteReplacement(reading));
        } while (m.find());
        m.appendTail(out);
        return out.toString();
    }

    private static String replaceStandaloneDotted(String text) {
        Matcher m = STANDALONE_DOTTED_PATTERN.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuffer out = new StringBuffer();
        do {
            String name = STANDALONE_DOTTED.get(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(name != null ? name : m.group()));
        } while (m.find());
        m.appendTail(out);
        return out.toString();
    }

    /** Rebuilds the tables when the default dictionary's currencies changed. */
    private static Tables currentTables() {
        Map<String, String> fromDictionary = DictionaryManager.getCurrencies();
        int count = fromDictionary == null ? 0 : fromDictionary.size();
        if (count != lastDictCurrencyCount) {
            synchronized (ArabicCurrencyHelper.class) {
                fromDictionary = DictionaryManager.getCurrencies();
                count = fromDictionary == null ? 0 : fromDictionary.size();
                if (count != lastDictCurrencyCount) {
                    tables = buildTables(fromDictionary);
                    lastDictCurrencyCount = count;
                }
            }
        }
        return tables;
    }

    private static Tables buildTables(Map<String, String> fromDictionary) {
        Map<String, String> merged = new HashMap<>();
        seedCuratedCurrencies(merged);
        if (fromDictionary != null) {
            for (Map.Entry<String, String> entry : fromDictionary.entrySet()) {
                String key = entry.getKey();
                if (key != null && !key.trim().isEmpty() && entry.getValue() != null) {
                    merged.put(key.trim(), entry.getValue().trim());
                }
            }
        }
        Map<String, String> all = new LinkedHashMap<>();
        Map<String, String> beforeNumber = new LinkedHashMap<>();
        for (String name : sortLongestFirst(merged.keySet())) {
            String unit = merged.get(name);
            all.put(name, unit);
            if (mayComeBeforeNumber(name)) {
                beforeNumber.put(name, unit);
            }
        }
        return new Tables(all, beforeNumber);
    }

    /** Group 1: the amount; group 2: the currency after it. */
    private static Pattern compileAfterNumber(List<String> names) {
        StringBuilder alternatives = new StringBuilder(names.size() * 12);
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                alternatives.append('|');
            }
            String name = names.get(i);
            alternatives.append(Pattern.quote(name));
            if (isWordChar(name.charAt(name.length() - 1))) {
                alternatives.append(WORD_RIGHT_BOUNDARY);
            }
        }
        return Pattern.compile(ArabicNumberHelper.BOUNDARY_LEFT + ArabicNumberHelper.CURRENCY_NUMBER_CORE
                + "\\s*" + firstCharLookahead(names) + "(" + alternatives + ")(?!\\d)");
    }

    /** Group 1: the currency; group 2: the amount after it. */
    private static Pattern compileBeforeNumber(List<String> names) {
        StringBuilder alternatives = new StringBuilder(names.size() * 10);
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                alternatives.append('|');
            }
            String name = names.get(i);
            if (isWordChar(name.charAt(0))) {
                alternatives.append(WORD_LEFT_BOUNDARY);
            }
            alternatives.append(Pattern.quote(name));
        }
        return Pattern.compile(firstCharLookahead(names) + "(" + alternatives + ")\\s*"
                + ArabicNumberHelper.CURRENCY_NUMBER_CORE + ArabicNumberHelper.BOUNDARY_RIGHT);
    }

    /**
     * "(?=[...])": the first characters of {@code names}. A match of the alternatives can only start
     * there, so this changes no match; it only spares trying every name at every other position.
     */
    private static String firstCharLookahead(List<String> names) {
        StringBuilder chars = new StringBuilder();
        Set<Integer> seen = new java.util.HashSet<>();
        for (String name : names) {
            if (name.isEmpty()) {
                return "";                                     // an empty name could match anywhere
            }
            int c = name.codePointAt(0);
            if (seen.add(c)) {
                chars.append("\\x{").append(Integer.toHexString(c)).append('}');
            }
        }
        return chars.length() == 0 ? "" : "(?=[" + chars + "])";
    }

    private static Pattern compileStandaloneDotted() {
        List<String> names = sortLongestFirst(STANDALONE_DOTTED.keySet());
        StringBuilder alternatives = new StringBuilder(names.size() * 10);
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                alternatives.append('|');
            }
            String name = names.get(i);
            alternatives.append(Pattern.quote(name));
            if (isWordChar(name.charAt(name.length() - 1))) {
                alternatives.append(WORD_RIGHT_BOUNDARY);
            }
        }
        return Pattern.compile(firstCharLookahead(names) + WORD_LEFT_BOUNDARY + "(" + alternatives + ")");
    }

    /** Symbols ($, €), a few written names, and ISO codes other than the ambiguous ones. */
    private static boolean mayComeBeforeNumber(String name) {
        if (hasCurrencySymbol(name) || "دُولاَر".equals(name) || "رِيَال سُعُودِي".equals(name)
                || "دِرْهَم إِمَارَاتِي".equals(name)) {
            return true;
        }
        return isIsoCode(name) && !AMBIGUOUS_PRE_CODES.contains(name);
    }

    private static boolean isIsoCode(String name) {
        if (name.length() != 3 && name.length() != 4) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 'A' || c > 'Z') {
                return false;
            }
        }
        return true;
    }

    private static boolean hasCurrencySymbol(String name) {
        for (int i = 0; i < name.length(); i++) {
            if (Character.getType(name.charAt(i)) == Character.CURRENCY_SYMBOL) {
                return true;
            }
        }
        return false;
    }

    private static boolean isWordChar(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_'
                || (c >= '\u0621' && c <= '\u064A') || (c >= '\u064B' && c <= '\u065F')
                || c == '\u0670' || c == '\u0671';
    }

    private static void putWithDot(Map<String, String> map, String name, String reading) {
        map.put(name, reading);
        map.put(name + ".", reading);
    }

    private static List<String> sortLongestFirst(Set<String> names) {
        List<String> sorted = new ArrayList<>(names);
        Collections.sort(sorted, (a, b) -> {
            int byLength = Integer.compare(b.length(), a.length());
            return byLength != 0 ? byLength : a.compareTo(b);
        });
        return sorted;
    }

    private static void seedCuratedCurrencies(Map<String, String> currencies) {
        currencies.put("$", "دُولَاراً");
        currencies.put("US$", "دُولَاراً أَمْرِيكِيّاً");
        currencies.put("CA$", "دُولَاراً كَنَدِيّاً");
        currencies.put("AU$", "دُولَاراً أُسْتُرَالِيّاً");
        currencies.put("£", "جُنَيْهاً");
        currencies.put("€", "يُورُو");
        currencies.put("¥", "يِين");
        currencies.put("₹", "رُوبِيَّةً هِنْدِيَّةً");
        currencies.put("₽", "رُوبْلاً رُوسِيّاً");
        currencies.put("₺", "لِيرَةً تُرْكِيَّةً");
        currencies.put("₪", "شِيكِلاً");
        currencies.put("₩", "وُوناً كُورِيّاً");
        currencies.put("₿", "بِيتْكُوين");
        currencies.put("R$", "رِيَالاً بَرَازِيلِيّاً");
        currencies.put("﷼", "رِيَالاً");
        currencies.put("USD", "دُولَاراً");
        currencies.put("EUR", "يُورُو");
        currencies.put("GBP", "جُنَيْهاً إِسْتِرْلِينِيّاً");
        currencies.put("JPY", "يِيناً يَابَانِيّاً");
        currencies.put("CNY", "يُوَاناً صِينِيّاً");
        currencies.put("CHF", "فَرَنْكاً سُوِيسْرِيّاً");
        currencies.put("CAD", "دُولَاراً كَنَدِيّاً");
        currencies.put("AUD", "دُولَاراً أُسْتُرَالِيّاً");
        currencies.put("TRY", "لِيرَةً تُرْكِيَّةً");
        currencies.put("RUB", "رُوبْلاً رُوسِيّاً");
        currencies.put("INR", "رُوبِيَّةً هِنْدِيَّةً");
        currencies.put("PKR", "رُوبِيَّةً بَاكِسْتَانِيَّةً");
        currencies.put("KRW", "وُوناً كُورِيّاً");
        currencies.put("BRL", "رِيَالاً بَرَازِيلِيّاً");
        currencies.put("ILS", "شِيكِلاً");
        currencies.put("BTC", "بِيتْكُوين");
        currencies.put("ETH", "إِيثِرْيُوم");
        currencies.put("USDT", "دُولَاراً رَقْمِيّاً");
        currencies.put("SAR", "رِيَالاً سَعُودِيّاً");
        putWithDot(currencies, "ر.س", "رِيَالاً سَعُودِيّاً");
        currencies.put("ريال سعودي", "رِيَالاً سَعُودِيّاً");
        currencies.put("رِيَال سُعُودِي", "رِيَالاً سَعُودِيّاً");
        currencies.put("YER", "رِيَالاً يَمَنِيّاً");
        putWithDot(currencies, "ر.ي", "رِيَالاً يَمَنِيّاً");
        currencies.put("ريال يمني", "رِيَالاً يَمَنِيّاً");
        currencies.put("AED", "دِرْهَماً إِمَارَاتِيّاً");
        putWithDot(currencies, "د.إ", "دِرْهَماً إِمَارَاتِيّاً");
        currencies.put("درهم إماراتي", "دِرْهَماً إِمَارَاتِيّاً");
        currencies.put("درهم اماراتي", "دِرْهَماً إِمَارَاتِيّاً");
        currencies.put("دِرْهَم إِمَارَاتِي", "دِرْهَماً إِمَارَاتِيّاً");
        currencies.put("دُولاَر", "دُولَاراً");
        currencies.put("EGP", "جُنَيْهاً مِصْرِيّاً");
        putWithDot(currencies, "ج.م", "جُنَيْهاً مِصْرِيّاً");
        currencies.put("جنيه مصري", "جُنَيْهاً مِصْرِيّاً");
        currencies.put("جنيها مصريا", "جُنَيْهاً مِصْرِيّاً");
        currencies.put("جنيهاً مصرياً", "جُنَيْهاً مِصْرِيّاً");
        currencies.put("جنيهًا مصريًا", "جُنَيْهاً مِصْرِيّاً");
        currencies.put("KWD", "دِينَاراً كُوَيْتِيّاً");
        putWithDot(currencies, "د.ك", "دِينَاراً كُوَيْتِيّاً");
        currencies.put("دينار كويتي", "دِينَاراً كُوَيْتِيّاً");
        currencies.put("QAR", "رِيَالاً قَطَرِيّاً");
        putWithDot(currencies, "ر.ق", "رِيَالاً قَطَرِيّاً");
        currencies.put("ريال قطري", "رِيَالاً قَطَرِيّاً");
        currencies.put("OMR", "رِيَالاً عُمَانِيّاً");
        putWithDot(currencies, "ر.ع", "رِيَالاً عُمَانِيّاً");
        currencies.put("ريال عماني", "رِيَالاً عُمَانِيّاً");
        currencies.put("BHD", "دِينَاراً بَحْرَيْنِيّاً");
        putWithDot(currencies, "د.ب", "دِينَاراً بَحْرَيْنِيّاً");
        currencies.put("دينار بحريني", "دِينَاراً بَحْرَيْنِيّاً");
        currencies.put("JOD", "دِينَاراً أُرْدُنِيّاً");
        putWithDot(currencies, "د.أ", "دِينَاراً أُرْدُنِيّاً");
        currencies.put("دينار أردني", "دِينَاراً أُرْدُنِيّاً");
        currencies.put("دينار اردني", "دِينَاراً أُرْدُنِيّاً");
        currencies.put("IQD", "دِينَاراً عِرَاقِيّاً");
        putWithDot(currencies, "د.ع", "دِينَاراً عِرَاقِيّاً");
        currencies.put("دينار عراقي", "دِينَاراً عِرَاقِيّاً");
        currencies.put("LBP", "لِيرَةً لُبْنَانِيَّةً");
        putWithDot(currencies, "ل.ل", "لِيرَةً لُبْنَانِيَّةً");
        currencies.put("ليرة لبنانية", "لِيرَةً لُبْنَانِيَّةً");
        currencies.put("SYP", "لِيرَةً سُورِيَّةً");
        putWithDot(currencies, "ل.س", "لِيرَةً سُورِيَّةً");
        currencies.put("ليرة سورية", "لِيرَةً سُورِيَّةً");
        currencies.put("MAD", "دِرْهَماً مَغْرِبِيّاً");
        putWithDot(currencies, "د.م", "دِرْهَماً مَغْرِبِيّاً");
        currencies.put("درهم مغربي", "دِرْهَماً مَغْرِبِيّاً");
        currencies.put("TND", "دِينَاراً تُونُسِيّاً");
        putWithDot(currencies, "د.ت", "دِينَاراً تُونُسِيّاً");
        currencies.put("دينار تونسي", "دِينَاراً تُونُسِيّاً");
        currencies.put("DZD", "دِينَاراً جَزَائِرِيّاً");
        putWithDot(currencies, "د.ج", "دِينَاراً جَزَائِرِيّاً");
        currencies.put("دينار جزائري", "دِينَاراً جَزَائِرِيّاً");
        currencies.put("LYD", "دِينَاراً لِيبِيّاً");
        putWithDot(currencies, "د.ل", "دِينَاراً لِيبِيّاً");
        currencies.put("دينار ليبي", "دِينَاراً لِيبِيّاً");
        currencies.put("SDG", "جُنَيْهاً سُودَانِيّاً");
        putWithDot(currencies, "ج.س", "جُنَيْهاً سُودَانِيّاً");
        currencies.put("جنيه سوداني", "جُنَيْهاً سُودَانِيّاً");
        currencies.put("MRU", "أُوقِيَّةً مُورِيتَانِيَّةً");
        putWithDot(currencies, "أ.م", "أُوقِيَّةً مُورِيتَانِيَّةً");
        currencies.put("أوقية موريتانية", "أُوقِيَّةً مُورِيتَانِيَّةً");
        currencies.put("اوقية موريتانية", "أُوقِيَّةً مُورِيتَانِيَّةً");
        currencies.put("أوقية", "أُوقِيَّةً");
        currencies.put("اوقية", "أُوقِيَّةً");
        currencies.put("DJF", "فَرَنْكاً جِيبُوتِيّاً");
        currencies.put("فرنك جيبوتي", "فَرَنْكاً جِيبُوتِيّاً");
        currencies.put("SOS", "شِلْناً صُومَالِيّاً");
        currencies.put("شلن صومالي", "شِلْناً صُومَالِيّاً");
        currencies.put("KMF", "فَرَنْكاً قُمَرِيّاً");
        currencies.put("فرنك قمري", "فَرَنْكاً قُمَرِيّاً");
        currencies.put("دولار أمريكي", "دُولَاراً أَمْرِيكِيّاً");
        currencies.put("دولار امريكي", "دُولَاراً أَمْرِيكِيّاً");
        currencies.put("دولار كندي", "دُولَاراً كَنَدِيّاً");
        currencies.put("دولار أسترالي", "دُولَاراً أُسْتُرَالِيّاً");
        currencies.put("دولار استرالي", "دُولَاراً أُسْتُرَالِيّاً");
        currencies.put("جنيه إسترليني", "جُنَيْهاً إِسْتِرْلِينِيّاً");
        currencies.put("جنيه استرليني", "جُنَيْهاً إِسْتِرْلِينِيّاً");
        currencies.put("ليرة تركية", "لِيرَةً تُرْكِيَّةً");
        currencies.put("فرنك سويسري", "فَرَنْكاً سُوِيسْرِيّاً");
        currencies.put("ين ياباني", "يِيناً يَابَانِيّاً");
        currencies.put("يوان صيني", "يُوَاناً صِينِيّاً");
        currencies.put("روبية هندية", "رُوبِيَّةً هِنْدِيَّةً");
        currencies.put("روبية باكستانية", "رُوبِيَّةً بَاكِسْتَانِيَّةً");
        currencies.put("روبل روسي", "رُوبْلاً رُوسِيّاً");
        currencies.put("وون كوري", "وُوناً كُورِيّاً");
        currencies.put("ريال برازيلي", "رِيَالاً بَرَازِيلِيّاً");
        currencies.put("ريال إيراني", "رِيَالاً إِيرَانِيّاً");
        currencies.put("ريال ايراني", "رِيَالاً إِيرَانِيّاً");
        currencies.put("تومان", "تُومَاناً");
        currencies.put("ريال", "رِيَالاً");
        currencies.put("ريالا", "رِيَالاً");
        currencies.put("ريالاً", "رِيَالاً");
        currencies.put("ريالًا", "رِيَالاً");
        currencies.put("ريالات", "رِيَالَاتٍ");
        currencies.put("ريالين", "رِيَالَيْنِ");
        currencies.put("دولار", "دُولَاراً");
        currencies.put("دولارا", "دُولَاراً");
        currencies.put("دولاراً", "دُولَاراً");
        currencies.put("دولارًا", "دُولَاراً");
        currencies.put("دولارات", "دُولَارَاتٍ");
        currencies.put("دولارين", "دُولَارَيْنِ");
        currencies.put("يورو", "يُورُو");
        currencies.put("يوروهات", "يُورُوهَاتٍ");
        currencies.put("جنيه", "جُنَيْهاً");
        currencies.put("جنيها", "جُنَيْهاً");
        currencies.put("جنيهاً", "جُنَيْهاً");
        currencies.put("جنيهًا", "جُنَيْهاً");
        currencies.put("جنيهات", "جُنَيْهَاتٍ");
        currencies.put("جنيهين", "جُنَيْهَيْنِ");
        currencies.put("دينار", "دِينَاراً");
        currencies.put("دينارا", "دِينَاراً");
        currencies.put("ديناراً", "دِينَاراً");
        currencies.put("دينارًا", "دِينَاراً");
        currencies.put("دنانير", "دَنَانِيرَ");
        currencies.put("دينارين", "دِينَارَيْنِ");
        currencies.put("درهم", "دِرْهَماً");
        currencies.put("درهما", "دِرْهَماً");
        currencies.put("درهماً", "دِرْهَماً");
        currencies.put("درهمًا", "دِرْهَماً");
        currencies.put("دراهم", "دَرَاهِمَ");
        currencies.put("درهمين", "دِرْهَمَيْنِ");
        currencies.put("ليرة", "لِيرَةً");
        currencies.put("ليرات", "لِيرَاتٍ");
        currencies.put("ليرتين", "لِيرَتَيْنِ");
        currencies.put("فرنك", "فَرَنْكاً");
        currencies.put("فرنكا", "فَرَنْكاً");
        currencies.put("فرنكاً", "فَرَنْكاً");
        currencies.put("فرنكات", "فَرَنْكَاتٍ");
        currencies.put("شيكل", "شِيكِلاً");
        currencies.put("شيقل", "شِيكِلاً");
        currencies.put("شيكلات", "شِيكِلَاتٍ");
        currencies.put("شواكل", "شَوَاكِلَ");
        currencies.put("ين", "يِين");
        currencies.put("يوان", "يُوَان");
        currencies.put("روبل", "رُوبْلاً");
        currencies.put("روبية", "رُوبِيَّةً");
        currencies.put("روبيات", "رُوبِيَّاتٍ");
        currencies.put("وون", "وُوناً");
        currencies.put("بيتكوين", "بِيتْكُوين");
        currencies.put("إيثريوم", "إِيثِرْيُوم");
        currencies.put("ايثريوم", "إِيثِرْيُوم");
        currencies.put("سنت", "سِنْتاً");
        currencies.put("سنتا", "سِنْتاً");
        currencies.put("سنتاً", "سِنْتاً");
        currencies.put("سنتات", "سِنْتَاتٍ");
        currencies.put("هللة", "هَلَلَةً");
        currencies.put("هللات", "هَلَلَاتٍ");
        currencies.put("فلس", "فَلْساً");
        currencies.put("فلسا", "فَلْساً");
        currencies.put("فلساً", "فَلْساً");
        currencies.put("فلوس", "فُلُوسٍ");
        currencies.put("قرش", "قِرْشاً");
        currencies.put("قرشا", "قِرْشاً");
        currencies.put("قرشاً", "قِرْشاً");
        currencies.put("قروش", "قُرُوشٍ");
        currencies.put("مليم", "مَلِّيماً");
        currencies.put("بيسة", "بَيْسَةً");
        currencies.put("بنس", "بِنْساً");    }
}
