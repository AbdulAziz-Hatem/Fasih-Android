package org.pbt.fasih;

/**
 * Numbers written with leading zeros ("007", "0501234567") are read digit by
 * digit; everything else is read as a cardinal number.
 */
public final class LeadingZeroHelper {

    private LeadingZeroHelper() {
    }

    public static String formatCardinalPreservingLeadingZeros(String number) {
        if (number == null || number.isEmpty()) {
            return number;
        }
        String digits = ArabicTextNormalizer.ArNorm.toAsciiDigits(number).trim();
        return hasLeadingZeroMultiDigit(digits)
                ? ArabicTextNormalizer.ArNorm.spellDigits(digits)
                : ArabicTextNormalizer.ArNorm.cardinal(digits);
    }

    /** True for "0" followed by at least one more ASCII digit and nothing else. */
    public static boolean hasLeadingZeroMultiDigit(String digits) {
        if (digits == null || digits.length() < 2 || digits.charAt(0) != '0') {
            return false;
        }
        for (int i = 1; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
