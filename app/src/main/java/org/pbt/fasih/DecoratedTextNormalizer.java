package org.pbt.fasih;

import java.text.Normalizer;

/**
 * Turns "fancy" decorated text back into plain letters before anything else reads it.
 *
 * <p>Social media text is often written with Unicode look-alikes of letters: mathematical bold or
 * italic letters (𝐇𝐞𝐥𝐥𝐨, 𝘐𝘴𝘵𝘢𝘣𝘳𝘲), full-width letters, letters in circles or squares, small
 * capitals, superscript words, upside-down words and so on, decorated with ornaments such as
 * ˚ ⋆ ✧ or signs borrowed from ancient scripts. Speech engines know none of these characters and
 * skip them, so the decorated words are silent.
 *
 * <p>Text without any of these characters is returned unchanged (same object), so ordinary text is
 * never touched. Real accented letters, Greek, Cyrillic and other scripts, emoji (flags included),
 * keycaps, x², ½, ™, ℃ and Arabic marks are left alone.
 */
public final class DecoratedTextNormalizer {

    private DecoratedTextNormalizer() {
    }

    // Small capitals and other letter look-alikes without a Unicode compatibility mapping.
    private static final String SMALL_CAPS = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡʏᴢ";
    private static final String SMALL_CAPS_PLAIN = "abcdefghijklmnopqrstuvwyz";

    // Ornaments used around decorated text; read as nothing.
    private static final String ORNAMENTS = "˚˖⋆✧✦⊹₊‧꒰꒱⟡✩✮➳༘⋅ꕤꕥ⑅﹏⌇˗ˏˋˎˊ⁺˙ʚɞ୨୧𓆩𓆪";

    // Letters that only appear in upside-down text (not used by IPA as a group).
    private static final String FLIP_ONLY = "ɐɔǝɟƃɥıɾʞןɯɹʇʌʍʎ∀ꓭƆᗡƎℲ⅁ſꓘ⅂ԀꓤꓕՈɅ⅄";
    private static final String FLIP_PLAIN = "acefghijklmrtvwyABCDEFGJKLPRTUVY";

    // Cyrillic and Greek letters drawn like Latin ones, used inside Latin words.
    private static final String LOOKALIKES = "аеорсухіјѕԁԛԝүһкмтвнАВЕКМНОРСТХУІЈЅΑΒΕΖΗΙΚΜΝΟΡΤΥΧοιν";
    private static final String LOOKALIKES_LATIN = "aeopcyxijsdqwyhkmtbhABEKMHOPCTXYIJSABEZHIKMNOPTYXoiv";

    /** Returns {@code text} with decorated characters replaced by plain ones. */
    public static String normalize(String text) {
        if (text == null || text.isEmpty() || !containsDecoration(text)) {
            return text;
        }
        String result = mapCharacters(text);
        result = unflipUpsideDownRuns(result);
        result = fixMixedScriptWords(result);
        return result;
    }

    // ---------------------------------------------------------------------------------------------
    // Detection
    // ---------------------------------------------------------------------------------------------

    private static boolean containsDecoration(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (isTargetCodePoint(cp)) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return containsMixedScriptWord(text);
    }

    private static boolean isTargetCodePoint(int cp) {
        return isMathAlphanumeric(cp)
                || isLetterlikeLetter(cp)
                || (cp >= 0x1EE00 && cp <= 0x1EEFF)          // Arabic mathematical letters
                || isFullWidthAlphanumeric(cp)
                || isEnclosedAlphanumeric(cp)
                || isEnclosedSupplementLetter(cp)
                || SMALL_CAPS.indexOf(cp) >= 0
                || isModifierLetter(cp)
                || isOverlayMark(cp)
                || (cp >= 0x0300 && cp <= 0x036F)            // possible "zalgo" stacks
                || ORNAMENTS.indexOf(cp) >= 0 && cp <= 0xFFFF
                || isOrnamentCodePoint(cp)
                || isHistoricOrnament(cp)
                || (FLIP_ONLY.indexOf(cp) >= 0 && cp != 'ı' && cp != 'ſ')
                || cp == 0xFDF0 || (cp >= 0xFDF2 && cp <= 0xFDF9) || cp == 0xFDFB || cp == 0xFDFD;
    }

    /** Full-width letters and digits only; CJK text keeps its full-width punctuation. */
    private static boolean isFullWidthAlphanumeric(int cp) {
        return (cp >= 0xFF10 && cp <= 0xFF19) || (cp >= 0xFF21 && cp <= 0xFF3A) || (cp >= 0xFF41 && cp <= 0xFF5A);
    }

    private static boolean isMathAlphanumeric(int cp) {
        return cp >= 0x1D400 && cp <= 0x1D7FF;
    }

    /** ℂ ℊ ℋ ℌ ℍ ℎ ℐ ℑ ℒ ℓ ℕ ℙ ℚ ℛ ℜ ℝ ℤ ℨ ℬ ℭ ℯ ℰ ℱ ℳ ℴ ℹ and the double-struck italic ones. */
    private static boolean isLetterlikeLetter(int cp) {
        if (cp < 0x2100 || cp > 0x214F) {
            return false;
        }
        String plain = Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFKC);
        return plain.length() == 1 && Character.isLetter(plain.charAt(0)) && plain.charAt(0) < 0x80;
    }

    /** ①–⑳, ⑴–⒇, ⒈–⒛, ⒜–⒵, Ⓐ–ⓩ, ⓪–⓿. */
    private static boolean isEnclosedAlphanumeric(int cp) {
        return cp >= 0x2460 && cp <= 0x24FF;
    }

    /** 🄐–🄩 (parenthesized), 🄰–🅉 (squared), 🅐–🅩 (negative circled), 🅰–🆉 (negative squared). */
    private static boolean isEnclosedSupplementLetter(int cp) {
        return (cp >= 0x1F110 && cp <= 0x1F129) || (cp >= 0x1F130 && cp <= 0x1F149)
                || (cp >= 0x1F150 && cp <= 0x1F169) || (cp >= 0x1F170 && cp <= 0x1F189);
    }

    private static boolean isModifierLetter(int cp) {
        return (cp >= 0x1D2C && cp <= 0x1D6A) || (cp >= 0x1D9B && cp <= 0x1DBF)
                || (cp >= 0x2090 && cp <= 0x209C) || cp == 0x2071 || cp == 0x207F
                || cp == 0x02B0 || cp == 0x02B2 || cp == 0x02B3 || cp == 0x02B7 || cp == 0x02B8
                || cp == 0x02E1 || cp == 0x02E2 || cp == 0x02E3;
    }

    /** Combining strokes drawn through, over or under letters (strikethrough, underline). */
    private static boolean isOverlayMark(int cp) {
        return cp == 0x0305 || cp == 0x0332 || cp == 0x0333 || (cp >= 0x0335 && cp <= 0x0338)
                || (cp >= 0x20D0 && cp <= 0x20DC) || (cp >= 0x20DE && cp <= 0x20E2);
    }

    private static boolean isOrnamentCodePoint(int cp) {
        return cp > 0xFFFF && ORNAMENTS.contains(new String(Character.toChars(cp)));
    }

    /** Signs of ancient scripts (Linear A/B, cuneiform, hieroglyphs) used only as decoration. */
    private static boolean isHistoricOrnament(int cp) {
        return (cp >= 0x10000 && cp <= 0x100FF) || (cp >= 0x10600 && cp <= 0x1077F)
                || (cp >= 0x12000 && cp <= 0x1254F) || (cp >= 0x13000 && cp <= 0x1345F);
    }

    // ---------------------------------------------------------------------------------------------
    // Character mapping
    // ---------------------------------------------------------------------------------------------

    private static String mapCharacters(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int marksOnBase = 0;
        boolean ornamentRemoved = false;
        int length = text.length();
        for (int i = 0; i < length; ) {
            int cp = text.codePointAt(i);
            int next = i + Character.charCount(cp);

            if (cp >= 0x0300 && cp <= 0x036F && !isOverlayMark(cp)) {
                // Real languages put at most two marks on one letter; more is "zalgo" decoration.
                if (++marksOnBase <= 2) {
                    out.appendCodePoint(cp);
                }
                i = next;
                continue;
            }
            if (!Character.isLetterOrDigit(cp) || !isCombining(cp)) {
                marksOnBase = 0;
            }

            if (isOverlayMark(cp)) {
                // dropped
            } else if (cp == 0x02DA && out.length() > 0 && Character.isDigit(out.charAt(out.length() - 1))) {
                out.append('°');                         // 25˚ is a degree sign
            } else if (isOrnament(cp) || isHistoricOrnament(cp)) {
                appendSpace(out);
                ornamentRemoved = true;
            } else if (isMathAlphanumeric(cp) || isLetterlikeLetter(cp) || (cp >= 0x1EE00 && cp <= 0x1EEFF)
                    || isFullWidthAlphanumeric(cp)) {
                out.append(Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFKC));
            } else if (isEnclosedAlphanumeric(cp) || (cp >= 0x1F110 && cp <= 0x1F149)) {
                out.append(stripEnclosure(Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFKC)));
            } else if ((cp >= 0x1F150 && cp <= 0x1F169) || (cp >= 0x1F170 && cp <= 0x1F189)) {
                // 🅰 🅱 🅾 🅿 alone are emoji (blood types); inside a word they are letters.
                if (isInEnclosedWord(text, i, next)) {
                    out.append((char) ('A' + (cp >= 0x1F170 ? cp - 0x1F170 : cp - 0x1F150)));
                } else {
                    out.appendCodePoint(cp);
                }
            } else if (SMALL_CAPS.indexOf(cp) >= 0) {
                out.append(SMALL_CAPS_PLAIN.charAt(SMALL_CAPS.indexOf(cp)));
            } else if (isModifierLetter(cp) && isModifierWord(text, i)) {
                out.append(Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFKC));
            } else if (cp == 0xFDFD) {
                out.append("بسم الله الرحمن الرحيم");
            } else if (cp == 0xFDFB) {
                out.append("جل جلاله");
            } else if (cp == 0xFDF0 || (cp >= 0xFDF2 && cp <= 0xFDF9)) {
                out.append(Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFKC));
            } else {
                out.appendCodePoint(cp);
            }
            i = next;
        }
        // Only text that lost ornaments is tidied; any other spacing is kept as written.
        return ornamentRemoved ? collapseSpaces(out) : out.toString();
    }

    private static boolean isCombining(int cp) {
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
                || type == Character.COMBINING_SPACING_MARK;
    }

    private static boolean isOrnament(int cp) {
        return cp <= 0xFFFF ? ORNAMENTS.indexOf(cp) >= 0 : isOrnamentCodePoint(cp);
    }

    /** "(a)" → "a", "1." → "1": the enclosure itself is not read. */
    private static String stripEnclosure(String plain) {
        StringBuilder sb = new StringBuilder(plain.length());
        for (int i = 0; i < plain.length(); i++) {
            char c = plain.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            }
        }
        return sb.length() > 0 ? sb.toString() : plain;
    }

    private static boolean isInEnclosedWord(String text, int start, int end) {
        return (start > 0 && isEnclosedSupplementLetter(text.codePointBefore(start)))
                || (end < text.length() && isEnclosedSupplementLetter(text.codePointAt(end)));
    }

    /** True when every letter of the word around {@code index} is a superscript/subscript letter. */
    private static boolean isModifierWord(String text, int index) {
        int start = index;
        while (start > 0) {
            int cp = text.codePointBefore(start);
            if (!isWordChar(cp)) {
                break;
            }
            start -= Character.charCount(cp);
        }
        int count = 0;
        for (int i = start; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (!isWordChar(cp)) {
                break;
            }
            if (!isModifierLetter(cp) && !(cp >= 0x2070 && cp <= 0x209F) && cp != 0xB9 && cp != 0xB2 && cp != 0xB3) {
                return false;
            }
            count++;
            i += Character.charCount(cp);
        }
        return count >= 2;
    }

    private static boolean isWordChar(int cp) {
        return Character.isLetterOrDigit(cp) || isModifierLetter(cp) || (cp >= 0x2070 && cp <= 0x209F)
                || cp == 0xB9 || cp == 0xB2 || cp == 0xB3;
    }

    private static void appendSpace(StringBuilder out) {
        if (out.length() > 0 && out.charAt(out.length() - 1) != ' ') {
            out.append(' ');
        }
    }

    private static String collapseSpaces(StringBuilder sb) {
        String s = sb.toString();
        int start = 0;
        int end = s.length();
        while (start < end && s.charAt(start) == ' ') {
            start++;
        }
        while (end > start && s.charAt(end - 1) == ' ') {
            end--;
        }
        return s.substring(start, end).replaceAll(" {2,}", " ");
    }

    // ---------------------------------------------------------------------------------------------
    // Upside-down text: "ʇxǝʇ uʍop ǝpısdn" → "upside down text"
    // ---------------------------------------------------------------------------------------------

    private static String unflipUpsideDownRuns(String text) {
        int flipCount = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (FLIP_ONLY.indexOf(c) >= 0 && c != 'ı' && c != 'ſ') {
                flipCount++;
            }
        }
        if (flipCount < 2) {
            return text;
        }
        String[] words = text.split(" ");
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < words.length) {
            int j = i;
            while (j < words.length && isUpsideDownWord(words[j])) {
                j++;
            }
            if (j > i) {
                StringBuilder run = new StringBuilder();
                for (int k = i; k < j; k++) {
                    if (k > i) {
                        run.append(' ');
                    }
                    run.append(words[k]);
                }
                appendWord(out, unflip(run.toString()));
                i = j;
            } else {
                appendWord(out, words[i]);
                i++;
            }
        }
        return out.toString();
    }

    private static void appendWord(StringBuilder out, String word) {
        if (out.length() > 0) {
            out.append(' ');
        }
        out.append(word);
    }

    /** A word written with upside-down letters: a flip-only letter and no letter of another script. */
    private static boolean isUpsideDownWord(String word) {
        int flipOnly = 0;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (c == 'ı' || c == 'ſ') {
                continue;                                 // Turkish dotless i and long s are real letters
            }
            if (FLIP_ONLY.indexOf(c) >= 0) {
                flipOnly++;
            } else if (Character.isLetter(c) && c >= 0x80) {
                return false;
            }
        }
        return flipOnly >= 1;
    }

    private static String unflip(String run) {
        StringBuilder sb = new StringBuilder(run.length());
        for (int i = run.length() - 1; i >= 0; i--) {
            char c = run.charAt(i);
            int flip = FLIP_ONLY.indexOf(c);
            if (flip >= 0) {
                sb.append(FLIP_PLAIN.charAt(flip));
            } else {
                switch (c) {
                    case 'q': sb.append('b'); break;
                    case 'b': sb.append('q'); break;
                    case 'p': sb.append('d'); break;
                    case 'd': sb.append('p'); break;
                    case 'n': sb.append('u'); break;
                    case 'u': sb.append('n'); break;
                    case '¿': sb.append('?'); break;
                    case '¡': sb.append('!'); break;
                    case '˙': sb.append('.'); break;
                    case '\'': sb.append(','); break;
                    default: sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------------------------------------
    // Cyrillic/Greek look-alikes inside Latin words: "Неllо" → "Hello"
    // ---------------------------------------------------------------------------------------------

    private static boolean containsMixedScriptWord(String text) {
        boolean latin = false;
        boolean lookalike = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                latin = true;
            } else if (LOOKALIKES.indexOf(c) >= 0) {
                lookalike = true;
            }
        }
        return latin && lookalike;
    }

    private static String fixMixedScriptWords(String text) {
        if (!containsMixedScriptWord(text)) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            int start = i;
            while (i < text.length() && Character.isLetter(text.charAt(i))) {
                i++;
            }
            if (i > start) {
                out.append(fixWord(text.substring(start, i)));
            } else {
                out.append(text.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    /** Maps look-alikes only in a word that mixes them with Latin letters and has no other foreign letter. */
    private static String fixWord(String word) {
        boolean latin = false;
        boolean lookalike = false;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                latin = true;
            } else if (LOOKALIKES.indexOf(c) >= 0) {
                lookalike = true;
            } else if (c >= 0x370) {
                return word;                              // a real Greek/Cyrillic (or other) letter
            }
        }
        if (!latin || !lookalike) {
            return word;
        }
        StringBuilder sb = new StringBuilder(word.length());
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            int k = LOOKALIKES.indexOf(c);
            sb.append(k >= 0 ? LOOKALIKES_LATIN.charAt(k) : c);
        }
        return sb.toString();
    }
}
