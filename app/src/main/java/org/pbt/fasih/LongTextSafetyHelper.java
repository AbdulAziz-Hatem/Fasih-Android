package org.pbt.fasih;

import android.util.Log;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public final class LongTextSafetyHelper {
    private static final String TAG = "Fasih.LongText";
    private static final int SOFT_MIN_CHARS = 300;
    private static final int TARGET_CHUNK_CHARS = 420;
    private static final int HARD_MAX_CHUNK_CHARS = 500;
    private static final int DIACRITIZE_DIRECT_LIMIT = 520;
    private static final int DIACRITIZE_WINDOW_MAX = 660;

    private static final Object LOCK = new Object();
    private static final Map<PausePunctuationHelper.ChunkPlan, String[]> PLAN_CONTEXT = new IdentityHashMap<>();
    private static final Map<String, String[]> CHUNK_CONTEXT = new IdentityHashMap<>();
    private static final ThreadLocal<String[]> ACTIVE_CONTEXT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IN_DIACRITIZE = new ThreadLocal<>();

    private static final String[] ARABIC_BREAK_PREFIXES = {
        " و", " ف", " ثم", " أو", " أم", " بل", " لكن", " أن", " إن",
        " لأن", " حيث", " كما", " بينما", " عندما", " التي", " الذي", " الذين"
    };

    private LongTextSafetyHelper() {
    }

    public static List<PausePunctuationHelper.ChunkPlan> splitOverlongChunks(List<PausePunctuationHelper.ChunkPlan> plans) {
        if (plans == null || plans.isEmpty()) {
            return plans;
        }
        boolean needsSplit = false;
        for (int i = 0; i < plans.size(); i++) {
            PausePunctuationHelper.ChunkPlan p = plans.get(i);
            if (p != null && p.text != null && p.text.length() > HARD_MAX_CHUNK_CHARS) {
                needsSplit = true;
                break;
            }
        }
        if (!needsSplit) {
            return plans;
        }

        List<PausePunctuationHelper.ChunkPlan> out = new ArrayList<>(plans.size() + 4);
        for (int i = 0; i < plans.size(); i++) {
            PausePunctuationHelper.ChunkPlan p = plans.get(i);
            if (p == null || p.text == null || p.text.length() <= HARD_MAX_CHUNK_CHARS) {
                out.add(p);
                continue;
            }
            List<String> slices = splitTextPreservingWords(p.text, SOFT_MIN_CHARS, TARGET_CHUNK_CHARS, HARD_MAX_CHUNK_CHARS);
            if (slices.size() <= 1) {
                out.add(p);
                continue;
            }
            for (int j = 0; j < slices.size(); j++) {
                String slice = slices.get(j);
                boolean isLast = (j == slices.size() - 1);
                int pauseMs = isLast ? p.pauseAfterMs : 0;
                boolean suppressSukun = isLast ? p.suppressPausalEnding : true;
                PausePunctuationHelper.ChunkPlan sub = new PausePunctuationHelper.ChunkPlan(
                        slice, pauseMs, suppressSukun, p.preferSecondaryEmoji);
                out.add(sub);

                String leftHalo = (j > 0) ? tailWords(slices.get(j - 1), 6, 65) : "";
                String rightHalo = (j + 1 < slices.size()) ? headWords(slices.get(j + 1), 5, 55) : "";
                if (!leftHalo.isEmpty() || !rightHalo.isEmpty()) {
                    synchronized (LOCK) {
                        if (PLAN_CONTEXT.size() > 512) {
                            PLAN_CONTEXT.clear();
                        }
                        PLAN_CONTEXT.put(sub, new String[]{slice, leftHalo, rightHalo});
                    }
                }
            }
        }
        return out;
    }

    public static void transferPlanContextToChunkString(PausePunctuationHelper.ChunkPlan plan, String chunkCopy) {
        if (plan == null || chunkCopy == null) {
            return;
        }
        synchronized (LOCK) {
            String[] ctx = PLAN_CONTEXT.remove(plan);
            if (ctx != null) {
                if (CHUNK_CONTEXT.size() > 512) {
                    CHUNK_CONTEXT.clear();
                }
                CHUNK_CONTEXT.put(chunkCopy, ctx);
            }
        }
    }

    public static void enterChunkContext(String chunk) {
        if (chunk == null) {
            return;
        }
        String[] ctx;
        synchronized (LOCK) {
            ctx = CHUNK_CONTEXT.get(chunk);
        }
        if (ctx != null) {
            ACTIVE_CONTEXT.set(ctx);
        } else {
            ACTIVE_CONTEXT.remove();
        }
    }

    public static void exitChunkContext() {
        ACTIVE_CONTEXT.remove();
    }

    public static String diacritizePreservingContext(ArabicDiacritizer diacritizer, String text) {
        if (diacritizer == null || text == null) {
            return text;
        }
        if (text.trim().isEmpty()) {
            return text;
        }
        if (Boolean.TRUE.equals(IN_DIACRITIZE.get())) {
            return diacritizer.diacritizeSingleWindow(text);
        }
        IN_DIACRITIZE.set(Boolean.TRUE);
        try {
            if (text.length() > DIACRITIZE_DIRECT_LIMIT) {
                return diacritizeLongSlidingWindow(diacritizer, text);
            }
            String[] neighbor = ACTIVE_CONTEXT.get();
            if (neighbor != null && neighbor.length == 3) {
                return diacritizeWithNeighborContext(diacritizer, text, neighbor[0], neighbor[1], neighbor[2]);
            }
            return diacritizer.diacritizeSingleWindow(text);
        } catch (Throwable t) {
            Log.w(TAG, "Context diacritization fallback", t);
            return text;
        } finally {
            IN_DIACRITIZE.set(Boolean.FALSE);
        }
    }

    public static void synthesizeSafely(
            RHVoiceService service,
            TTSEngine engine,
            TTSClient client,
            String text,
            SynthesisParameters params) {
        if (text == null || text.trim().isEmpty() || engine == null || client == null) {
            return;
        }
        try {
            BilingualHelper.synthesize(service, engine, client, text, params);
        } catch (Throwable t) {
            Log.e(TAG, "Chunk synthesis error, skipping broken chunk safely", t);
        }
    }

    private static String diacritizeWithNeighborContext(
            ArabicDiacritizer diacritizer,
            String text,
            String rawSubChunk,
            String rawLeftHalo,
            String rawRightHalo) {
        int leadEnd = 0;
        while (leadEnd < text.length() && Character.isWhitespace(text.charAt(leadEnd))) {
            leadEnd++;
        }
        int trailStart = text.length();
        while (trailStart > leadEnd && Character.isWhitespace(text.charAt(trailStart - 1))) {
            trailStart--;
        }
        if (leadEnd >= trailStart) {
            return text;
        }
        String leadWs = text.substring(0, leadEnd);
        String core = text.substring(leadEnd, trailStart);
        String trailWs = text.substring(trailStart);

        String normSub = stripDiacritics(rawSubChunk != null ? rawSubChunk : "").trim();
        String normCore = stripDiacritics(core).trim();
        String firstWord = firstToken(normCore);
        String lastWord = lastToken(normCore);

        String leftUse = "";
        if (rawLeftHalo != null && !rawLeftHalo.isEmpty() && !firstWord.isEmpty() && startsWithWord(normSub, firstWord)) {
            leftUse = sanitizeHalo(rawLeftHalo);
        }
        String rightUse = "";
        if (rawRightHalo != null && !rawRightHalo.isEmpty() && !lastWord.isEmpty() && endsWithWord(normSub, lastWord)) {
            rightUse = sanitizeHalo(rawRightHalo);
        }

        if (leftUse.isEmpty() && rightUse.isEmpty()) {
            return diacritizer.diacritizeSingleWindow(text);
        }
        if (leftUse.length() + core.length() + rightUse.length() + 2 > DIACRITIZE_WINDOW_MAX) {
            if (leftUse.length() > 45) {
                leftUse = tailWords(leftUse, 4, 40);
            }
            if (rightUse.length() > 40) {
                rightUse = headWords(rightUse, 3, 35);
            }
            if (leftUse.length() + core.length() + rightUse.length() + 2 > DIACRITIZE_WINDOW_MAX) {
                return diacritizer.diacritizeSingleWindow(text);
            }
        }

        String prefix = leftUse.isEmpty() ? "" : (leftUse + " ");
        String suffix = rightUse.isEmpty() ? "" : (" " + rightUse);
        String window = prefix + core + suffix;
        String out = diacritizer.diacritizeSingleWindow(window);
        String extracted = extractMiddleAligned(out, prefix, core);
        if (extracted != null) {
            return leadWs + extracted + trailWs;
        }
        return diacritizer.diacritizeSingleWindow(text);
    }

    private static String diacritizeLongSlidingWindow(ArabicDiacritizer diacritizer, String text) {
        List<int[]> spans = splitSpansPreservingWords(text, 260, 380, 420);
        if (spans.size() <= 1) {
            return diacritizer.diacritizeSingleWindow(text);
        }
        StringBuilder sb = new StringBuilder(text.length() + 128);
        int cursor = 0;
        for (int i = 0; i < spans.size(); i++) {
            int[] sp = spans.get(i);
            int s = sp[0];
            int e = sp[1];
            if (s > cursor) {
                sb.append(text, cursor, s);
            }
            String core = text.substring(s, e);
            String leftUse = (i > 0) ? sanitizeHalo(tailWords(text.substring(spans.get(i - 1)[0], spans.get(i - 1)[1]), 6, 65)) : "";
            String rightUse = (i + 1 < spans.size()) ? sanitizeHalo(headWords(text.substring(spans.get(i + 1)[0], spans.get(i + 1)[1]), 5, 55)) : "";
            if (leftUse.length() + core.length() + rightUse.length() + 2 > DIACRITIZE_WINDOW_MAX) {
                leftUse = "";
                rightUse = "";
            }
            String prefix = leftUse.isEmpty() ? "" : (leftUse + " ");
            String suffix = rightUse.isEmpty() ? "" : (" " + rightUse);
            String window = prefix + core + suffix;
            String out = diacritizer.diacritizeSingleWindow(window);
            String extracted = extractMiddleAligned(out, prefix, core);
            if (extracted == null) {
                extracted = diacritizer.diacritizeSingleWindow(core);
            }
            sb.append(extracted);
            cursor = e;
        }
        if (cursor < text.length()) {
            sb.append(text, cursor, text.length());
        }
        return sb.toString();
    }

    static String extractMiddleAligned(String fullOut, String prefix, String core) {
        if (fullOut == null || core == null || core.isEmpty()) {
            return null;
        }
        String prefixBase = stripDiacritics(prefix != null ? prefix : "");
        String coreBase = stripDiacritics(core);
        if (coreBase.isEmpty()) {
            return core;
        }

        int totalLen = fullOut.length();
        int[] baseCharIndices = new int[totalLen];
        char[] baseChars = new char[totalLen];
        int baseCount = 0;
        for (int i = 0; i < totalLen; i++) {
            char c = fullOut.charAt(i);
            if (!isArabicDiacriticMark(c)) {
                baseCharIndices[baseCount] = i;
                baseChars[baseCount] = c;
                baseCount++;
            }
        }

        int startBase = prefixBase.length();
        int endBase = startBase + coreBase.length();
        if (endBase > baseCount) {
            return null;
        }
        for (int k = 0; k < coreBase.length(); k++) {
            if (!charsEquivalent(baseChars[startBase + k], coreBase.charAt(k))) {
                return null;
            }
        }
        int outStart = baseCharIndices[startBase];
        int outEnd = (endBase < baseCount) ? baseCharIndices[endBase] : totalLen;
        if (outStart < 0 || outEnd < outStart || outEnd > totalLen) {
            return null;
        }
        return fullOut.substring(outStart, outEnd);
    }

    private static boolean charsEquivalent(char a, char b) {
        if (a == b || Character.toLowerCase(a) == Character.toLowerCase(b)) {
            return true;
        }
        if (isAlifVariant(a) && isAlifVariant(b)) {
            return true;
        }
        return Character.isWhitespace(a) && Character.isWhitespace(b);
    }

    private static boolean isAlifVariant(char c) {
        return c == '\u0627' || c == '\u0623' || c == '\u0625' || c == '\u0622' || c == '\u0671';
    }

    public static List<String> splitTextPreservingWords(String text, int minLen, int targetLen, int maxLen) {
        List<int[]> spans = splitSpansPreservingWords(text, minLen, targetLen, maxLen);
        List<String> out = new ArrayList<>(spans.size());
        for (int i = 0; i < spans.size(); i++) {
            int[] sp = spans.get(i);
            String s = text.substring(sp[0], sp[1]).trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    private static List<int[]> splitSpansPreservingWords(String text, int minLen, int targetLen, int maxLen) {
        List<int[]> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        int len = text.length();
        int pos = 0;
        while (pos < len) {
            while (pos < len && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
            if (pos >= len) {
                break;
            }
            if (len - pos <= maxLen) {
                int end = len;
                while (end > pos && Character.isWhitespace(text.charAt(end - 1))) {
                    end--;
                }
                if (end > pos) {
                    out.add(new int[]{pos, end});
                }
                break;
            }
            int limit = Math.min(len, pos + maxLen);
            int minCut = Math.min(limit, pos + minLen);
            int targetCut = Math.min(limit, pos + targetLen);
            int cut = findBestBoundary(text, pos, minCut, targetCut, limit);
            int end = cut;
            while (end > pos && Character.isWhitespace(text.charAt(end - 1))) {
                end--;
            }
            if (end > pos) {
                out.add(new int[]{pos, end});
            }
            pos = cut;
        }
        return out;
    }

    private static int findBestBoundary(String text, int start, int minCut, int targetCut, int limit) {
        int bestPref = -1;
        int bestDist = Integer.MAX_VALUE;
        for (int idx = minCut; idx <= limit - 2; idx++) {
            if (!Character.isWhitespace(text.charAt(idx))) {
                continue;
            }
            for (String pfx : ARABIC_BREAK_PREFIXES) {
                if (text.regionMatches(idx, pfx, 0, pfx.length())) {
                    int d = Math.abs(idx - targetCut);
                    if (d < bestDist) {
                        bestDist = d;
                        bestPref = idx;
                    }
                }
            }
        }
        if (bestPref > start) {
            return bestPref;
        }
        for (int idx = targetCut; idx >= minCut; idx--) {
            if (Character.isWhitespace(text.charAt(idx))) {
                return idx;
            }
        }
        for (int idx = targetCut + 1; idx < limit; idx++) {
            if (Character.isWhitespace(text.charAt(idx))) {
                return idx;
            }
        }
        for (int idx = minCut - 1; idx > start; idx--) {
            if (Character.isWhitespace(text.charAt(idx))) {
                return idx;
            }
        }
        return targetCut;
    }

    private static String sanitizeHalo(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        boolean prevSpace = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (isArabicDiacriticMark(c) || c == '\u0640') {
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (!prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else if (Character.isLetterOrDigit(c)) {
                sb.append(c);
                prevSpace = false;
            }
        }
        return sb.toString().trim();
    }

    private static String tailWords(String s, int maxWords, int maxChars) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        if (t.isEmpty()) {
            return "";
        }
        int len = t.length();
        int words = 0;
        int i = len - 1;
        boolean inWord = false;
        while (i >= 0) {
            boolean ws = Character.isWhitespace(t.charAt(i));
            if (!ws) {
                inWord = true;
            } else if (inWord) {
                words++;
                inWord = false;
                if (words >= maxWords || (len - i) >= maxChars) {
                    return t.substring(i + 1).trim();
                }
            }
            i--;
        }
        if (len > maxChars) {
            int cut = t.indexOf(' ', len - maxChars);
            if (cut > 0) {
                return t.substring(cut + 1).trim();
            }
            return t.substring(len - maxChars).trim();
        }
        return t;
    }

    private static String headWords(String s, int maxWords, int maxChars) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        if (t.isEmpty()) {
            return "";
        }
        int len = t.length();
        int words = 0;
        int i = 0;
        boolean inWord = false;
        while (i < len) {
            boolean ws = Character.isWhitespace(t.charAt(i));
            if (!ws) {
                inWord = true;
            } else if (inWord) {
                words++;
                inWord = false;
                if (words >= maxWords || i >= maxChars) {
                    return t.substring(0, i).trim();
                }
            }
            i++;
        }
        if (len > maxChars) {
            int cut = t.lastIndexOf(' ', maxChars);
            if (cut > 0) {
                return t.substring(0, cut).trim();
            }
            return t.substring(0, maxChars).trim();
        }
        return t;
    }

    private static String stripDiacritics(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!isArabicDiacriticMark(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isArabicDiacriticMark(char c) {
        return (c >= '\u064B' && c <= '\u065F') || c == '\u0670' || (c >= '\u0610' && c <= '\u061A');
    }

    private static String firstToken(String s) {
        if (s == null) {
            return "";
        }
        int i = 0;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        int j = i;
        while (j < s.length() && !Character.isWhitespace(s.charAt(j))) {
            j++;
        }
        return s.substring(i, j);
    }

    private static String lastToken(String s) {
        if (s == null) {
            return "";
        }
        int j = s.length();
        while (j > 0 && Character.isWhitespace(s.charAt(j - 1))) {
            j--;
        }
        int i = j;
        while (i > 0 && !Character.isWhitespace(s.charAt(i - 1))) {
            i--;
        }
        return s.substring(i, j);
    }

    private static boolean startsWithWord(String hay, String word) {
        return hay.equals(word) || hay.startsWith(word + " ");
    }

    private static boolean endsWithWord(String hay, String word) {
        return hay.equals(word) || hay.endsWith(" " + word);
    }
}
