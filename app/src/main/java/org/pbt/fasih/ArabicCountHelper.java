package org.pbt.fasih;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Counted things in Arabic text: data sizes ("1.4 غ.ب"), durations ("3 س 16 د 27 ث",
 * "03:16:27"), the seconds of a clock time, and the gender of a number before a noun
 * ("11 طالبة" → "إحدى عشرة طالبة"). What the user wrote is never changed: only the words for
 * digits and abbreviations are chosen.
 *
 * <p>Used by the Arabic normalizer and by the number router, on text whose digits are ASCII
 * (or, for {@link #expandUnits}, any digits). Every rule only applies where the text clearly asks
 * for it; anywhere else the text is returned unchanged and is read as before.</p>
 */
final class ArabicCountHelper {

    private ArabicCountHelper() {
    }

    // ---------------------------------------------------------------------
    // Arabic word boundaries
    // ---------------------------------------------------------------------

    private static boolean isArabicLetter(char c) {
        return c >= '\u0621' && c <= '\u064A' || c == '\u0671' || c == '\u06A9' || c == '\u06CC';
    }

    private static boolean isArabicMark(char c) {
        return c >= '\u064B' && c <= '\u065F' || c == '\u0670' || c == '\u0640';
    }

    private static boolean isWordChar(char c) {
        return isArabicLetter(c) || isArabicMark(c);
    }

    private static boolean isBlank(char c) {
        return c == ' ' || c == '\u00A0' || c == '\t';
    }

    private static String bare(String word) {
        return DictionaryManager.canonicalBare(word);
    }

    /** The Arabic word that starts at {@code from} (after blanks on the same line), or null. */
    private static int[] wordAfter(String text, int from) {
        int i = from;
        while (i < text.length() && isBlank(text.charAt(i))) {
            i++;
        }
        int start = i;
        while (i < text.length() && isWordChar(text.charAt(i))) {
            i++;
        }
        if (i == start || !isArabicLetter(text.charAt(start))) {
            return null;
        }
        if (i < text.length() && (Character.isLetterOrDigit(text.charAt(i)) || isPrivateUse(text.charAt(i)))) {
            return null;                                       // glued to something else
        }
        return new int[]{start, i};
    }

    /** The Arabic word that ends right before {@code to} (after blanks and an optional colon), or null. */
    private static String wordBefore(String text, int to) {
        int i = to;
        while (i > 0 && isBlank(text.charAt(i - 1))) {
            i--;
        }
        if (i > 0 && (text.charAt(i - 1) == ':' || text.charAt(i - 1) == '\uFF1A')) {
            i--;
            while (i > 0 && isBlank(text.charAt(i - 1))) {
                i--;
            }
        }
        int end = i;
        while (i > 0 && isWordChar(text.charAt(i - 1))) {
            i--;
        }
        if (i == end) {
            return null;
        }
        if (i > 0 && (Character.isLetterOrDigit(text.charAt(i - 1)) || isPrivateUse(text.charAt(i - 1)))) {
            return null;
        }
        return text.substring(i, end);
    }

    /** Start of the word returned by {@link #wordBefore} (same rules), or -1. */
    private static int wordBeforeStart(String text, int to) {
        int i = to;
        while (i > 0 && isBlank(text.charAt(i - 1))) {
            i--;
        }
        if (i > 0 && (text.charAt(i - 1) == ':' || text.charAt(i - 1) == '\uFF1A')) {
            i--;
            while (i > 0 && isBlank(text.charAt(i - 1))) {
                i--;
            }
        }
        int end = i;
        while (i > 0 && isWordChar(text.charAt(i - 1))) {
            i--;
        }
        return i == end ? -1 : i;
    }

    private static boolean isPrivateUse(char c) {
        return c >= '\uE000' && c <= '\uF8FF';
    }

    private static Set<String> bareSet(String... words) {
        Set<String> set = new HashSet<>();
        for (String w : words) {
            set.add(bare(w));
        }
        return set;
    }

    // ---------------------------------------------------------------------
    // Feminine numbers (as before a counted feminine noun)
    // ---------------------------------------------------------------------

    private static final String[] FEM_3_10 = {
            "", "", "", "ثَلَاثُ", "أَرْبَعُ", "خَمْسُ", "سِتُّ", "سَبْعُ", "ثَمَانِي", "تِسْعُ", "عَشْرُ"};
    private static final String[] FEM_TEENS = {
            "", "", "", "", "", "", "", "", "", "", "",
            "إِحْدَى عَشْرَةَ", "اثْنَتَا عَشْرَةَ", "ثَلَاثَ عَشْرَةَ", "أَرْبَعَ عَشْرَةَ", "خَمْسَ عَشْرَةَ",
            "سِتَّ عَشْرَةَ", "سَبْعَ عَشْرَةَ", "ثَمَانِيَ عَشْرَةَ", "تِسْعَ عَشْرَةَ"};
    private static final String[] TENS = {
            "", "", "عِشْرُونَ", "ثَلَاثُونَ", "أَرْبَعُونَ", "خَمْسُونَ", "سِتُّونَ", "سَبْعُونَ", "ثَمَانُونَ", "تِسْعُونَ"};
    private static final String[] FEM_COMPOUND_ONES = {
            "", "إِحْدَى", "اثْنَتَانِ", "ثَلَاثٌ", "أَرْبَعٌ", "خَمْسٌ", "سِتٌّ", "سَبْعٌ", "ثَمَانٍ", "تِسْعٌ"};
    /** The same after a preposition ("بعد خمسِ دقائق", "منذ عشرين سنة"). */
    private static final String[] FEM_3_10_GEN = {
            "", "", "", "ثَلَاثِ", "أَرْبَعِ", "خَمْسِ", "سِتِّ", "سَبْعِ", "ثَمَانِي", "تِسْعِ", "عَشْرِ"};
    private static final String[] TENS_GEN = {
            "", "", "عِشْرِينَ", "ثَلَاثِينَ", "أَرْبَعِينَ", "خَمْسِينَ", "سِتِّينَ", "سَبْعِينَ", "ثَمَانِينَ", "تِسْعِينَ"};
    private static final String[] FEM_COMPOUND_ONES_GEN = {
            "", "إِحْدَى", "اثْنَتَيْنِ", "ثَلَاثٍ", "أَرْبَعٍ", "خَمْسٍ", "سِتٍّ", "سَبْعٍ", "ثَمَانٍ", "تِسْعٍ"};

    /** Case of a number from the word before it: after a preposition, or the object of "استغرق". */
    static final int NOMINATIVE = 0;
    static final int GENITIVE = 1;
    static final int ACCUSATIVE = 2;

    /** The feminine number 1..99 as it stands before its noun; null outside that range. */
    static String feminineNumber(int n, int grammaticalCase) {
        boolean gen = grammaticalCase == GENITIVE;
        if (n == 1) {
            return gen ? "وَاحِدَةٍ" : "وَاحِدَةٌ";
        }
        if (n == 2) {
            return grammaticalCase == NOMINATIVE ? "اثْنَتَانِ" : "اثْنَتَيْنِ";
        }
        if (n >= 3 && n <= 10) {
            return gen ? FEM_3_10_GEN[n] : FEM_3_10[n];
        }
        if (n == 12 && grammaticalCase != NOMINATIVE) {
            return "اثْنَتَيْ عَشْرَةَ";
        }
        if (n >= 11 && n <= 19) {
            return FEM_TEENS[n];
        }
        if (n >= 20 && n <= 99) {
            int ones = n % 10;
            String tens = (gen ? TENS_GEN : TENS)[n / 10];
            if (ones == 0) {
                return tens;
            }
            String one = gen ? FEM_COMPOUND_ONES_GEN[ones]
                    : ones == 2 && grammaticalCase == ACCUSATIVE ? "اثْنَتَيْنِ" : FEM_COMPOUND_ONES[ones];
            return one + " وَ" + tens;
        }
        return null;
    }

    /** "سَاعَةٌ وَاحِدَةٌ", or "سَاعَةٍ وَاحِدَةٍ" after a preposition. */
    private static String oneOf(Noun noun, int grammaticalCase) {
        String words = noun.one + " " + (noun.feminine ? "وَاحِدَةٌ" : "وَاحِدٌ");
        return grammaticalCase == GENITIVE ? words.replace('\u064C', '\u064D') : words;
    }

    // ---------------------------------------------------------------------
    // Nouns
    // ---------------------------------------------------------------------

    /** A noun the app writes itself (in a duration): its forms for 1, 2, 3..10 and 11..99. */
    static final class Noun {
        final boolean feminine;
        final String one;          // "سَاعَةٌ"
        final String dualNom;      // "سَاعَتَانِ"
        final String dualGen;      // "سَاعَتَيْنِ"
        final String plural;       // "سَاعَاتٍ"   (3..10)
        final String singularAcc;  // "سَاعَةً"    (11..99)

        Noun(boolean feminine, String one, String dualNom, String dualGen, String plural, String singularAcc) {
            this.feminine = feminine;
            this.one = one;
            this.dualNom = dualNom;
            this.dualGen = dualGen;
            this.plural = plural;
            this.singularAcc = singularAcc;
        }
    }

    static final Noun HOUR = new Noun(true, "سَاعَةٌ", "سَاعَتَانِ", "سَاعَتَيْنِ", "سَاعَاتٍ", "سَاعَةً");
    static final Noun MINUTE = new Noun(true, "دَقِيقَةٌ", "دَقِيقَتَانِ", "دَقِيقَتَيْنِ", "دَقَائِقَ", "دَقِيقَةً");
    static final Noun SECOND = new Noun(true, "ثَانِيَةٌ", "ثَانِيَتَانِ", "ثَانِيَتَيْنِ", "ثَوَانٍ", "ثَانِيَةً");

    /**
     * Feminine nouns (singular and plurals, bare) that are counted with digits. Before them the
     * number agrees: "3 ساعات" → "ثلاث ساعات". The noun itself is always read as written.
     */
    private static final Set<String> FEMININE_NOUNS = bareSet(
            "ساعة", "ساعات", "دقيقة", "دقائق", "ثانية", "ثوان", "ثواني", "ثوانٍ",
            "سنة", "سنوات", "سنين",
            "مرة", "مرات",
            "ليلة", "ليال", "ليالي",
            "رسالة", "رسائل",
            "صفحة", "صفحات",
            "كلمة", "كلمات",
            "نقطة", "نقاط",
            "مرحلة", "مراحل",
            "خطوة", "خطوات",
            "محاولة", "محاولات",
            "طالبة", "طالبات",
            "سيارة", "سيارات",
            "مدينة", "مدن",
            "دولة", "دول",
            "لغة", "لغات",
            "قطعة", "قطع",
            "حلقة", "حلقات",
            "جملة", "جمل",
            "مشكلة", "مشاكل", "مشكلات",
            "فقرة", "فقرات",
            "نسخة", "نسخ",
            "غرفة", "غرف",
            "مباراة", "مباريات",
            "درجة", "درجات",
            "صورة", "صور",
            "مشاركة", "مشاركات",
            "إجابة", "إجابات",
            "ملاحظة", "ملاحظات",
            "مكالمة", "مكالمات",
            "مهمة", "مهام", "مهمات",
            "أغنية", "أغان", "أغاني",
            "قصة", "قصص",
            "جلسة", "جلسات",
            "وحدة", "وحدات",
            "نتيجة", "نتائج",
            "شركة", "شركات",
            "مدرسة", "مدارس",
            "جامعة", "جامعات",
            "ورقة", "أوراق",
            "لعبة", "ألعاب",
            "فكرة", "أفكار",
            "حالة", "حالات",
            "عملية", "عمليات",
            "آية", "آيات",
            "سورة", "سور",
            "ركعة", "ركعات",
            "امرأة", "نساء",
            "بنت", "بنات",
            "أخت", "أخوات",
            "بطاقة", "بطاقات",
            "طائرة", "طائرات",
            "حبة", "حبات",
            "رحلة", "رحلات",
            "وجبة", "وجبات",
            "علامة", "علامات",
            "فرصة", "فرص",
            "قناة", "قنوات",
            "ميزة", "ميزات", "مزايا",
            "خدمة", "خدمات",
            "دورة", "دورات",
            "مجموعة", "مجموعات",
            "نجمة", "نجمات", "نجوم",
            "ملعقة", "ملاعق",
            "بيضة", "بيضات",
            "شريحة", "شرائح");

    /**
     * Words ending in ة that are masculine or plural, and the words the normalizer writes between
     * numbers ("1/2" → "1 قسمة 2"): never counted as feminine.
     */
    private static final Set<String> MASCULINE_TA = bareSet(
            "قسمة", "فاصلة", "بالمئة", "بالمائة", "بالألف",
            "خليفة", "رحالة", "داهية", "نابغة", "راوية", "حمزة", "أسامة", "طلحة", "معاوية",
            "عبيدة", "عروة", "قتيبة", "عكرمة", "طلبة", "أساتذة", "قضاة", "دعاة", "ولاة", "رعاة", "رماة",
            "بحارة", "سحرة", "خونة", "كفرة", "تلامذة", "صيادلة", "فلاسفة", "جبابرة", "باعة", "سعاة",
            "غزاة", "حماة", "هواة", "رواة", "قادة", "سادة", "ساسة", "كهنة", "أئمة");

    /** After these the number is a label ("رقم 12"), not a count. */
    private static final Set<String> LABEL_BEFORE = bareSet("رقم", "نمرة", "ص", "ج", "م", "ح", "ق");

    /** Prepositions and nouns after which a number is genitive: "بعد ساعتين", "منذ خمسِ دقائق". */
    private static final Set<String> GENITIVE_BEFORE = bareSet(
            "بعد", "قبل", "خلال", "منذ", "حوالي", "حوالى", "نحو", "قرابة", "لمدة", "بمدة", "مدة", "من", "في",
            "إلى", "الى", "على", "عن", "كل");
    /** Verbs whose object the number is: only its dual changes ("استغرق ساعتين"). */
    private static final Set<String> ACCUSATIVE_BEFORE = bareSet("استغرق", "استغرقت", "يستغرق", "تستغرق");

    /** The case of a number from the word before it, or from a proclitic glued to it ("بـ5"). */
    private static int caseAfter(String word, String text, int start) {
        int p = procliticBefore(text, start);
        if (p >= 0 && "بلك".indexOf(text.charAt(p)) >= 0) {
            return GENITIVE;
        }
        if (word == null) {
            return NOMINATIVE;
        }
        String b = bare(word);
        return GENITIVE_BEFORE.contains(b) ? GENITIVE : ACCUSATIVE_BEFORE.contains(b) ? ACCUSATIVE : NOMINATIVE;
    }

    /** {@code set} holds the word, also after a proclitic: "للمادة", "والمادة", "بالإصدار". */
    private static boolean containsWord(Set<String> set, String bareWord) {
        if (set.contains(bareWord)) {
            return true;
        }
        String b = bareWord;
        if (b.length() > 3 && (b.charAt(0) == 'و' || b.charAt(0) == 'ف')) {
            b = b.substring(1);                                // "والمادة" → "المادة"
            if (set.contains(b)) {
                return true;
            }
        }
        if (b.length() > 3 && b.startsWith("لل")) {
            return set.contains("ا" + b.substring(1));         // "للمادة" → "المادة"
        }
        if (b.length() > 3 && (b.charAt(0) == 'ب' || b.charAt(0) == 'ك') && b.startsWith("ال", 1)) {
            return set.contains(b.substring(1));               // "بالإصدار" → "الإصدار"
        }
        return false;
    }

    // ---------------------------------------------------------------------
    // F. A number before a noun
    // ---------------------------------------------------------------------

    /** A reading that replaces {@code [start, end)}: the words for the number. */
    static final class Counted {
        final int end;
        final String words;

        Counted(int end, String words) {
            this.end = end;
            this.words = words;
        }
    }

    /**
     * The reading of the integer {@code text[start, end)} when the word after it is a counted noun
     * that changes it, else null (the number is read as before).
     */
    static Counted counted(String text, int start, int end) {
        try {
            return countedUnsafe(text, start, end);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Counted countedUnsafe(String text, int start, int end) {
        int len = end - start;
        if (len < 1 || len > 2 || text.charAt(start) == '0') {
            return null;                                       // 1..99 without a leading zero
        }
        for (int i = start; i < end; i++) {
            if (text.charAt(i) < '0' || text.charAt(i) > '9') {
                return null;
            }
        }
        // Part of a longer number, a time, a fraction, a range or a code: left alone.
        if (start > 0) {
            char before = text.charAt(start - 1);
            if (before >= '0' && before <= '9' || ".,،٫٬:/\\-–_#+×*^".indexOf(before) >= 0 || isPrivateUse(before)
                    || Character.isLetter(before) && procliticBefore(text, start) < 0) {
                return null;
            }
        }
        if (end < text.length()) {
            char after = text.charAt(end);
            if (!isBlank(after)) {
                return null;                                   // "5٪", "5:30", "5-6", "12ب"
            }
        }
        int n = Integer.parseInt(text.substring(start, end));
        if (n <= 2) {
            return null;                                       // "2 ساعة" is read as written
        }
        int[] w = wordAfter(text, end);
        if (w == null) {
            return null;
        }
        String word = text.substring(w[0], w[1]);
        if (hasVowelMarks(word)) {
            return null;                                       // a name read out for a symbol ("1 @" → "عَلَامَةُ آت")
        }
        String bareWord = bare(word);
        String before = wordBefore(text, start);
        int grammaticalCase = caseAfter(before, text, start);
        boolean label = isLabel(before);
        if (FEMININE_NOUNS.contains(bareWord)) {
            return new Counted(end, feminineNumber(n, grammaticalCase));
        }
        // Not in the list: a singular in ة after 11..99 is feminine.
        if (n <= 10 || bareWord.length() < 3 || !bareWord.endsWith("ة")
                || bareWord.startsWith("ال") || MASCULINE_TA.contains(bareWord)) {
            return null;
        }
        if (label) {
            return null;                                       // "الصفحة 12 ...", "غرفة 12 ...": a label
        }
        return new Counted(end, feminineNumber(n, grammaticalCase));
    }

    /** The word before a number that names it rather than counts with it: "الصفحة 12", "غرفة 12", "رقم 12". */
    private static boolean isLabel(String before) {
        if (before == null) {
            return false;
        }
        String b = bare(before);
        if (DURATION_WORDS.contains(b) || GENITIVE_BEFORE.contains(b)) {
            return false;                                      // "لمدة 2 ساعة", "المدة 2 ساعة"
        }
        return b.startsWith("ال") || b.endsWith("ة") || LABEL_BEFORE.contains(b);
    }

    /** Short vowels, tanween or sukun (not a lone shadda): written by the app, rarely by people after a digit. */
    private static boolean hasVowelMarks(String word) {
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (c >= '\u064B' && c <= '\u0650' || c == '\u0652') {
                return true;
            }
        }
        return false;
    }

    /** Index of a one-letter proclitic glued to the number at {@code start} ("و11", "بـ5"), else -1. */
    private static int procliticBefore(String text, int start) {
        int i = start - 1;
        while (i > 0 && text.charAt(i) == '\u0640') {
            i--;                                               // "بـ5"
        }
        return i >= 0 && isProclitic(text, i) ? i : -1;
    }

    /** A one-letter proclitic (و ف ب ل ك) glued to the number, standing at the start of its word. */
    private static boolean isProclitic(String text, int index) {
        char c = text.charAt(index);
        if ("وفبلك".indexOf(c) < 0) {
            return false;
        }
        return index == 0 || !isWordChar(text.charAt(index - 1)) && !Character.isLetterOrDigit(text.charAt(index - 1));
    }

    // ---------------------------------------------------------------------
    // B. Data sizes
    // ---------------------------------------------------------------------

    private static final Pattern PAT_UNIT = Pattern.compile(
            "(?<=[0-9\\u0660-\\u0669\\u06F0-\\u06F9])([ \\u00A0]?)([كمغت])\\.(بت|ب)(\\s?/\\s?ث)?"
                    + "(?![\\u0621-\\u064A\\u0660-\\u0669\\u06F0-\\u06F9\\w])");
    /** The first letter carries no mark, so that "5 م..." is never taken for "5 م" (p.m.). */
    private static final Map<String, String> UNIT_WORDS = new HashMap<>();
    static {
        UNIT_WORDS.put("كب", "كيلُوبَايْت");
        UNIT_WORDS.put("مب", "ميغَابَايْت");
        UNIT_WORDS.put("غب", "غيغَابَايْت");
        UNIT_WORDS.put("تب", "تيرَابَايْت");
        UNIT_WORDS.put("كبت", "كيلُوبِت");
        UNIT_WORDS.put("مبت", "ميغَابِت");
        UNIT_WORDS.put("غبت", "غيغَابِت");
        UNIT_WORDS.put("تبت", "تيرَابِت");
    }
    private static final String PER_SECOND = " فِي الثَّانِيَةِ";

    /** "1.4 غ.ب" → "1.4 غيغابايت", "2 م.ب/ث" → "2 ميغابايت في الثانية" (after a number only). */
    static String expandUnits(String text) {
        if (text == null || text.indexOf('.') < 0) {
            return text;
        }
        try {
            Matcher m = PAT_UNIT.matcher(text);
            if (!m.find()) {
                return text;
            }
            StringBuilder sb = new StringBuilder(text.length() + 32);
            int last = 0;
            do {
                String word = UNIT_WORDS.get(m.group(2) + m.group(3));
                sb.append(text, last, m.start()).append(' ').append(word);
                if (m.group(4) != null) {
                    sb.append(PER_SECOND);
                }
                last = m.end();
            } while (m.find());
            sb.append(text, last, text.length());
            return sb.toString();
        } catch (RuntimeException e) {
            return text;
        }
    }

    // ---------------------------------------------------------------------
    // C, D. Durations
    // ---------------------------------------------------------------------

    /** "5 ساعات", "ساعتان", "ساعة واحدة": {@code n} of {@code noun}, as in a duration. */
    static String countOf(int n, Noun noun, int grammaticalCase) {
        if (n == 1) {
            return oneOf(noun, grammaticalCase);
        }
        if (n == 2) {
            return grammaticalCase == NOMINATIVE ? noun.dualNom : noun.dualGen;
        }
        String number = feminineNumber(n, grammaticalCase);
        if (number == null) {
            return null;
        }
        return number + " " + (n <= 10 ? noun.plural : noun.singularAcc);
    }

    /** Hours, minutes and seconds (each may be 0 or less: left out). Null when there is nothing to say. */
    static String durationWords(int hours, int minutes, int seconds, int grammaticalCase) {
        StringBuilder sb = new StringBuilder();
        int[] values = {hours, minutes, seconds};
        Noun[] nouns = {HOUR, MINUTE, SECOND};
        for (int i = 0; i < 3; i++) {
            if (values[i] <= 0) {
                continue;
            }
            String part = countOf(values[i], nouns[i], grammaticalCase);
            if (part == null) {
                return null;
            }
            if (sb.length() > 0) {
                sb.append(" وَ");
            }
            sb.append(part);
        }
        if (sb.length() == 0) {
            return hours == 0 && minutes == 0 && seconds == 0 ? "صِفْرُ ثَانِيَةٍ" : null;
        }
        return sb.toString();
    }

    /** "وَسَبْعٌ وَعِشْرُونَ ثَانِيَةً": the seconds of a clock time, after its minutes. */
    static String clockSeconds(int seconds) {
        String part = countOf(seconds, SECOND, NOMINATIVE);
        return part == null ? null : "وَ" + part;
    }

    /** Words before which a number with a unit letter is a duration: "يتبقى 5 د". */
    private static final Set<String> DURATION_WORDS = bareSet(
            "مدة", "المدة", "لمدة", "بمدة", "مدته", "مدتها", "متبقي", "متبق", "المتبقي", "متبقية", "المتبقية",
            "تبقى", "يتبقى", "بقي", "باقي", "الباقي", "زمن", "الزمن", "استغرق", "استغرقت", "يستغرق", "تستغرق",
            "المستغرق", "المستغرقة", "مستغرق");
    /** Also before a single unit letter (not before "12:45", which stays a clock time). */
    private static final Set<String> DURATION_PREPOSITIONS = bareSet(
            "بعد", "قبل", "خلال", "منذ", "حوالي", "حوالى", "نحو", "قرابة", "كل");
    /** Before "10:30:15" these make it a clock time. */
    private static final Set<String> CLOCK_WORDS = bareSet(
            "الساعة", "الساعه", "ساعة", "الوقت", "التوقيت", "توقيت", "في", "عند", "من", "إلى", "الى", "حتى",
            "منذ", "بعد", "قبل", "تمام", "بتمام");

    private static final String UNIT_LETTER_END = "(?![\\u0621-\\u064A\\u0660-\\u0669\\u06F0-\\u06F9\\w\\u064B-\\u0652]"
            + "|\\.[\\u0621-\\u064A\\w])";
    /** "3 س", "16 د", "27 ث". */
    private static final Pattern PAT_UNIT_PAIR = Pattern.compile(
            "(?<![\\d.,\\u060C\\u066B:/\\w])(\\d{1,3})[ \\u00A0]?([سدث])" + UNIT_LETTER_END);
    private static final Pattern PAT_PAIR_GAP = Pattern.compile("[ \\u00A0]*(?:[،,][ \\u00A0]*)?(?:و[ \\u00A0]*)?");
    /** "03:16:27" / "12:45". */
    private static final Pattern PAT_COLON_DURATION = Pattern.compile(
            "(?<![\\d:.,\\w])(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?![\\d:]|[.,]\\d)");
    private static final Pattern PAT_CLOCK_SUFFIX = Pattern.compile(
            "^[ \\u00A0]*(?:صباحاً|صباحا|صباحًا|مساءً|مساء|ظهراً|ظهرا|ظهرًا|a\\.m\\.|p\\.m\\.|am|pm"
                    + "|ص(?![\\u0621-\\u064A\\w])|م(?![\\u0621-\\u064A\\w])|ص\\.|م\\.)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_TIME_UNIT_AFTER = Pattern.compile(
            "^[ \\u00A0]*(?:ساعة|ساعات|ساعه|دقيقة|دقائق|دقيقه|ثانية|ثواني|ثوان|ثانيه|[سدث](?![\\u0621-\\u064A\\w]))");
    private static final Pattern PAT_DATE_BEFORE = Pattern.compile(
            "\\d{1,4}[-/.]\\d{1,2}[-/.]\\d{1,4}[T \\u00A0,،]{1,3}$");

    /** A duration found in the text: {@code [start, end)} and its words. */
    static final class Duration {
        final int start;
        final int end;
        final String words;

        Duration(int start, int end, String words) {
            this.start = start;
            this.end = end;
            this.words = words;
        }
    }

    /** The durations in {@code text} (ASCII digits), in order, not overlapping. */
    static List<Duration> findDurations(String text) {
        List<Duration> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        try {
            findUnitDurations(text, out);
            findColonDurations(text, out);
        } catch (RuntimeException e) {
            out.clear();
        }
        out.sort((a, b) -> Integer.compare(a.start, b.start));
        return out;
    }

    private static int unitRank(char letter) {
        return letter == 'س' ? 0 : letter == 'د' ? 1 : 2;
    }

    /** A digit followed (after at most one blank) by س, د or ث: the cheap test before the pattern. */
    private static boolean hasDigitThenUnitLetter(String text) {
        int len = text.length();
        for (int i = 0; i < len - 1; i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                continue;
            }
            int j = i + 1;
            if (isBlank(text.charAt(j)) && j + 1 < len) {
                j++;
            }
            char u = text.charAt(j);
            if (u == 'س' || u == 'د' || u == 'ث') {
                return true;
            }
        }
        return false;
    }

    private static void findUnitDurations(String text, List<Duration> out) {
        if (!hasDigitThenUnitLetter(text)) {
            return;
        }
        Matcher m = PAT_UNIT_PAIR.matcher(text);
        List<int[]> pairs = new ArrayList<>();            // start, end, value, rank
        while (m.find()) {
            pairs.add(new int[]{m.start(), m.end(), Integer.parseInt(m.group(1)), unitRank(m.group(2).charAt(0))});
        }
        int i = 0;
        while (i < pairs.size()) {
            int j = i;
            while (j + 1 < pairs.size() && pairs.get(j + 1)[3] > pairs.get(j)[3]
                    && PAT_PAIR_GAP.matcher(text.substring(pairs.get(j)[1], pairs.get(j + 1)[0])).matches()) {
                j++;
            }
            int start = pairs.get(i)[0];
            int end = pairs.get(j)[1];
            String before = wordBefore(text, start);
            boolean single = i == j;
            boolean licensed = !single || isDurationContext(text, start, true);
            if (licensed) {
                int[] values = {0, 0, 0};
                for (int k = i; k <= j; k++) {
                    values[pairs.get(k)[3]] = pairs.get(k)[2];
                }
                boolean anyPositive = values[0] > 0 || values[1] > 0 || values[2] > 0;
                String words = anyPositive
                        ? durationWords(values[0], values[1], values[2], caseAfter(before, text, start)) : null;
                if (words != null) {
                    out.add(new Duration(start, end, words));
                }
            }
            i = j + 1;
        }
    }

    /**
     * True when the words before {@code start} make a number a duration: a duration word right
     * before it or one word earlier ("مدة الفيديو 12:45"), or (with {@code prepositions}) "بعد 5 د".
     */
    private static boolean isDurationContext(String text, int start, boolean prepositions) {
        String w1 = wordBefore(text, start);
        if (w1 == null) {
            return false;
        }
        String b1 = bare(w1);
        if (DURATION_WORDS.contains(b1) || prepositions && DURATION_PREPOSITIONS.contains(b1)) {
            return true;
        }
        int s1 = wordBeforeStart(text, start);
        if (s1 <= 0) {
            return false;
        }
        String w2 = wordBefore(text, s1);
        if (w2 == null) {
            return false;
        }
        // One word may stand between ("مدة الفيديو", "الوقت المتبقي" is already caught above).
        return DURATION_WORDS.contains(bare(w2)) && !CLOCK_WORDS.contains(b1);
    }

    private static void findColonDurations(String text, List<Duration> out) {
        if (text.indexOf(':') < 0) {
            return;
        }
        Matcher m = PAT_COLON_DURATION.matcher(text);
        while (m.find()) {
            int start = m.start();
            int end = m.end();
            boolean threeParts = m.group(3) != null;
            int a = Integer.parseInt(m.group(1));
            int b = Integer.parseInt(m.group(2));
            int c = threeParts ? Integer.parseInt(m.group(3)) : -1;
            if (b > 59 || c > 59) {
                continue;
            }
            String after = text.substring(end);
            if (PAT_CLOCK_SUFFIX.matcher(after).find()) {
                continue;                                      // "10:30:15 م": a clock time
            }
            if (PAT_TIME_UNIT_AFTER.matcher(after).find()) {
                continue;                                      // "3:45 دقيقة": the writer named the unit
            }
            String before = wordBefore(text, start);
            boolean duration;
            if (threeParts) {
                duration = !(before != null && CLOCK_WORDS.contains(bare(before))) && !latinBefore(text, start)
                        && !PAT_DATE_BEFORE.matcher(text.substring(Math.max(0, start - 16), start)).find();
            } else {
                duration = isDurationContext(text, start, false);
            }
            if (!duration) {
                continue;
            }
            String words = threeParts
                    ? durationWords(a, b, c, caseAfter(before, text, start))
                    : durationWords(0, a, b, caseAfter(before, text, start));
            if (words != null) {
                out.add(new Duration(start, end, words));
            }
        }
    }

    /** A Latin letter is the last letter before {@code start} (blanks and a colon between): "at 10:30:15". */
    private static boolean latinBefore(String text, int start) {
        int i = start;
        while (i > 0 && (isBlank(text.charAt(i - 1)) || text.charAt(i - 1) == ':')) {
            i--;
        }
        return i > 0 && isLatinLetter(text.charAt(i - 1));
    }

    private static boolean isLatinLetter(char c) {
        return Character.isLetter(c) && c < 0x0250;
    }

    /** Writes out the durations of {@link #findDurations} (normalizer; ASCII digits). */
    static String expandDurations(String text) {
        List<Duration> found = findDurations(text);
        if (found.isEmpty()) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() + 64);
        int last = 0;
        for (Duration d : found) {
            if (d.start < last) {
                continue;
            }
            sb.append(text, last, d.start).append(d.words);
            last = d.end;
        }
        sb.append(text, last, text.length());
        return sb.toString();
    }

    // ---------------------------------------------------------------------
    // A. "1.4": a decimal; "الإصدار 2.5": a version
    // ---------------------------------------------------------------------

    private static final Set<String> VERSION_WORDS = bareSet(
            "الإصدار", "إصدار", "اصدار", "الاصدار", "النسخة", "نسخة", "النسخه", "نسخه", "التحديث", "تحديث",
            "الفصل", "فصل", "البند", "بند", "المادة", "مادة", "القسم", "قسم", "الفقرة", "فقرة", "الجدول", "جدول",
            "الشكل", "شكل", "الباب", "باب", "الساعة", "الساعه", "ساعة");

    /**
     * True when the number at {@code start} is a version or a section number ("الإصدار 2.5",
     * "البند 4.1"): its dot is read as "نقطة". With {@code latinWord}, also after a Latin word
     * ("Android 14.1"), where the normalizer always said "نقطة".
     */
    static boolean isVersionContext(String text, int start, boolean latinWord) {
        try {
            if (latinWord && latinBefore(text, start)) {
                return true;
            }
            String w = wordBefore(text, start);
            if (w == null) {
                return false;
            }
            String b = bare(w);
            if ("رقم".equals(b)) {
                int s = wordBeforeStart(text, start);
                String w2 = s > 0 ? wordBefore(text, s) : null;
                return w2 != null && containsWord(VERSION_WORDS, bare(w2));
            }
            return containsWord(VERSION_WORDS, b);
        } catch (RuntimeException e) {
            return true;
        }
    }
}
