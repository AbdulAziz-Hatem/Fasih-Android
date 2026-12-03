package org.pbt.fasih;

import android.content.Context;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Units, money, durations, dates and abbreviations for the voices of four languages whose engine
 * reads them wrongly: English, Spanish, Brazilian Portuguese and French. Each rule only writes out
 * what the engine would otherwise drop, spell or misread ("1,4 GB" → "1,4 gigabytes", "25 %" →
 * "25 por ciento", "Dr. Smith" → "Doctor Smith"); everything else is left as the user wrote it.
 * Numbers stay digits for the engine to read, except where its reading of them before a word we
 * write would be wrong ("1 h" → "una hora", not "uno horas").
 */
final class LatinTextNormalizer {

    static final int EN = 0;
    static final int ES = 1;
    static final int PT = 2;
    static final int FR = 3;

    private LatinTextNormalizer() {
    }

    /** The language folder of an installed non-Arabic voice ("English", "Spanish"...), or null. */
    static String languageOfVoice(Context context, String voice) {
        if (context == null || voice == null || voice.isEmpty()) {
            return null;
        }
        try {
            for (VoiceCatalog.InstalledVoice installed : FasihCache.installedSecondary(context)) {
                if (voice.equalsIgnoreCase(installed.engineName) || voice.equalsIgnoreCase(installed.folderId)) {
                    return installed.langDirName;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static int code(String language) {
        if (language == null) {
            return -1;
        }
        switch (language.toLowerCase(Locale.ROOT)) {
            case "english":
                return EN;
            case "spanish":
                return ES;
            case "brazilian-portuguese":
            case "portuguese":
                return PT;
            case "french":
                return FR;
            default:
                return -1;
        }
    }

    /** {@code text} prepared for a voice of {@code language}; unchanged for other languages. */
    static String apply(String text, String language) {
        int lang = code(language);
        if (lang < 0 || text == null || text.isEmpty()) {
            return text;
        }
        try {
            return run(text, lang);
        } catch (RuntimeException e) {
            return text;
        }
    }

    private static String run(String text, int lang) {
        String t = text;
        if (hasDigit(t)) {
            t = joinThousands(t, lang);
            t = currencies(t, lang);
            t = percent(t, lang);
            t = durationSequences(t, lang);
            t = hourMinute(t, lang);
            t = durationSingles(t, lang);
            t = colonDurations(t, lang);
            t = frenchClock(t, lang);
            t = dates(t, lang);                                    // after the times, which look at them
            t = units(t, lang);
            t = ordinals(t, lang);
            t = decimals(t, lang);
            t = math(t, lang);
            t = amPm(t, lang);
        }
        if (lang == FR) {
            t = replace(FR_ROMAN_ORDINAL, t, m -> {
                int n = roman(m.group(1));
                return n > 0 ? frenchOrdinal(n, m.group(2)) : null;
            });
        }
        t = abbreviations(t, lang);
        return ampersand(t, lang);
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    private interface Rewriter {
        /** The replacement of the match, or null to keep it. */
        String rewrite(Matcher m);
    }

    private static String replace(Pattern pattern, String text, Rewriter rewriter) {
        Matcher m = pattern.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() + 32);
        int last = 0;
        do {
            String r = rewriter.rewrite(m);
            if (r != null) {
                sb.append(text, last, m.start()).append(r);
                last = m.end();
            }
        } while (m.find());
        sb.append(text, last, text.length());
        return sb.toString();
    }

    private static boolean hasDigit(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                return true;
            }
        }
        return false;
    }

    private static String[] words(String en, String es, String pt, String fr) {
        return new String[]{en, es, pt, fr};
    }

    /** A noun we write after a number: singular and plural per language, and its gender. */
    private static final class Noun {
        final String[] one;
        final String[] many;
        final boolean[] feminine;

        Noun(String[] one, String[] many, boolean[] feminine) {
            this.one = one;
            this.many = many;
            this.feminine = feminine;
        }
    }

    private static final boolean[] MASCULINE = {false, false, false, false};

    private static Noun noun(String[] one, String[] many) {
        return new Noun(one, many, MASCULINE);
    }

    private static Noun noun(String[] one, String[] many, boolean[] feminine) {
        return new Noun(one, many, feminine);
    }

    /** Singular after {@code number}? English, Spanish, Portuguese: exactly one. French: below two. */
    private static boolean singular(String number, int lang) {
        if (lang == FR) {
            return number.matches("[01](?:,\\d+)?");
        }
        return "1".equals(number);
    }

    private static final String[] ES_TENS = {"", "", "veinte", "treinta", "cuarenta", "cincuenta", "sesenta",
            "setenta", "ochenta", "noventa"};
    private static final String[] PT_TENS = {"", "", "vinte", "trinta", "quarenta", "cinquenta", "sessenta",
            "setenta", "oitenta", "noventa"};
    private static final String[] FR_TENS = {"", "", "vingt", "trente", "quarante", "cinquante", "soixante"};

    /**
     * Words for {@code number} before a noun of this gender where the engine's reading of the digits
     * would be wrong ("1" → "un"/"una" in Spanish, "2" → "duas" in Portuguese, "21" → "vingt et une"
     * in French); null when the digits are read right as they are.
     */
    static String agreeing(int lang, String number, boolean feminine) {
        if (!number.matches("[1-9]\\d?")) {
            return null;
        }
        int n = Integer.parseInt(number);
        int ones = n % 10;
        int tens = n / 10;
        switch (lang) {
            case ES: {
                if (ones != 1 || n == 11) {
                    return null;
                }
                String one = feminine ? "una" : "un";
                if (n == 1) {
                    return one;
                }
                if (n == 21) {
                    return feminine ? "veintiuna" : "veintiún";
                }
                return ES_TENS[tens] + " y " + one;
            }
            case PT: {
                if (!feminine || n == 11 || n == 12 || ones != 1 && ones != 2) {
                    return null;
                }
                String one = ones == 1 ? "uma" : "duas";
                return n < 10 ? one : PT_TENS[tens] + " e " + one;
            }
            case FR: {
                if (!feminine || ones != 1 || n == 11 || n == 71 || n == 91) {
                    return null;
                }
                if (n == 1) {
                    return "une";
                }
                if (n == 81) {
                    return "quatre-vingt-une";
                }
                return FR_TENS[tens] + " et une";
            }
            default:
                return null;
        }
    }

    /** "3 horas", "una hora", "1,5 heure": a number and a noun we write, agreeing. */
    private static String count(String number, Noun noun, int lang) {
        String words = agreeing(lang, number, noun.feminine[lang]);
        return (words != null ? words : number) + " " + (singular(number, lang) ? noun.one[lang] : noun.many[lang]);
    }

    private static final String[] AND = {"and", "y", "e", "et"};

    /** "a and b", "a, b and c". */
    private static String joinParts(List<String> parts, int lang) {
        if (parts.size() == 1) {
            return parts.get(0);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append(i == parts.size() - 1 ? " " + AND[lang] + " " : ", ");
            }
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    /** Leading zeros off ("05" → "5"); "0" stays. */
    private static String stripZeros(String digits) {
        int i = 0;
        while (i < digits.length() - 1 && digits.charAt(i) == '0') {
            i++;
        }
        return digits.substring(i);
    }

    /** The word before {@code index} (letters, apostrophes), lower-cased, or "". */
    private static String wordBefore(String text, int index) {
        int i = index;
        while (i > 0 && (text.charAt(i - 1) == ' ' || text.charAt(i - 1) == '\u00A0' || text.charAt(i - 1) == ':')) {
            i--;
        }
        int end = i;
        while (i > 0 && (Character.isLetter(text.charAt(i - 1)) || text.charAt(i - 1) == '\''
                || text.charAt(i - 1) == '\u2019')) {
            i--;
        }
        return text.substring(i, end).toLowerCase(Locale.ROOT);
    }

    /** The start of the word returned by {@link #wordBefore}. */
    private static int wordBeforeStart(String text, int index) {
        int i = index;
        while (i > 0 && (text.charAt(i - 1) == ' ' || text.charAt(i - 1) == '\u00A0' || text.charAt(i - 1) == ':')) {
            i--;
        }
        while (i > 0 && (Character.isLetter(text.charAt(i - 1)) || text.charAt(i - 1) == '\''
                || text.charAt(i - 1) == '\u2019')) {
            i--;
        }
        return i;
    }

    private static Set<String> set(String... words) {
        return new HashSet<>(Arrays.asList(words));
    }

    // ---------------------------------------------------------------------------------------------
    // Thousands: "1 250 000" (no-break or thin spaces; in French also plain spaces), "1.250.000" (French)
    // ---------------------------------------------------------------------------------------------

    private static final Pattern THOUSANDS_NBSP = Pattern.compile(
            "(?<![\\d.,])(?<!\\d[ \\u00A0\\u202F\\u2009])\\d{1,3}(?:[\\u00A0\\u202F\\u2009]\\d{3})+(?![\\d]|[.,]\\d{3})");
    private static final Pattern THOUSANDS_SPACE_FR = Pattern.compile(
            "(?<![\\d.,:/+\\-])(?<!\\d )[1-9]\\d{0,2}(?: \\d{3})+(?![\\d]|[.,]\\d{3}| \\d)");
    private static final Pattern THOUSANDS_DOT_FR = Pattern.compile(
            "(?<![\\d.,])\\d{1,3}(?:\\.\\d{3})+(?![\\d]|[.,]\\d)");

    private static String joinThousands(String text, int lang) {
        String t = replace(THOUSANDS_NBSP, text, m -> m.group().replaceAll("[\\u00A0\\u202F\\u2009]", ""));
        if (lang == FR) {
            t = replace(THOUSANDS_SPACE_FR, t, m -> m.group().replace(" ", ""));
            t = replace(THOUSANDS_DOT_FR, t, m -> m.group().replace(".", ""));
        }
        return t;
    }

    // ---------------------------------------------------------------------------------------------
    // Dates: "15/01/2024", "2024-01-15"
    // ---------------------------------------------------------------------------------------------

    private static final String[][] MONTHS = {
            {"January", "February", "March", "April", "May", "June", "July", "August", "September", "October",
                    "November", "December"},
            {"enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre",
                    "noviembre", "diciembre"},
            {"janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro",
                    "novembro", "dezembro"},
            {"janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre",
                    "novembre", "décembre"}};
    private static final Pattern DATE_DMY = Pattern.compile(
            "(?<![\\d/.\\-])(\\d{1,2})([/.\\-])(\\d{1,2})\\2(\\d{4})(?![\\d/\\-]|\\.\\d)");
    private static final Pattern DATE_ISO = Pattern.compile(
            "(?<![\\d/.\\-])(\\d{4})-(\\d{2})-(\\d{2})(?![\\d\\-]|T\\d)");

    private static String dateWords(int day, int month, String year, int lang) {
        if (day < 1 || day > 31 || month < 1 || month > 12) {
            return null;
        }
        String name = MONTHS[lang][month - 1];
        switch (lang) {
            case EN:
                return name + " " + day + englishSuffix(day) + ", " + year;
            case FR:
                return (day == 1 ? "1er" : String.valueOf(day)) + " " + name + " " + year;
            default:
                return day + " de " + name + " de " + year;
        }
    }

    private static String englishSuffix(int n) {
        int t = n % 100;
        if (t >= 11 && t <= 13) {
            return "th";
        }
        switch (n % 10) {
            case 1:
                return "st";
            case 2:
                return "nd";
            case 3:
                return "rd";
            default:
                return "th";
        }
    }

    private static String dates(String text, int lang) {
        if (text.indexOf('/') < 0 && text.indexOf('-') < 0 && text.indexOf('.') < 0) {
            return text;
        }
        String t = replace(DATE_ISO, text, m -> dateWords(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)),
                m.group(1), lang));
        return replace(DATE_DMY, t, m -> {
            int a = Integer.parseInt(m.group(1));
            int b = Integer.parseInt(m.group(3));
            if (m.group(2).equals(".") && lang == EN) {
                return null;
            }
            if (lang != EN) {
                return dateWords(a, b, m.group(4), lang);           // day first in these languages
            }
            if (a > 12 && b <= 12) {
                return dateWords(a, b, m.group(4), lang);           // 15/01/2024
            }
            if (b > 12 && a <= 12) {
                return dateWords(b, a, m.group(4), lang);           // 01/15/2024
            }
            return null;                                           // 05/06/2024: either way, left alone
        });
    }

    // ---------------------------------------------------------------------------------------------
    // Money: "$5", "1,99 €", "R$ 5,99", "$2.5B"
    // ---------------------------------------------------------------------------------------------

    private static final boolean[] FEM_ES_PT_FR = {false, true, true, true};
    private static final Map<String, Noun> MONEY = new HashMap<>();
    private static final Map<String, Noun> MONEY_MINOR = new HashMap<>();

    static {
        Noun dollar = noun(words("dollar", "dólar", "dólar", "dollar"), words("dollars", "dólares", "dólares", "dollars"));
        Noun euro = noun(words("euro", "euro", "euro", "euro"), words("euros", "euros", "euros", "euros"));
        Noun pound = noun(words("pound", "libra", "libra", "livre"), words("pounds", "libras", "libras", "livres"),
                FEM_ES_PT_FR);
        Noun yen = noun(words("yen", "yen", "iene", "yen"), words("yen", "yenes", "ienes", "yens"));
        Noun real = noun(words("real", "real", "real", "real"), words("reais", "reales", "reais", "reais"));
        Noun cent = noun(words("cent", "centavo", "centavo", "cent"), words("cents", "centavos", "centavos", "cents"));
        Noun euroCent = noun(words("cent", "céntimo", "cêntimo", "centime"),
                words("cents", "céntimos", "cêntimos", "centimes"));
        Noun penny = noun(words("penny", "penique", "pêni", "penny"), words("pence", "peniques", "pence", "pence"));
        Noun centavo = noun(words("centavo", "centavo", "centavo", "centavo"),
                words("centavos", "centavos", "centavos", "centavos"));
        MONEY.put("$", dollar);
        MONEY.put("US$", dollar);
        MONEY.put("€", euro);
        MONEY.put("£", pound);
        MONEY.put("¥", yen);
        MONEY.put("R$", real);
        MONEY_MINOR.put("$", cent);
        MONEY_MINOR.put("US$", cent);
        MONEY_MINOR.put("€", euroCent);
        MONEY_MINOR.put("£", penny);
        MONEY_MINOR.put("R$", centavo);
    }

    private static final String AMOUNT = "(\\d+(?:[.,]\\d+)*)";
    /** Words for thousands and millions after an amount ("$5 million", "5 millones"), per language. */
    private static final List<Set<String>> SCALE_WORDS = Arrays.asList(
            set("thousand", "million", "billion", "trillion"),
            set("mil", "mil millones", "millón", "millones", "billón", "billones"),
            set("mil", "milhão", "milhões", "bilhão", "bilhões", "trilhão", "trilhões"),
            set("mille", "million", "millions", "milliard", "milliards"));
    private static final Pattern MONEY_BEFORE = Pattern.compile(
            "(?<![\\p{L}\\d$])(US\\$|R\\$|\\$|€|£|¥)[ \\u00A0]?" + AMOUNT
                    + "(?:[ \\u00A0]?(K|k|M|B|bn)(?![\\p{L}\\d]))?"
                    + "(?:[ \\u00A0]+(thousand|million|billion|trillion|mil millones|mil|millón|millones|billón|billones"
                    + "|milhão|milhões|bilhão|bilhões|trilhão|trilhões|mille|millions|million|milliards|milliard)(?![\\p{L}]))?"
                    + "(?![\\d]|[.,]\\d|[ \\u00A0]\\d|[ \\u00A0]?(?:€|\\$|£))");
    private static final Pattern MONEY_AFTER = Pattern.compile(
            "(?<![\\p{L}\\d.,$€£¥])(?<!\\d[ \\u00A0])" + AMOUNT + "[ \\u00A0]?(€|\\$|£|¥)(?![\\p{L}\\d])");
    private static final String[] AND_MONEY = {" and ", " con ", " e ", " et "};
    private static final String[][] SCALE = {
            {"thousand", "million", "billion"}};

    private static String moneyWords(String amount, String symbol, String scale, String scaleWord, int lang) {
        Noun major = MONEY.get(symbol);
        if (major == null) {
            return null;
        }
        if (scaleWord != null) {
            if (scale != null || !SCALE_WORDS.get(lang).contains(scaleWord)) {
                return null;
            }
            // "5 millones de dólares", "5 mil dólares"; English "5 million dollars".
            boolean de = lang != EN && !scaleWord.equals("mil") && !scaleWord.equals("mille");
            String noun = major.many[lang];
            String join = !de ? " " : lang == FR && "aeiouéAEIOUÉ".indexOf(noun.charAt(0)) >= 0 ? " d'" : " de ";
            return amount + " " + scaleWord + join + noun;
        }
        if (scale != null) {
            if (lang != EN) {
                return null;                                       // "$5M" only in English
            }
            String word = scale.equalsIgnoreCase("k") ? SCALE[0][0] : scale.equals("M") ? SCALE[0][1] : SCALE[0][2];
            return amount + " " + word + " " + major.many[EN];
        }
        // Cents: exactly two digits after the last separator ("1.99", "1,99", "1.250,50").
        int sep = Math.max(amount.lastIndexOf('.'), amount.lastIndexOf(','));
        Noun minor = MONEY_MINOR.get(symbol);
        if (sep > 0 && amount.length() - sep - 1 == 2 && minor != null) {
            String whole = amount.substring(0, sep);
            String cents = stripZeros(amount.substring(sep + 1));
            boolean noWhole = whole.matches("0+");
            boolean noCents = cents.equals("0");
            if (noWhole && noCents) {
                return count("0", major, lang);
            }
            if (noCents) {
                return count(whole, major, lang);
            }
            if (noWhole) {
                return count(cents, minor, lang);
            }
            return count(whole, major, lang) + AND_MONEY[lang] + count(cents, minor, lang);
        }
        if (sep > 0 && amount.length() - sep - 1 != 3) {
            return amount + " " + major.many[lang];               // "1.5 dollars": a decimal amount
        }
        return count(amount, major, lang);
    }

    private static String currencies(String text, int lang) {
        if (text.indexOf('$') < 0 && text.indexOf('€') < 0 && text.indexOf('£') < 0 && text.indexOf('¥') < 0) {
            return text;
        }
        String t = replace(MONEY_BEFORE, text, m -> moneyWords(m.group(2), m.group(1), m.group(3), m.group(4), lang));
        return replace(MONEY_AFTER, t, m -> moneyWords(m.group(1), m.group(2), null, null, lang));
    }

    // ---------------------------------------------------------------------------------------------
    // Percent (English reads it already)
    // ---------------------------------------------------------------------------------------------

    private static final Pattern PERCENT = Pattern.compile("(\\d)[ \\u00A0\\u202F]?%");
    private static final String[] PERCENT_WORDS = {null, " por ciento", " por cento", " pour cent"};

    private static String percent(String text, int lang) {
        if (lang == EN || text.indexOf('%') < 0) {
            return text;
        }
        return replace(PERCENT, text, m -> m.group(1) + PERCENT_WORDS[lang]);
    }

    // ---------------------------------------------------------------------------------------------
    // Durations: "3h 16m 27s", "2 h", "45 min", "10h30", "03:16:27", "duración 12:45"
    // ---------------------------------------------------------------------------------------------

    private static final boolean[] FEM_ES_PT_FR_HOUR = {false, true, true, true};
    private static final boolean[] FEM_FR = {false, false, false, true};
    private static final Noun HOUR = noun(words("hour", "hora", "hora", "heure"),
            words("hours", "horas", "horas", "heures"), FEM_ES_PT_FR_HOUR);
    private static final Noun MINUTE = noun(words("minute", "minuto", "minuto", "minute"),
            words("minutes", "minutos", "minutos", "minutes"), FEM_FR);
    private static final Noun SECOND = noun(words("second", "segundo", "segundo", "seconde"),
            words("seconds", "segundos", "segundos", "secondes"), FEM_FR);
    private static final Noun[] TIME_NOUNS = {HOUR, MINUTE, SECOND};

    private static final String UNIT_TOKENS = "hrs|hr|h|mins|min|mn|m|secs|sec|segs|seg|s";
    private static final String PAIR = "(\\d+(?:[.,]\\d+)?)[ \\u00A0]?(" + UNIT_TOKENS + ")(?![\\p{L}_'’])";
    private static final String GAP = "[ \\u00A0]*(?:,[ \\u00A0]*)?(?:(?:and|y|e|et)[ \\u00A0]+)?";
    private static final Pattern SEQUENCE = Pattern.compile(
            "(?<![\\p{L}\\d.,:/])" + PAIR + "(?:" + GAP + PAIR + "){1,2}(?![\\p{L}\\d_'’])");
    private static final Pattern PAIR_ONLY = Pattern.compile(PAIR);
    private static final Pattern SINGLE = Pattern.compile(
            "(?<![\\p{L}\\d.,:/])(\\d+(?:[.,]\\d+)?)([ \\u00A0]?)(hrs|hr|h|mins|min|mn|secs|sec|segs|seg|s)(?![\\p{L}\\d_'’])");

    private static int rank(String token) {
        switch (token) {
            case "h":
            case "hr":
            case "hrs":
                return 0;
            case "m":
            case "min":
            case "mins":
            case "mn":
                return 1;
            default:
                return 2;
        }
    }

    /** Whether {@code token} names this unit in {@code lang} (also on its own, or only in a sequence). */
    private static boolean tokenOf(String token, int lang, boolean alone) {
        switch (token) {
            case "h":
            case "min":
                return true;
            case "hr":
            case "hrs":
            case "mins":
            case "secs":
            case "sec":
                return lang == EN;
            case "seg":
            case "segs":
                return lang == ES || lang == PT;
            case "mn":
                return lang == FR;
            case "m":
                return !alone;                                     // alone it is metres (or million)
            case "s":
                return !alone || lang != EN;                       // "the 90s" in English
            default:
                return false;
        }
    }

    private static String durationSequences(String text, int lang) {
        return replace(SEQUENCE, text, m -> {
            Matcher p = PAIR_ONLY.matcher(m.group());
            List<String> parts = new ArrayList<>();
            int lastRank = -1;
            while (p.find()) {
                String token = p.group(2);
                int r = rank(token);
                if (r <= lastRank || !tokenOf(token, lang, false)) {
                    return null;
                }
                lastRank = r;
                parts.add(count(p.group(1), TIME_NOUNS[r], lang));
            }
            return parts.size() >= 2 ? joinParts(parts, lang) : null;
        });
    }

    /** "10h30" (French, Portuguese): hours and minutes, of a clock or a duration alike. */
    private static final Pattern HOUR_MINUTE = Pattern.compile(
            "(?<![\\p{L}\\d.,:/])(\\d{1,2})[ \\u00A0]?h[ \\u00A0]?(\\d{2})(?![\\d\\p{L}]|[.,:]\\d)");

    private static String hourMinute(String text, int lang) {
        if (lang != FR && lang != PT) {
            return text;
        }
        return replace(HOUR_MINUTE, text, m -> {
            int h = Integer.parseInt(m.group(1));
            int min = Integer.parseInt(m.group(2));
            if (h > 23 || min > 59) {
                return null;
            }
            String hours = count(stripZeros(m.group(1)), HOUR, lang);
            if (min == 0) {
                return hours;
            }
            return hours + (lang == PT ? " e " : " ") + stripZeros(m.group(2));
        });
    }

    private static String durationSingles(String text, int lang) {
        return replace(SINGLE, text, m -> {
            String token = m.group(3);
            if (!tokenOf(token, lang, true) || "s".equals(token) && m.group(2).isEmpty()) {
                return null;                                       // "30s" glued: a decade, or a plural
            }
            return count(m.group(1), TIME_NOUNS[rank(token)], lang);
        });
    }

    private static final Pattern COLON_TIME = Pattern.compile(
            "(?<![\\d:.,\\p{L}])(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?![\\d:]|[.,]\\d)");
    private static final Pattern AFTER_CLOCK = Pattern.compile(
            "^[ \\u00A0]*(?:[ap]\\.?[ \\u00A0]?m\\.?(?![\\p{L}])|h(?![\\p{L}])|hs?\\b|uhr|horas?\\b|heures?\\b)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern AFTER_UNIT_WORD = Pattern.compile(
            "^[ \\u00A0]*(?:hours?|minutes?|seconds?|horas?|minutos?|segundos?|heures?|secondes?|min|mins|sec|secs|seg|s)(?![\\p{L}])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE_BEFORE = Pattern.compile("\\d{1,4}[-/.]\\d{1,2}[-/.]\\d{1,4}[T \\u00A0,]{1,3}$");
    private static final List<Set<String>> CLOCK_WORDS = Arrays.asList(
            set("at", "from", "to", "until", "till", "by", "since", "before", "after", "around", "about", "time"),
            set("a", "las", "la", "desde", "hasta", "de", "antes", "después", "sobre", "hacia", "hora"),
            set("às", "as", "das", "da", "até", "desde", "antes", "depois", "a", "de", "hora"),
            set("à", "a", "de", "jusqu'à", "jusqu’à", "vers", "dès", "depuis", "avant", "après", "heure"));
    private static final List<Set<String>> DURATION_WORDS = Arrays.asList(
            set("duration", "length", "remaining", "elapsed", "runtime", "took", "lasted", "lasts", "left", "playtime"),
            set("duración", "quedan", "queda", "restante", "restantes", "dura", "duró", "tardó", "transcurrido",
                    "transcurridos"),
            set("duração", "faltam", "falta", "restante", "restantes", "dura", "durou", "levou", "decorrido",
                    "decorridos"),
            set("durée", "reste", "restant", "restante", "restantes", "dure", "duré", "écoulé", "écoulée"));

    private static String durationOf(int h, int m, int s, int lang) {
        List<String> parts = new ArrayList<>();
        if (h > 0) {
            parts.add(count(String.valueOf(h), HOUR, lang));
        }
        if (m > 0) {
            parts.add(count(String.valueOf(m), MINUTE, lang));
        }
        if (s > 0) {
            parts.add(count(String.valueOf(s), SECOND, lang));
        }
        return parts.isEmpty() ? null : joinParts(parts, lang);
    }

    /** "duration 12:45", "duración del vídeo 12:45", "durée de la vidéo 12:45": up to four words back. */
    private static boolean isDurationWordBefore(String text, int start, int lang) {
        int at = start;
        for (int i = 0; i < 4; i++) {
            String word = wordBefore(text, at);
            if (word.isEmpty() || i == 0 && CLOCK_WORDS.get(lang).contains(word)) {
                return false;
            }
            if (DURATION_WORDS.get(lang).contains(word)) {
                return true;
            }
            at = wordBeforeStart(text, at);
        }
        return false;
    }

    /** "03:16:27" without a clock word before it is a duration; "12:45" only after "duration"... */
    private static String colonDurations(String text, int lang) {
        if (text.indexOf(':') < 0) {
            return text;
        }
        return replace(COLON_TIME, text, m -> {
            int a = Integer.parseInt(m.group(1));
            int b = Integer.parseInt(m.group(2));
            int c = m.group(3) != null ? Integer.parseInt(m.group(3)) : -1;
            if (b > 59 || c > 59) {
                return null;
            }
            String after = text.substring(m.end());
            if (AFTER_CLOCK.matcher(after).find() || AFTER_UNIT_WORD.matcher(after).find()) {
                return null;
            }
            String before = wordBefore(text, m.start());
            if (c >= 0) {
                if (CLOCK_WORDS.get(lang).contains(before)
                        || DATE_BEFORE.matcher(text.substring(Math.max(0, m.start() - 16), m.start())).find()) {
                    return null;
                }
                return durationOf(a, b, c, lang);
            }
            return isDurationWordBefore(text, m.start(), lang) ? durationOf(0, a, b, lang) : null;
        });
    }

    /** French clock times: "10:30" → "10 heures 30", "1:05" → "une heure 5". */
    private static String frenchClock(String text, int lang) {
        if (lang != FR || text.indexOf(':') < 0) {
            return text;
        }
        return replace(COLON_TIME, text, m -> {
            int h = Integer.parseInt(m.group(1));
            int min = Integer.parseInt(m.group(2));
            if (h > 23 || min > 59 || m.group(3) != null && Integer.parseInt(m.group(3)) > 59) {
                return null;
            }
            String after = text.substring(m.end());
            if (AFTER_UNIT_WORD.matcher(after).find()) {
                return null;
            }
            StringBuilder sb = new StringBuilder(count(String.valueOf(h), HOUR, FR));
            if (m.group(3) != null) {
                sb.append(' ').append(count(String.valueOf(min), MINUTE, FR))
                        .append(" et ").append(count(String.valueOf(Integer.parseInt(m.group(3))), SECOND, FR));
            } else if (min > 0) {
                sb.append(' ').append(min);
            }
            return sb.toString();
        });
    }

    // ---------------------------------------------------------------------------------------------
    // Units after a number: "1,4 GB", "120 km/h", "36,6 °C"
    // ---------------------------------------------------------------------------------------------

    private static final Map<String, Noun> UNITS = new HashMap<>();
    /** Tokens used only in some languages. */
    private static final Map<String, boolean[]> UNIT_LANGS = new HashMap<>();
    private static final boolean[] NOT_EN = {false, true, true, true};
    private static final boolean[] ONLY_FR = {false, false, false, true};
    private static final boolean[] ONLY_EN = {true, false, false, false};
    private static final boolean[] FEM_ES_PT_FR_ALL = {false, true, true, true};
    private static final boolean[] FEM_ES_PT = {false, true, true, false};

    private static void unit(Noun noun, String... tokens) {
        for (String token : tokens) {
            UNITS.put(token, noun);
        }
    }

    private static Noun per(Noun base, String[] perWords) {
        String[] one = new String[4];
        String[] many = new String[4];
        for (int i = 0; i < 4; i++) {
            one[i] = base.one[i] + perWords[i];
            many[i] = base.many[i] + perWords[i];
        }
        return noun(one, many, base.feminine);
    }

    static {
        String[] perSecond = words(" per second", " por segundo", " por segundo", " par seconde");
        String[] perHour = words(" per hour", " por hora", " por hora", " par heure");
        Noun kb = noun(words("kilobyte", "kilobyte", "quilobyte", "kilooctet"),
                words("kilobytes", "kilobytes", "quilobytes", "kilooctets"));
        Noun mb = noun(words("megabyte", "megabyte", "megabyte", "mégaoctet"),
                words("megabytes", "megabytes", "megabytes", "mégaoctets"));
        Noun gb = noun(words("gigabyte", "gigabyte", "gigabyte", "gigaoctet"),
                words("gigabytes", "gigabytes", "gigabytes", "gigaoctets"));
        Noun tb = noun(words("terabyte", "terabyte", "terabyte", "téraoctet"),
                words("terabytes", "terabytes", "terabytes", "téraoctets"));
        Noun pb = noun(words("petabyte", "petabyte", "petabyte", "pétaoctet"),
                words("petabytes", "petabytes", "petabytes", "pétaoctets"));
        Noun kbit = noun(words("kilobit", "kilobit", "quilobit", "kilobit"),
                words("kilobits", "kilobits", "quilobits", "kilobits"));
        Noun mbit = noun(words("megabit", "megabit", "megabit", "mégabit"),
                words("megabits", "megabits", "megabits", "mégabits"));
        Noun gbit = noun(words("gigabit", "gigabit", "gigabit", "gigabit"),
                words("gigabits", "gigabits", "gigabits", "gigabits"));
        unit(kb, "KB", "kB", "kb");
        unit(mb, "MB", "mb");
        unit(gb, "GB", "gb");
        unit(tb, "TB", "tb");
        unit(pb, "PB");
        unit(kb, "Ko", "ko");
        unit(mb, "Mo");
        unit(gb, "Go");
        unit(tb, "To");
        for (String t : new String[]{"Ko", "ko", "Mo", "Go", "To", "Ko/s", "Mo/s", "Go/s"}) {
            UNIT_LANGS.put(t, ONLY_FR);
        }
        unit(kbit, "Kb", "kbit", "Kbit");
        unit(mbit, "Mb", "Mbit");
        unit(gbit, "Gb", "Gbit");
        unit(per(kb, perSecond), "KB/s", "kB/s", "Ko/s");
        unit(per(mb, perSecond), "MB/s", "Mo/s");
        unit(per(gb, perSecond), "GB/s", "Go/s");
        unit(per(kbit, perSecond), "kbps", "Kbps", "kb/s", "Kb/s", "kbit/s", "Kbit/s");
        unit(per(mbit, perSecond), "Mbps", "Mb/s", "Mbit/s");
        unit(per(gbit, perSecond), "Gbps", "Gb/s", "Gbit/s");

        unit(noun(words("hertz", "hercio", "hertz", "hertz"), words("hertz", "hercios", "hertz", "hertz")), "Hz");
        unit(noun(words("kilohertz", "kilohercio", "quilohertz", "kilohertz"),
                words("kilohertz", "kilohercios", "quilohertz", "kilohertz")), "kHz", "KHz");
        unit(noun(words("megahertz", "megahercio", "megahertz", "mégahertz"),
                words("megahertz", "megahercios", "megahertz", "mégahertz")), "MHz");
        unit(noun(words("gigahertz", "gigahercio", "gigahertz", "gigahertz"),
                words("gigahertz", "gigahercios", "gigahertz", "gigahertz")), "GHz");

        unit(noun(words("milliamp hour", "miliamperio hora", "miliampere-hora", "milliampère-heure"),
                words("milliamp hours", "miliamperios hora", "miliamperes-hora", "milliampères-heure")), "mAh");
        unit(noun(words("watt hour", "vatio hora", "watt-hora", "wattheure"),
                words("watt hours", "vatios hora", "watts-hora", "wattheures")), "Wh");
        unit(noun(words("kilowatt hour", "kilovatio hora", "quilowatt-hora", "kilowattheure"),
                words("kilowatt hours", "kilovatios hora", "quilowatts-hora", "kilowattheures")), "kWh", "KWh");
        unit(noun(words("watt", "vatio", "watt", "watt"), words("watts", "vatios", "watts", "watts")), "W");
        unit(noun(words("kilowatt", "kilovatio", "quilowatt", "kilowatt"),
                words("kilowatts", "kilovatios", "quilowatts", "kilowatts")), "kW", "KW");
        unit(noun(words("megawatt", "megavatio", "megawatt", "mégawatt"),
                words("megawatts", "megavatios", "megawatts", "mégawatts")), "MW");
        unit(noun(words("volt", "voltio", "volt", "volt"), words("volts", "voltios", "volts", "volts")), "V");
        unit(noun(words("kilovolt", "kilovoltio", "quilovolt", "kilovolt"),
                words("kilovolts", "kilovoltios", "quilovolts", "kilovolts")), "kV");
        unit(noun(words("millivolt", "milivoltio", "milivolt", "millivolt"),
                words("millivolts", "milivoltios", "milivolts", "millivolts")), "mV");

        Noun km = noun(words("kilometer", "kilómetro", "quilômetro", "kilomètre"),
                words("kilometers", "kilómetros", "quilômetros", "kilomètres"));
        Noun meter = noun(words("meter", "metro", "metro", "mètre"), words("meters", "metros", "metros", "mètres"));
        Noun mile = noun(words("mile", "milla", "milha", "mile"), words("miles", "millas", "milhas", "miles"),
                FEM_ES_PT);
        unit(km, "km");
        unit(noun(words("centimeter", "centímetro", "centímetro", "centimètre"),
                words("centimeters", "centímetros", "centímetros", "centimètres")), "cm");
        unit(noun(words("millimeter", "milímetro", "milímetro", "millimètre"),
                words("millimeters", "milímetros", "milímetros", "millimètres")), "mm");
        unit(meter, "m");
        UNIT_LANGS.put("m", NOT_EN);
        String[] square = words("square ", " cuadrado", " quadrado", " carré");
        String[] squares = words("square ", " cuadrados", " quadrados", " carrés");
        for (Object[] sq : new Object[][]{{meter, "m²"}, {km, "km²"}}) {
            Noun base = (Noun) sq[0];
            String[] one = new String[4];
            String[] many = new String[4];
            one[EN] = square[EN] + base.one[EN];
            many[EN] = squares[EN] + base.many[EN];
            for (int i = 1; i < 4; i++) {
                one[i] = base.one[i] + square[i];
                many[i] = base.many[i] + squares[i];
            }
            unit(noun(one, many), (String) sq[1]);
        }
        unit(per(km, perHour), "km/h", "kph");
        UNIT_LANGS.put("kph", ONLY_EN);
        unit(per(mile, perHour), "mph");
        unit(per(meter, perSecond), "m/s");

        unit(noun(words("kilogram", "kilogramo", "quilograma", "kilogramme"),
                words("kilograms", "kilogramos", "quilogramas", "kilogrammes")), "kg");
        unit(noun(words("gram", "gramo", "grama", "gramme"), words("grams", "gramos", "gramas", "grammes")), "g");
        unit(noun(words("milligram", "miligramo", "miligrama", "milligramme"),
                words("milligrams", "miligramos", "miligramas", "milligrammes")), "mg");
        unit(noun(words("pound", "libra", "libra", "livre"), words("pounds", "libras", "libras", "livres"),
                FEM_ES_PT_FR_ALL), "lb", "lbs");
        unit(noun(words("ounce", "onza", "onça", "once"), words("ounces", "onzas", "onças", "onces"),
                FEM_ES_PT_FR_ALL), "oz");
        unit(noun(words("foot", "pie", "pé", "pied"), words("feet", "pies", "pés", "pieds")), "ft");
        unit(noun(words("liter", "litro", "litro", "litre"), words("liters", "litros", "litros", "litres")), "l", "L");
        unit(noun(words("milliliter", "mililitro", "mililitro", "millilitre"),
                words("milliliters", "mililitros", "mililitros", "millilitres")), "ml", "mL");
        unit(noun(words("centiliter", "centilitro", "centilitro", "centilitre"),
                words("centiliters", "centilitros", "centilitros", "centilitres")), "cl", "cL");

        Noun degree = noun(words("degree", "grado", "grau", "degré"), words("degrees", "grados", "graus", "degrés"));
        unit(per(degree, words(" Celsius", " Celsius", " Celsius", " Celsius")), "°C", "ºC", "° C");
        unit(per(degree, words(" Fahrenheit", " Fahrenheit", " Fahrenheit", " Fahrenheit")), "°F", "ºF", "° F");
        unit(degree, "°");
        UNIT_LANGS.put("°", new boolean[]{true, false, false, true});
        DEGREE = degree;
    }

    private static Noun DEGREE;
    private static final Pattern[] UNIT_PATTERNS = new Pattern[4];
    /** After a one-letter unit: a number or a name ("5 W 23rd St", "5 W Main St") – not a unit. */
    private static final Pattern NOT_AFTER_SHORT_UNIT = Pattern.compile("[ \\u00A0]+(?:\\d|\\p{Lu}\\p{Ll})");

    static {
        for (int lang = 0; lang < 4; lang++) {
            List<String> tokens = new ArrayList<>();
            for (String token : UNITS.keySet()) {
                boolean[] langs = UNIT_LANGS.get(token);
                if (langs == null || langs[lang]) {
                    tokens.add(token);
                }
            }
            tokens.sort(Comparator.comparingInt(String::length).reversed());
            StringBuilder alt = new StringBuilder();
            for (String token : tokens) {
                if (alt.length() > 0) {
                    alt.append('|');
                }
                alt.append(Pattern.quote(token));
            }
            UNIT_PATTERNS[lang] = Pattern.compile("(?<![\\p{L}\\d.,:_/@#$€£¥-])(\\d+(?:[.,]\\d+)*)([ \\u00A0]?)(" + alt
                    + ")(?![\\p{L}\\d_²/'’])");
        }
    }

    private static String units(String text, int lang) {
        String t = replace(UNIT_PATTERNS[lang], text, m -> {
            String token = m.group(3);
            Noun noun = UNITS.get(token);
            if (noun == null || token.length() == 1 && !isShortUnit(text, m, lang)) {
                return null;
            }
            return count(m.group(1), noun, lang);
        });
        return lang == PT && t.indexOf('°') >= 0 ? portugueseDegrees(t) : t;
    }

    /** Words before a numbered item: "Article 5g", "artículo 3m" are items, not units. */
    private static final Set<String> ITEM_WORDS = set("article", "articles", "art", "paragraph", "point", "points",
            "section", "annex", "item", "items", "chapter", "rule", "amendment", "amendments", "artículo",
            "artículos", "apartado", "punto", "anexo", "enmienda", "artigo", "artigos", "alínea", "parágrafo",
            "ponto", "anexo", "alteração", "alinéa", "paragraphe", "annexe", "amendement");
    private static final Pattern YEAR = Pattern.compile("(?:19|20)\\d\\d");

    /** A one-letter unit ("5 W", "2 l", "500 g") that is not a street, an item or a year's letter. */
    private static boolean isShortUnit(String text, Matcher m, int lang) {
        if (NOT_AFTER_SHORT_UNIT.matcher(text).region(m.end(), text.length()).lookingAt()) {
            return false;                                          // "5 W 23rd St", "5 W Main St"
        }
        if (m.group(2).isEmpty()) {
            String token = m.group(3);
            if (Character.isLowerCase(token.charAt(0)) && YEAR.matcher(m.group(1)).matches()) {
                return false;                                      // "en el año 2003m"
            }
            return !ITEM_WORDS.contains(wordBefore(text, m.start()));
        }
        return true;
    }

    private static final Pattern PT_DEGREE = Pattern.compile("(?<![\\p{L}\\d.,])(\\d{1,3})°(?![\\p{L}\\d])");
    private static final Set<String> PT_DETERMINERS = set("o", "do", "no", "ao", "pelo", "seu", "meu", "nosso",
            "este", "esse", "neste", "nesse", "deste", "desse");
    private static final Set<String> PT_FEMININE_DETERMINERS = set("da", "na", "pela", "sua", "minha", "nossa",
            "esta", "essa", "nesta", "nessa", "desta", "dessa");
    private static final Pattern PT_DATE_AFTER = Pattern.compile(
            "[ \\u00A0]+de[ \\u00A0]+(?:janeiro|fevereiro|março|abril|maio|junho|julho|agosto|setembro|outubro|novembro|dezembro)(?![\\p{L}])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PT_DEGREE_AFTER = Pattern.compile("[ \\u00A0]*(?:$|[.,;:!?)\\]]|(?:e|de|a|em|para|ou)(?![\\p{L}]))");

    /**
     * "°" in Portuguese is a degree ("ângulo de 90°") or, written for "º", an ordinal ("o 1° lugar",
     * "1° de maio"); left as it is where neither is clear.
     */
    private static String portugueseDegrees(String text) {
        return replace(PT_DEGREE, text, m -> {
            String before = wordBefore(text, m.start());
            if (PT_FEMININE_DETERMINERS.contains(before)) {
                return m.group(1) + "ª";                           // "a 1° vez"
            }
            if (PT_DETERMINERS.contains(before)
                    || PT_DATE_AFTER.matcher(text).region(m.end(), text.length()).lookingAt()) {
                return m.group(1) + "º";
            }
            if (PT_DEGREE_AFTER.matcher(text).region(m.end(), text.length()).lookingAt()) {
                return count(m.group(1), DEGREE, PT);
            }
            return null;
        });
    }

    // ---------------------------------------------------------------------------------------------
    // Ordinals: "1.º" (Spanish, Portuguese); "1er", "2e", "XXIe" (French)
    // ---------------------------------------------------------------------------------------------

    private static final Pattern ORDINAL_DOT = Pattern.compile("(?<![\\d.,])(\\d+)\\.([ºª°])");
    private static final Pattern FR_ORDINAL = Pattern.compile(
            "(?<![\\p{L}\\d.,])(\\d{1,3})(er|re|ère|ème|eme|e|è|nd|nde)(?![\\p{L}\\d])");
    private static final Pattern FR_ROMAN_ORDINAL = Pattern.compile(
            "(?<![\\p{L}\\d])([IVX]{1,6})(er|re|ère|ème|e)(?![\\p{L}\\d])");

    private static String ordinals(String text, int lang) {
        if (lang == PT) {
            return replace(ORDINAL_DOT, text, m -> m.group(1) + ("°".equals(m.group(2)) ? "º" : m.group(2)));
        }
        if (lang == ES) {
            String t = replace(ORDINAL_DOT, text, m -> m.group(1) + ("°".equals(m.group(2)) ? "º" : m.group(2)));
            return t.indexOf('º') >= 0 || t.indexOf('°') >= 0 ? spanishOrdinals(t) : t;
        }
        if (lang != FR) {
            return text;
        }
        return replace(FR_ORDINAL, text, m -> frenchOrdinal(Integer.parseInt(m.group(1)), m.group(2)));
    }

    private static final Pattern ES_ORDINAL = Pattern.compile("(?<![\\p{L}\\d.,])(\\d{1,2})([º°])(?![\\p{L}\\d])");
    /** Words after which an ordinal is not before its noun: "el 1º de mayo", "el 1º y el 2º". */
    private static final Pattern ES_NOUN_AFTER = Pattern.compile(
            "[ \\u00A0]+(?!(?:de|del|y|e|o|u|a|al|en|que|con|por|para|entre|sin|según|como|ni|pero)(?![\\p{L}]))\\p{L}",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Set<String> ES_DETERMINERS = set("el", "del", "al", "este", "ese", "aquel", "nuestro",
            "vuestro");
    private static final Set<String> ES_FEMININE_DETERMINERS = set("la", "esta", "esa", "aquella", "nuestra",
            "vuestra");
    private static final String[] ES_TENTHS = {"", "décimo", "vigésimo", "trigésimo", "cuadragésimo",
            "quincuagésimo", "sexagésimo", "septuagésimo", "octogésimo", "nonagésimo"};

    /**
     * Spanish ordinals before a masculine noun are shortened: "1º lugar" → "primer lugar" (the engine
     * says "primero lugar"), "21º puesto" → "vigésimo primer puesto". "°" written for "º" after
     * "el"/"la" ("el 1° lugar", "la 1° vez") is read as the ordinal, not "un grado".
     */
    private static String spanishOrdinals(String text) {
        return replace(ES_ORDINAL, text, m -> {
            String number = m.group(1);
            boolean degreeSign = "°".equals(m.group(2));
            if (degreeSign) {
                String before = wordBefore(text, m.start());
                if (ES_FEMININE_DETERMINERS.contains(before)) {
                    return number + "ª";
                }
                if (!ES_DETERMINERS.contains(before)) {
                    return null;                                   // "90°": degrees, read by the engine
                }
            }
            if (!ES_NOUN_AFTER.matcher(text).region(m.end(), text.length()).lookingAt()) {
                return degreeSign ? number + "º" : null;
            }
            int n = Integer.parseInt(number);
            int ones = n % 10;
            if (n == 0 || ones != 1 && ones != 3) {
                return degreeSign ? number + "º" : null;
            }
            String shortWord = ones == 1 ? "primer" : "tercer";
            return n < 10 ? shortWord : ES_TENTHS[n / 10] + " " + shortWord;
        });
    }

    private static int roman(String s) {
        int total = 0;
        int prev = 0;
        for (int i = s.length() - 1; i >= 0; i--) {
            char c = s.charAt(i);
            int v = c == 'I' ? 1 : c == 'V' ? 5 : 10;
            total += v < prev ? -v : v;
            prev = Math.max(prev, v);
        }
        // Only the standard form: "IIII" or "VX" are not numbers.
        return total > 0 && total < 40 && toRoman(total).equals(s) ? total : 0;
    }

    private static String toRoman(int n) {
        StringBuilder sb = new StringBuilder();
        while (n >= 10) {
            sb.append('X');
            n -= 10;
        }
        String[] units = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX"};
        return sb.append(units[n]).toString();
    }

    private static final String[] FR_UNITS = {"zéro", "un", "deux", "trois", "quatre", "cinq", "six", "sept", "huit",
            "neuf", "dix", "onze", "douze", "treize", "quatorze", "quinze", "seize", "dix-sept", "dix-huit", "dix-neuf"};

    /** French cardinal 1..999 ("quatre-vingt-un", "deux cents"). */
    static String frenchCardinal(int n) {
        if (n < 20) {
            return FR_UNITS[n];
        }
        if (n < 100) {
            int tens = n / 10;
            int ones = n % 10;
            if (tens == 7 || tens == 9) {
                String base = tens == 7 ? "soixante" : "quatre-vingt";
                int rest = n - (tens == 7 ? 60 : 80);
                return base + (rest == 11 && tens == 7 ? " et " : "-") + FR_UNITS[rest];
            }
            if (tens == 8) {
                return ones == 0 ? "quatre-vingts" : "quatre-vingt-" + FR_UNITS[ones];
            }
            String base = FR_TENS[tens];
            if (ones == 0) {
                return base;
            }
            return base + (ones == 1 ? " et un" : "-" + FR_UNITS[ones]);
        }
        int hundreds = n / 100;
        int rest = n % 100;
        String head = hundreds == 1 ? "cent" : FR_UNITS[hundreds] + (rest == 0 ? " cents" : " cent");
        return rest == 0 ? head : head + " " + frenchCardinal(rest);
    }

    /** "premier", "première", "seconde", "vingt et unième", "quatre-vingtième". */
    static String frenchOrdinal(int n, String suffix) {
        if (n < 1 || n > 999) {
            return null;
        }
        boolean feminine = suffix.startsWith("r") || suffix.equals("ère");
        if (n == 1) {
            if (suffix.equals("er")) {
                return "premier";
            }
            return feminine ? "première" : null;                   // "1e" is not written
        }
        if (suffix.equals("er") || feminine) {
            return null;                                           // "2er", "3re": not ordinals
        }
        if (suffix.startsWith("nd")) {
            return n == 2 ? (suffix.equals("nde") ? "seconde" : "second") : null;
        }
        String cardinal = frenchCardinal(n);
        if (cardinal.endsWith("quatre-vingts")) {
            cardinal = cardinal.substring(0, cardinal.length() - 1);
        } else if (cardinal.endsWith(" cents")) {
            cardinal = cardinal.substring(0, cardinal.length() - 1);
        }
        if (cardinal.endsWith("cinq")) {
            return cardinal + "uième";
        }
        if (cardinal.endsWith("neuf")) {
            return cardinal.substring(0, cardinal.length() - 1) + "vième";
        }
        if (cardinal.endsWith("e")) {
            return cardinal.substring(0, cardinal.length() - 1) + "ième";
        }
        return cardinal + "ième";
    }

    // ---------------------------------------------------------------------------------------------
    // Decimals in Portuguese and French: the engine drops the comma ("1,4" → "um quatro")
    // ---------------------------------------------------------------------------------------------

    private static final Pattern DECIMAL_COMMA = Pattern.compile(
            "(?<![\\d.,])(\\d{1,3}(?:\\.\\d{3})+|\\d+),(\\d+)(?![\\d]|[.,]\\d)");
    private static final Pattern DECIMAL_DOT = Pattern.compile(
            "(?<![\\d.,])(\\d+)\\.(\\d{1,2}|\\d{4,})(?![\\d]|[.,]\\d)");
    private static final Pattern DOTTED = Pattern.compile("(?<![\\d.,])\\d+(?:\\.\\d+){2,}(?![\\d]|[.,]\\d)");
    private static final String[] COMMA_WORD = {null, null, "vírgula", "virgule"};
    private static final String[] POINT_WORD = {null, null, "ponto", "point"};

    /** Digits after the comma: up to two as a number ("75"), else one by one ("1 4 1 5 9"). */
    private static String fraction(String digits) {
        if (digits.length() <= 2 && digits.charAt(0) != '0') {
            return digits;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(digits.charAt(i));
        }
        return sb.toString();
    }

    private static String decimals(String text, int lang) {
        if (lang != PT && lang != FR) {
            return text;
        }
        String t = text;
        if (t.indexOf(',') >= 0) {
            t = replace(DECIMAL_COMMA, t, m -> m.group(1) + " " + COMMA_WORD[lang] + " " + fraction(m.group(2)));
        }
        if (t.indexOf('.') >= 0) {
            t = replace(DOTTED, t, m -> {
                String[] groups = m.group().split("\\.");
                boolean thousands = groups[0].length() <= 3;
                for (int i = 1; i < groups.length; i++) {
                    thousands &= groups[i].length() == 3;
                }
                return thousands ? null : String.join(" " + POINT_WORD[lang] + " ", groups);
            });
            t = replace(DECIMAL_DOT, t, m -> m.group(1) + " " + POINT_WORD[lang] + " " + fraction(m.group(2)));
        }
        return t;
    }

    // ---------------------------------------------------------------------------------------------
    // Arithmetic between numbers: "2 + 2 = 4"
    // ---------------------------------------------------------------------------------------------

    private static final Pattern MATH = Pattern.compile("(?<=\\d)[ \\u00A0]+([+=×÷])[ \\u00A0]+(?=[\\d(−-])");
    private static final Map<Character, String[]> MATH_WORDS = new HashMap<>();

    static {
        MATH_WORDS.put('+', words("plus", "más", "mais", "plus"));
        MATH_WORDS.put('=', words("equals", "igual a", "igual a", "égale"));
        MATH_WORDS.put('×', words("times", "por", "vezes", "fois"));
        MATH_WORDS.put('÷', words("divided by", "entre", "dividido por", "divisé par"));
    }

    private static String math(String text, int lang) {
        return replace(MATH, text, m -> " " + MATH_WORDS.get(m.group(1).charAt(0))[lang] + " ");
    }

    // ---------------------------------------------------------------------------------------------
    // English "9am" / "9 PM" (the engine says the word "am")
    // ---------------------------------------------------------------------------------------------

    private static final Pattern AM_PM = Pattern.compile(
            "(?<![\\p{L}\\d:.,])(\\d{1,2})[ \\u00A0]?([AaPp])\\.?[Mm]\\.?(?![\\p{L}\\d])");

    private static String amPm(String text, int lang) {
        if (lang != EN) {
            return text;
        }
        return replace(AM_PM, text, m -> {
            int h = Integer.parseInt(m.group(1));
            if (h < 1 || h > 12) {
                return null;
            }
            boolean fullStop = m.group().endsWith(".") && EnglishTimeReader.endsSentence(text, m.end());
            return m.group(1) + " " + m.group(2).toLowerCase(Locale.ROOT) + " m" + (fullStop ? "." : "");
        });
    }

    // ---------------------------------------------------------------------------------------------
    // Abbreviations
    // ---------------------------------------------------------------------------------------------

    /** Titles before a name: the dot is not the end of a sentence. */
    private static final List<Map<String, String>> TITLES = new ArrayList<>();
    /** Abbreviations read the same anywhere. */
    private static final List<Map<String, String>> PLAIN = new ArrayList<>();
    /** Abbreviations whose dot often also ends the sentence ("..., etc. Then"). */
    private static final Set<String> SENTENCE_FINAL = set("etc.", "ud.", "uds.", "vd.", "vds.", "av. j.-c.",
            "apr. j.-c.");
    /** Abbreviations read so only before a number ("No. 5", "pág. 12"). */
    private static final List<Map<String, String>> BEFORE_NUMBER = new ArrayList<>();
    private static final Pattern[] TITLE_PATTERNS = new Pattern[4];
    private static final Pattern[] PLAIN_PATTERNS = new Pattern[4];
    private static final Pattern[] NUMBER_PATTERNS = new Pattern[4];

    private static Map<String, String> map(String... pairs) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            m.put(pairs[i], pairs[i + 1]);
        }
        return m;
    }

    static {
        TITLES.add(map("Dr.", "Doctor", "Dr", "Doctor", "Mr.", "Mister", "Mrs.", "Missus", "Mrs", "Missus",
                "Ms.", "Miz", "Ms", "Miz", "Prof.", "Professor", "Rev.", "Reverend", "Gen.", "General",
                "Col.", "Colonel", "Lt.", "Lieutenant", "Capt.", "Captain", "Sgt.", "Sergeant", "Gov.", "Governor",
                "Sen.", "Senator", "Rep.", "Representative", "Pres.", "President", "Mt.", "Mount",
                "St.", "Saint"));
        TITLES.add(map("Sr.", "señor", "Sra.", "señora", "Srta.", "señorita", "Dr.", "doctor", "Dra.", "doctora",
                "Lic.", "licenciado", "Ing.", "ingeniero", "Prof.", "profesor", "Profa.", "profesora",
                "Av.", "avenida", "Avda.", "avenida"));
        TITLES.add(map("Sr.", "senhor", "Sra.", "senhora", "Srta.", "senhorita", "Dr.", "doutor", "Dra.", "doutora",
                "Prof.", "professor", "Profa.", "professora", "Av.", "avenida"));
        TITLES.add(map("M.", "Monsieur", "MM.", "Messieurs", "Mme", "Madame", "Mme.", "Madame", "Mmes", "Mesdames",
                "Mlle", "Mademoiselle", "Mlle.", "Mademoiselle", "Mlles", "Mesdemoiselles", "Dr", "Docteur",
                "Dr.", "Docteur", "Pr", "Professeur", "Pr.", "Professeur"));

        // Keys in lower case: matched in any case, the replacement capitalized like the match.
        PLAIN.add(map("e.g.", "for example", "i.e.", "that is", "vs.", "versus", "approx.", "approximately"));
        PLAIN.add(map("p. ej.", "por ejemplo", "p.ej.", "por ejemplo", "por ej.", "por ejemplo",
                "ud.", "usted", "uds.", "ustedes", "vd.", "usted", "vds.", "ustedes", "aprox.", "aproximadamente",
                "tel.", "teléfono"));
        PLAIN.add(map("p. ex.", "por exemplo", "p.ex.", "por exemplo", "por ex.", "por exemplo",
                "aprox.", "aproximadamente", "tel.", "telefone"));
        PLAIN.add(map("p. ex.", "par exemple", "p.ex.", "par exemple", "par ex.", "par exemple", "etc.", "et cetera",
                "c.-à-d.", "c'est-à-dire", "av. j.-c.", "avant Jésus-Christ", "apr. j.-c.", "après Jésus-Christ",
                "env.", "environ", "tél.", "téléphone"));

        BEFORE_NUMBER.add(map("No.", "number", "Nos.", "numbers", "p.", "page", "pp.", "pages",
                "Vol.", "volume", "vol.", "volume", "Fig.", "figure", "fig.", "figure", "Ch.", "chapter",
                "ch.", "chapter", "Sec.", "section", "sec.", "section", "Jan.", "January", "Jan", "January",
                "Feb.", "February", "Feb", "February", "Mar.", "March", "Mar", "March", "Apr.", "April", "Apr", "April",
                "Jun.", "June", "Jun", "June", "Jul.", "July", "Jul", "July", "Aug.", "August", "Aug", "August",
                "Sep.", "September", "Sep", "September", "Sept.", "September", "Sept", "September",
                "Oct.", "October", "Oct", "October", "Nov.", "November", "Nov", "November",
                "Dec.", "December", "Dec", "December"));
        BEFORE_NUMBER.add(map("pág.", "página", "págs.", "páginas", "núm.", "número", "nº", "número", "n.º", "número",
                "Nº", "número", "N.º", "número", "n°", "número", "N°", "número"));
        BEFORE_NUMBER.add(map("pág.", "página", "págs.", "páginas", "nº", "número", "n.º", "número", "Nº", "número",
                "N.º", "número", "n°", "número", "N°", "número"));
        BEFORE_NUMBER.add(map("n°", "numéro", "N°", "numéro", "nº", "numéro", "Nº", "numéro", "p.", "page",
                "pp.", "pages"));

        for (int lang = 0; lang < 4; lang++) {
            // French titles also before an article: "M. le Président", "Mme la ministre".
            String next = lang == FR ? "(?=[ \\u00A0]+(?:\\p{Lu}|(?:le|la|les)[ \\u00A0]+\\p{L}|l['’]\\p{L}))"
                    : "(?=[ \\u00A0]+\\p{Lu})";
            TITLE_PATTERNS[lang] = Pattern.compile("(?<![\\p{L}\\d.])(" + alternation(TITLES.get(lang).keySet())
                    + ")" + next);
            PLAIN_PATTERNS[lang] = Pattern.compile("(?<![\\p{L}\\d.])(" + alternation(PLAIN.get(lang).keySet())
                    + ")(?![\\p{L}\\d])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            NUMBER_PATTERNS[lang] = Pattern.compile("(?<![\\p{L}\\d.])(" + alternation(BEFORE_NUMBER.get(lang).keySet())
                    + ")(?=[ \\u00A0]?\\d)");
        }
    }

    private static String alternation(Set<String> keys) {
        List<String> list = new ArrayList<>(keys);
        list.sort(Comparator.comparingInt(String::length).reversed());
        StringBuilder sb = new StringBuilder();
        for (String key : list) {
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(Pattern.quote(key));
        }
        return sb.toString();
    }

    /** English words that come after a name: "Main St." → "Main Street", "John Smith Jr." → "Junior". */
    private static final Pattern EN_AFTER_NAME = Pattern.compile(
            "(?<=[ \\u00A0])(St|Ave|Blvd|Rd|Jr|Sr)\\.(?=([ \\u00A0]+\\p{Lu})|[ \\u00A0]+|[,;:!?)]|$)");
    private static final Pattern NAME_BEFORE = Pattern.compile("\\p{Lu}\\p{Ll}{1,30},?[ \\u00A0]$");
    private static final Map<String, String> EN_AFTER_NAME_WORDS = map("St", "Street", "Ave", "Avenue",
            "Blvd", "Boulevard", "Rd", "Road", "Jr", "Junior", "Sr", "Senior");
    private static final Pattern EN_VS = Pattern.compile("(?<![\\p{L}\\d.])vs(?![\\p{L}\\d.])");

    private static String abbreviations(String text, int lang) {
        String t = text;
        if (lang == EN) {
            final String named = t;
            t = replace(EN_AFTER_NAME, named, m -> {
                if (!NAME_BEFORE.matcher(named).region(Math.max(0, m.start() - 34), m.start()).find()) {
                    return null;                                   // only after a name: "Main St.", "Smith Jr."
                }
                String word = EN_AFTER_NAME_WORDS.get(m.group(1));
                // A capitalized word after it starts a new sentence: the dot stays.
                return m.group(2) != null || m.end() == m.regionEnd() ? word + "." : word;
            });
            t = replace(EN_VS, t, m -> "versus");
        }
        final String titled = t;
        t = replace(TITLE_PATTERNS[lang], titled, m -> {
            String key = m.group(1);
            if (lang == FR && key.equals("M.") && namedBefore(titled, m.start())) {
                return null;                                       // "Jean M. Dupont": an initial
            }
            return TITLES.get(lang).get(key);
        });
        final String plain = t;
        t = replace(PLAIN_PATTERNS[lang], plain, m -> {
            String word = PLAIN.get(lang).get(m.group(1).toLowerCase(Locale.ROOT));
            if (word == null) {
                return null;
            }
            word = capitalizedLike(m.group(1), word);
            // "..., etc. Puis": the abbreviation's dot was also the full stop.
            return SENTENCE_FINAL.contains(m.group(1).toLowerCase(Locale.ROOT))
                    && EnglishTimeReader.endsSentence(plain, m.end()) ? word + "." : word;
        });
        if (hasDigit(t)) {
            t = replace(NUMBER_PATTERNS[lang], t,
                    m -> capitalizedLike(m.group(1), BEFORE_NUMBER.get(lang).get(m.group(1))) + " ");
            t = t.replaceAll("(?<=\\p{L}) {2}(?=\\d)", " ");
        }
        return t;
    }

    /** {@code word} with a capital first letter when {@code like} starts with one. */
    private static String capitalizedLike(String like, String word) {
        if (like.isEmpty() || word.isEmpty() || !Character.isUpperCase(like.charAt(0))
                || Character.isUpperCase(word.charAt(0))) {
            return word;
        }
        return Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    /** A capitalized word right before {@code start}: the abbreviation is a middle initial. */
    private static boolean namedBefore(String text, int start) {
        int i = start;
        while (i > 0 && text.charAt(i - 1) == ' ') {
            i--;
        }
        int end = i;
        while (i > 0 && Character.isLetter(text.charAt(i - 1))) {
            i--;
        }
        return end > i && Character.isUpperCase(text.charAt(i));
    }

    /** "Tom & Jerry", "R&D". */
    private static final Pattern AMPERSAND = Pattern.compile("(?<=\\p{L}|\\d)(?:[ \\u00A0]+&[ \\u00A0]+|&(?=\\p{Lu}))");

    private static String ampersand(String text, int lang) {
        if (text.indexOf('&') < 0 || text.contains("://") || text.contains("=")) {
            return text;
        }
        return replace(AMPERSAND, text, m -> " " + AND[lang] + " ");
    }
}
