package org.pbt.fasih;

import java.util.regex.Pattern;

/** Small Arabic spelling fixes and names for invisible formatting characters. */
public final class FasihTextExt {

    /** A consonant followed by a word-final yaa. */
    private static final Pattern PAT_FINAL_YA_KASRA = Pattern.compile(
            "([\\u0628-\\u063A\\u0641-\\u0648])(?=\\u064A(?![\\u0621-\\u064A\\u064B-\\u0652\\u0670]))");
    /** Diacritics that the engine should not see on a bare alif. */
    private static final Pattern PAT_ALIF_EXTRA_MARKS = Pattern.compile("\\u0627[\\u064C-\\u0652]+");
    /** Diacritics after an alif madda. */
    private static final Pattern PAT_MADDA_MARKS = Pattern.compile("\\u0622[\\u064B-\\u0652]+");

    private static final String INVISIBLE_SYMBOL = "رَمْزٌ خَفِيٌّ";

    private FasihTextExt() {
    }

    /** Puts a kasra on the consonant before a final yaa ("قاضي" → "قاضِي"). */
    public static String addFinalYaKasra(String text) {
        if (text == null || text.isEmpty() || text.indexOf('ي') < 0) {
            return text;
        }
        return PAT_FINAL_YA_KASRA.matcher(text).replaceAll("$1ِ");
    }

    /** Removes diacritics that were placed on alif or alif madda. */
    public static String stripAlifMarks(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        if (text.indexOf('ا') >= 0) {
            text = PAT_ALIF_EXTRA_MARKS.matcher(text).replaceAll("ا");
        }
        if (text.indexOf('آ') >= 0) {
            text = PAT_MADDA_MARKS.matcher(text).replaceAll("آ");
        }
        return text;
    }

    /** Spoken name of a single invisible character, or null. */
    public static String getInvisibleCharName(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.length() != 1) {
            return null;
        }
        char c = trimmed.charAt(0);
        switch (c) {
            case '­': // soft hyphen
                return "شَرْطَةٌ مَخْفِيَّةٌ";
            case '؜': // Arabic letter mark
                return "عَلَامَةٌ عَرَبِيَّةٌ";
            case '​': // zero width space
                return "مَسَافَةٌ صِفْرِيَّةٌ";
            case '‌': // zero width non-joiner
                return "مَانِعُ الوَصْلِ";
            case '‍': // zero width joiner
                return "وَاصِلٌ";
            case '‎': // left-to-right mark
                return "عَلَامَةُ اليَسَارِ";
            case '‏': // right-to-left mark
                return "عَلَامَةُ اليَمِينِ";
            case '﻿': // byte order mark
                return INVISIBLE_SYMBOL;
            default:
                // Bidi embeddings/overrides and the invisible operators.
                if ((c >= '‪' && c <= '‮') || (c >= '⁠' && c <= '⁩')) {
                    return INVISIBLE_SYMBOL;
                }
                return null;
        }
    }
}
