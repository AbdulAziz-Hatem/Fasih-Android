package org.pbt.fasih;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Arabic readings of numbers that need more than the engine's own number rules: thousands
 * separators (1,250,000), decimals, percentages and per-mille signs, and amounts of money.
 */
public final class ArabicNumberHelper {

    /** No digit, and no digit followed by a separator, right before the number. */
    public static final String BOUNDARY_LEFT = "(?<!\\d)(?<!\\d[.,\\u060c\\u066b\\u066c])";
    /** No digit, and no separator followed by a digit, right after the number. */
    public static final String BOUNDARY_RIGHT = "(?!\\d)(?![.,\\u060c\\u066b\\u066c]\\d)";

    /** A number with thousands separators (1,250 or 1,250,000), optionally with a decimal part. */
    private static final String THOUSANDS_CORE =
            "(?:\\d{1,3}(?:[,\\u066c]\\d{3}){2,}|[1-9]\\d{0,2}[,\\u066c]\\d{3})(?:\\.\\d+)?";

    /** Group 1: a number with thousands separators, or a plain or decimal number. */
    public static final String CURRENCY_NUMBER_CORE =
            "(" + THOUSANDS_CORE + "|\\d+(?:[.,\\u060c\\u066b]\\d+)?)";

    private static final Pattern PAT_THOUSANDS_FULL = Pattern.compile(
            BOUNDARY_LEFT + "(" + THOUSANDS_CORE + ")" + BOUNDARY_RIGHT);
    private static final Pattern PAT_THOUSANDS_STRICT_ONLY = Pattern.compile("^" + THOUSANDS_CORE + "$");
    private static final Pattern PAT_PERCENT = Pattern.compile(
            BOUNDARY_LEFT + CURRENCY_NUMBER_CORE + "(?=\\s*%)\\s*%");
    private static final Pattern PAT_PERMILLE = Pattern.compile(
            BOUNDARY_LEFT + CURRENCY_NUMBER_CORE + "(?=\\s*‰)\\s*‰");

    private ArabicNumberHelper() {
    }

    public static String[] splitSentencesSafely(String text) {
        return PausePunctuationHelper.splitSentencesSafely(text);
    }

    /** A number followed by {@code currency} (5 $, 1,250.50 دولار). */
    public static Pattern compileCurrencyPost(String currency) {
        return Pattern.compile(BOUNDARY_LEFT + CURRENCY_NUMBER_CORE + "\\s*" + Pattern.quote(currency));
    }

    /** {@code currency} followed by a number ($5, $ 1,250.50). */
    public static Pattern compileCurrencyPre(String currency) {
        return Pattern.compile(Pattern.quote(currency) + "\\s*" + CURRENCY_NUMBER_CORE + BOUNDARY_RIGHT);
    }

    private static boolean isAllZeros(String digits) {
        for (int i = 0; i < digits.length(); i++) {
            if (digits.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }

    /** "3" and "14" → "ثلاثة فاصلة واحد أربعة"; a zero fraction is read as one zero. */
    private static String decimalWords(String whole, String fraction) {
        if ("0".equals(fraction) || "00".equals(fraction)) {
            return ArabicTextNormalizer.ArNorm.cardinal(whole) + " فَاصِلَة صِفْرٌ";
        }
        return ArabicTextNormalizer.ArNorm.cardinal(whole) + " فَاصِلَة " + ArabicTextNormalizer.ArNorm.spellDigits(fraction);
    }

    /** Reads a number written with thousands separators or as a decimal. */
    private static String numberWords(String number) {
        if (number == null || number.isEmpty()) {
            return number;
        }
        if (PAT_THOUSANDS_STRICT_ONLY.matcher(number).matches()) {
            return thousandsWords(number);
        }
        String[] parts = number.split("[.,\\u060c\\u066b]", 2);
        if (parts.length == 2) {
            return decimalWords(parts[0], parts[1]);
        }
        return ArabicTextNormalizer.ArNorm.cardinal(number);
    }

    /** Reads "1,250,000" or "1,250.5" (separators already validated). */
    private static String thousandsWords(String number) {
        String plain = stripThousandsSeparators(number);
        int point = plain.indexOf('.');
        if (point >= 0) {
            return decimalWords(plain.substring(0, point), plain.substring(point + 1));
        }
        return ArabicTextNormalizer.ArNorm.cardinal(plain);
    }

    /**
     * An amount of money: "12.50" with unit "دولار" → "اثنا عشر دولار وَخمسون". The fraction is
     * read as hundredths; a zero fraction is not read.
     */
    public static String amountWords(String amount, String unit) {
        if (amount == null || amount.isEmpty()) {
            return unit;
        }
        String normalized;
        if (PAT_THOUSANDS_STRICT_ONLY.matcher(amount).matches()) {
            normalized = stripThousandsSeparators(amount);
        } else {
            normalized = amount.replace(',', '.').replace('،', '.').replace('٫', '.');
        }
        if (!normalized.contains(".")) {
            return ArabicTextNormalizer.ArNorm.cardinal(normalized) + " " + unit;
        }
        String[] parts = normalized.split("\\.", 2);
        String whole = ArabicTextNormalizer.ArNorm.cardinal(parts[0]);
        String fraction = parts[1];
        if (!fraction.isEmpty() && !isAllZeros(fraction)) {
            String hundredths = fraction.concat("00").substring(0, 2);
            return whole + " " + unit + " وَ" + ArabicTextNormalizer.ArNorm.cardinal(hundredths);
        }
        return whole + " " + unit;
    }

    /** "15%" → "خمسة عشر بالمئة", "5‰" → "خمسة بالألف". */
    public static String xPercent(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String withPercent = replaceNumbers(PAT_PERCENT, text, " بِالْمِئَةِ");
        return replaceNumbers(PAT_PERMILLE, withPercent, " بِالْأَلْفِ");
    }

    private static String replaceNumbers(Pattern pattern, String text, String suffix) {
        Matcher m = pattern.matcher(text);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(numberWords(m.group(1)) + suffix));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Reads every number written with thousands separators in {@code text}. */
    public static String replaceThousandsInNumbers(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        Matcher m = PAT_THOUSANDS_FULL.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuffer out = new StringBuffer();
        do {
            m.appendReplacement(out, Matcher.quoteReplacement(thousandsWords(m.group(1))));
        } while (m.find());
        m.appendTail(out);
        return out.toString();
    }

    private static char toWesternDigit(char c) {
        if (c >= '٠' && c <= '٩') {
            return (char) (c - '٠' + '0');
        }
        if (c >= '۰' && c <= '۹') {
            return (char) (c - '۰' + '0');
        }
        return c;
    }

    private static boolean isThousandsSeparator(char c) {
        return c == ',' || c == '٬';
    }

    /**
     * The end of the number starting at {@code start}: its digits, and its thousands groups when
     * they are written correctly (two or more groups, or one group after a non-zero lead).
     */
    public static int scanDigitOrThousandsEnd(String text, int start) {
        int length = text.length();
        int end = start;
        while (end < length && BilingualSegmenter.isDigit(text.charAt(end))) {
            end++;
        }
        int leadDigits = end - start;
        if (leadDigits < 1 || leadDigits > 3 || end >= length || !isThousandsSeparator(text.charAt(end))) {
            return end;
        }
        int groups = 0;
        int groupEnd = end;
        // A group is a separator and exactly three digits.
        while (groupEnd + 3 < length
                && isThousandsSeparator(text.charAt(groupEnd))
                && BilingualSegmenter.isDigit(text.charAt(groupEnd + 1))
                && BilingualSegmenter.isDigit(text.charAt(groupEnd + 2))
                && BilingualSegmenter.isDigit(text.charAt(groupEnd + 3))
                && !(groupEnd + 4 < length && BilingualSegmenter.isDigit(text.charAt(groupEnd + 4)))) {
            groups++;
            groupEnd += 4;
        }
        if (groups >= 2 || (groups == 1 && toWesternDigit(text.charAt(start)) != '0')) {
            return groupEnd;
        }
        return end;
    }

    public static String stripThousandsSeparators(String number) {
        if (number == null) {
            return null;
        }
        return number.replace(",", "").replace("٬", "");
    }
}
