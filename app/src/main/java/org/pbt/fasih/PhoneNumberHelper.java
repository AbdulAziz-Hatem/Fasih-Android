package org.pbt.fasih;

import android.content.Context;
import android.preference.PreferenceManager;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds phone numbers and rewrites them so the number readers speak them as phone numbers:
 * digit by digit (default), in pairs, following the groups the writer used, or (option off) as
 * ordinary numbers. Without this, +962791234567 was read as "nine hundred sixty-two billion..."
 * and 079-123-4567 as "079 minus 123 minus 4567".
 */
public final class PhoneNumberHelper {

    public static final String PREF_STYLE = "phone_number_reading";
    public static final String STYLE_DIGITS = "digits";
    public static final String STYLE_PAIRS = "pairs";
    public static final String STYLE_GROUPS = "groups";
    public static final String STYLE_PLAIN = "plain";
    /** In the order of the settings list. */
    public static final String[] STYLES = {STYLE_DIGITS, STYLE_PAIRS, STYLE_GROUPS, STYLE_PLAIN};

    private static final String D = "[0-9٠-٩۰-۹]";

    /** A digit run that may contain spaces, dashes, dots and parentheses between digits. */
    // A dot followed by a space ends a sentence, not a group of digits: "+963 11 656 3106. 1 SIM".
    private static final Pattern CANDIDATE = Pattern.compile(
            "(?<![\\p{L}\\p{N}.,/:])(\\+|00)?\\(?" + D + "(?:[" + "0-9٠-٩۰-۹" + " \\-()]|\\.(?!\\s))" + "{5,}" + D + "(?![\\p{L}\\p{N}%]|[.,]" + D + ")");

    private static final Pattern DATE = Pattern.compile("^" + D + "{1,4}[-/.]" + D + "{1,2}[-/.]" + D + "{1,4}$");

    /** Country calling codes, longest first, used to split an international number written without spaces. */
    private static final String[] COUNTRY_CODES = {
            "212", "213", "216", "218", "222", "249", "252", "253", "961", "962", "963", "964", "965", "966",
            "967", "968", "970", "971", "972", "973", "974", "90", "20", "44", "33", "49", "39", "34", "91",
            "92", "86", "81", "82", "7", "1"
    };

    private PhoneNumberHelper() {
    }

    /** Wraps a phone number in the text between the speech-preprocessing steps, see {@link #restore}. */
    static final char MARK_START = '\uE020';
    static final char MARK_END = '\uE021';
    private static final char MARK_ARABIC_SEPARATOR = '\uE01E';
    private static final char MARK_LATIN_SEPARATOR = '\uE01F';

    /**
     * Invisible characters next to a digit or "+": zero-width spaces and joiners, word joiners,
     * BOMs and direction marks or isolates. Phone apps put them in copied numbers
     * ("\u200B+\u200B9\u200B6\u200B3...") and they hide the number from {@link #CANDIDATE}.
     */
    private static final Pattern INVISIBLE_IN_NUMBER = Pattern.compile(
            "[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u2069\\uFEFF]+(?=[\\s+(]*[0-9\\u0660-\\u0669\\u06F0-\\u06F9+])"
                    + "|(?<=[0-9\\u0660-\\u0669\\u06F0-\\u06F9+)])[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u2069\\uFEFF]+");

    public static String apply(Context context, String text) {
        if (text == null || text.length() < 7) {
            return text;
        }
        text = INVISIBLE_IN_NUMBER.matcher(text).replaceAll("");
        String style = STYLE_DIGITS;
        try {
            if (context != null) {
                style = PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_STYLE, STYLE_DIGITS);
            }
        } catch (Throwable ignored) {
        }
        boolean plain = STYLE_PLAIN.equals(style);
        boolean arabicText = BilingualSegmenter.hasArabic(text);
        Matcher m = CANDIDATE.matcher(text);
        StringBuffer out = null;
        while (m.find()) {
            String match = m.group();
            String spoken = rewrite(match, plain ? STYLE_GROUPS : style, arabicText);
            if (spoken == null) {
                continue;
            }
            // Marked so that symbol reading leaves the number (and its "+", brackets, commas) alone.
            spoken = MARK_START + (plain ? match : spoken.replace("، ", String.valueOf(MARK_ARABIC_SEPARATOR))
                    .replace(", ", String.valueOf(MARK_LATIN_SEPARATOR))) + MARK_END;
            if (out == null) {
                out = new StringBuffer(text.length() + 32);
            }
            m.appendReplacement(out, Matcher.quoteReplacement(spoken));
        }
        if (out == null) {
            return text;
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Removes the marks {@link #apply} put around phone numbers; call once the other steps ran. */
    public static String restore(String text) {
        if (text == null || text.indexOf(MARK_START) < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == MARK_START || c == MARK_END) {
                continue;
            }
            if (c == MARK_ARABIC_SEPARATOR) {
                out.append("، ");
            } else if (c == MARK_LATIN_SEPARATOR) {
                out.append(", ");
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** The spoken form of {@code raw}, or null when it does not look like a phone number. */
    static String rewrite(String raw, String style, boolean arabicText) {
        String trimmed = raw.trim();
        boolean international = trimmed.startsWith("+") || trimmed.startsWith("00");
        String digitsOnly = trimmed.replaceAll("[^0-9٠-٩۰-۹]", "");
        int count = digitsOnly.length();
        if (count < 7 || count > 15 || DATE.matcher(trimmed).matches()) {
            return null;
        }
        boolean hasSeparators = trimmed.matches(".*[ \\-.()].*");
        boolean startsWithZero = digitsOnly.charAt(0) == '0' || digitsOnly.charAt(0) == '٠' || digitsOnly.charAt(0) == '۰';
        boolean bracketedArea = trimmed.startsWith("(");
        if (!international && !startsWithZero && !bracketedArea) {
            return null;                          // 5123456 alone is an ordinary number
        }
        if (trimmed.indexOf('.') >= 0 && !hasSeveral(trimmed, '.')) {
            return null;                          // a decimal number, not a phone number
        }

        List<String> groups = writtenGroups(trimmed);
        String prefix = "";
        if (trimmed.startsWith("+")) {
            prefix = "+";
        }
        if (trimmed.startsWith("00")) {
            // 00 is read as digits like the rest of the country code.
            groups.set(0, groups.get(0));
        }
        String separator = arabicText ? "، " : ", ";
        StringBuilder spoken = new StringBuilder(prefix);

        if (STYLE_GROUPS.equals(style) && groups.size() > 1) {
            for (int i = 0; i < groups.size(); i++) {
                if (i > 0) {
                    spoken.append(separator);
                }
                String g = groups.get(i);
                spoken.append(isZeroLed(g) || (i == 0 && international) ? spaced(g) : g);
            }
            return spoken.toString();
        }

        // Digit by digit or in pairs: the country code (if any) first, then the national number.
        String national = digitsOnly;
        if (international) {
            String afterPlus = digitsOnly.startsWith("00") && trimmed.startsWith("00") ? digitsOnly.substring(2) : digitsOnly;
            String code = groups.size() > 1 && trimmed.startsWith("+") ? groups.get(0).replaceAll("\\D", "") : countryCode(afterPlus);
            if (trimmed.startsWith("00")) {
                spoken.append(spaced("00")).append(' ');
            }
            spoken.append(spaced(code)).append(separator);
            national = afterPlus.substring(Math.min(code.length(), afterPlus.length()));
        }
        if (STYLE_PAIRS.equals(style)) {
            spoken.append(pairs(national, separator));
        } else {
            spoken.append(spaced(national));
        }
        return spoken.toString();
    }

    private static boolean hasSeveral(String s, char c) {
        int first = s.indexOf(c);
        return first >= 0 && s.indexOf(c, first + 1) > first;
    }

    private static List<String> writtenGroups(String raw) {
        List<String> groups = new ArrayList<>();
        for (String part : raw.split("[ \\-.()+]+")) {
            if (!part.isEmpty()) {
                groups.add(part);
            }
        }
        if (groups.isEmpty()) {
            groups.add(raw);
        }
        return groups;
    }

    private static boolean isZeroLed(String group) {
        char c = group.charAt(0);
        return c == '0' || c == '٠' || c == '۰';
    }

    private static String countryCode(String digits) {
        for (String code : COUNTRY_CODES) {
            if (digits.startsWith(code)) {
                return code;
            }
        }
        return digits.substring(0, Math.min(3, digits.length()));
    }

    /** "079" → "0 7 9": every digit read on its own. */
    private static String spaced(String digits) {
        StringBuilder sb = new StringBuilder(digits.length() * 2);
        for (int i = 0; i < digits.length(); i++) {
            if (!Character.isDigit(digits.charAt(i))) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(digits.charAt(i));
        }
        return sb.toString();
    }

    /** "0791234567" → "0 7, 91, 23, 45, 67": leading zeros and the next digit alone, then pairs. */
    private static String pairs(String digits, String separator) {
        int i = 0;
        StringBuilder sb = new StringBuilder();
        while (i < digits.length() && isZeroLed(digits.substring(i))) {
            i++;
        }
        if (i > 0 && i < digits.length()) {
            i++;                                   // the digit after the zeros joins them: "0 7"
            sb.append(spaced(digits.substring(0, i)));
        }
        while (i < digits.length()) {
            int end = Math.min(digits.length(), i + 2);
            if (sb.length() > 0) {
                sb.append(separator);
            }
            String pair = digits.substring(i, end);
            sb.append(isZeroLed(pair) ? spaced(pair) : pair);
            i = end;
        }
        return sb.toString();
    }
}
