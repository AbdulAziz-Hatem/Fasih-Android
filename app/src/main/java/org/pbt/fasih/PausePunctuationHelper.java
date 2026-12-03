package org.pbt.fasih;

import android.content.Context;
import android.preference.PreferenceManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits text into speakable chunks at punctuation and line breaks and plans
 * the pause after each chunk, so long text is read with natural phrasing
 * instead of one breath.
 *
 * <p>{@link #prepareAndRegister} stores the pauses per player in a session;
 * chunks that must not get a pausal ending, or whose emoji should go to the
 * secondary voice, are remembered by string identity.</p>
 */
public final class PausePunctuationHelper {
    public static final int PAUSE_COMMA_MS = 200;
    public static final int PAUSE_DASH_MS = 150;
    public static final int PAUSE_EMOJI_MS = 130;
    public static final int PAUSE_LIST_ITEM_MS = 160;
    public static final int PAUSE_MEDIUM_MS = 300;
    public static final int PAUSE_NEWLINE_MS = 500;
    public static final int PAUSE_PARAGRAPH_MS = 720;
    public static final int PAUSE_SENTENCE_MS = 430;

    /** Longest stretch searched for the closing bracket or quote. */
    private static final int MAX_BRACKET_SCAN = 280;
    /** How far around an emoji to look for Latin-only context. */
    private static final int CONTEXT_SCAN = 40;
    private static final int MAX_TRACKED_CHUNKS = 512;

    /** URLs and e-mail addresses are never split. */
    private static final Pattern PAT_PROTECTED = Pattern.compile(
            "(?:https?://|ftp://|www\\.)[^\\s<>()\\[\\]{}\"«»]+"
                    + "|[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");

    private static final Object LOCK = new Object();
    private static final Map<Object, PauseSession> SESSIONS = new WeakHashMap<>();
    /** Chunks that must keep their final vowel (identity keys). */
    private static final Map<String, Boolean> NO_SUKUN_CHUNKS = new IdentityHashMap<>();
    /** Chunks whose emoji are read by the secondary voice (identity keys). */
    private static final Map<String, Boolean> PREFER_SECONDARY_EMOJI = new IdentityHashMap<>();
    private static final ThreadLocal<Integer> SUPPRESS_SUKUN_DEPTH = new ThreadLocal<Integer>() {
        @Override
        protected Integer initialValue() {
            return 0;
        }
    };

    public static final class ChunkPlan {
        public final String text;
        public int pauseAfterMs;
        public final boolean suppressPausalEnding;
        public final boolean preferSecondaryEmoji;

        public ChunkPlan(String text, int pauseAfterMs, boolean suppressPausalEnding, boolean preferSecondaryEmoji) {
            this.text = text;
            this.pauseAfterMs = pauseAfterMs;
            this.suppressPausalEnding = suppressPausalEnding;
            this.preferSecondaryEmoji = preferSecondaryEmoji;
        }
    }

    private static final class PauseSession {
        final int[] pausesMs;

        PauseSession(int[] pausesMs) {
            this.pausesMs = pausesMs;
        }
    }

    private PausePunctuationHelper() {
    }

    // ---------------------------------------------------------------------
    // Sessions
    // ---------------------------------------------------------------------

    /**
     * Plans the chunks of {@code text}, registers their pauses for
     * {@code player} and returns the chunk strings in reading order.
     */
    public static ArrayList<String> prepareAndRegister(Object player, String text, Context context) {
        boolean readEmojis = true;
        if (context != null) {
            EmojiPipelineHelper.setAppContext(context);
            try {
                readEmojis = PreferenceManager.getDefaultSharedPreferences(context).getBoolean("read_emojis", true);
            } catch (Throwable t) {
                readEmojis = true;
            }
        }
        double rate = BilingualHelper.lastRequestRate;
        List<ChunkPlan> plans = LongTextSafetyHelper.splitOverlongChunks(planSegments(text, readEmojis));
        ArrayList<String> chunks = new ArrayList<>(plans.size());
        int[] pauses = new int[plans.size()];
        synchronized (LOCK) {
            if (NO_SUKUN_CHUNKS.size() > MAX_TRACKED_CHUNKS) {
                NO_SUKUN_CHUNKS.clear();
            }
            if (PREFER_SECONDARY_EMOJI.size() > MAX_TRACKED_CHUNKS) {
                PREFER_SECONDARY_EMOJI.clear();
            }
            for (int i = 0; i < plans.size(); i++) {
                ChunkPlan plan = plans.get(i);
                // A fresh String instance: the maps below are keyed by identity.
                String chunk = new String(plan.text);
                chunks.add(chunk);
                LongTextSafetyHelper.transferPlanContextToChunkString(plan, chunk);
                pauses[i] = scalePauseMs(plan.pauseAfterMs, rate);
                if (plan.suppressPausalEnding) {
                    NO_SUKUN_CHUNKS.put(chunk, Boolean.TRUE);
                }
                if (plan.preferSecondaryEmoji) {
                    PREFER_SECONDARY_EMOJI.put(chunk, Boolean.TRUE);
                }
            }
            if (player != null) {
                SESSIONS.put(player, new PauseSession(pauses));
            }
        }
        return chunks;
    }

    public static int getPauseAfterChunk(Object player, int index) {
        if (player == null || index < 0) {
            return 0;
        }
        synchronized (LOCK) {
            PauseSession session = SESSIONS.get(player);
            if (session == null || index >= session.pausesMs.length) {
                return 0;
            }
            return session.pausesMs[index];
        }
    }

    public static void clearSession(Object player) {
        if (player == null) {
            return;
        }
        synchronized (LOCK) {
            SESSIONS.remove(player);
        }
    }

    /**
     * Pauses shrink at faster speech rates (rate^0.72) and grow a little at
     * slower ones (at most ×1.3), within 45/60 ms and 1.2 s.
     */
    public static int scalePauseMs(int pauseMs, double rate) {
        if (pauseMs <= 0) {
            return 0;
        }
        if (Double.isNaN(rate) || Double.isInfinite(rate) || rate <= 0.0) {
            rate = 1.0;
        }
        double scaled;
        if (rate >= 1.0) {
            scaled = pauseMs / Math.pow(rate, 0.72);
        } else {
            scaled = pauseMs * Math.min(1.3, 1.0 / Math.pow(Math.max(0.5, rate), 0.45));
        }
        int rounded = (int) Math.round(scaled);
        int floor = pauseMs <= PAUSE_EMOJI_MS ? 45 : 60;
        return Math.max(floor, Math.min(1200, rounded));
    }

    public static boolean shouldPreferSecondaryEmoji(String chunk) {
        if (chunk == null) {
            return false;
        }
        synchronized (LOCK) {
            return Boolean.TRUE.equals(PREFER_SECONDARY_EMOJI.get(chunk));
        }
    }

    // ---------------------------------------------------------------------
    // Pausal-ending suppression while a chunk is processed
    // ---------------------------------------------------------------------

    public static void enterChunk(String chunk) {
        if (chunk == null) {
            return;
        }
        boolean suppress;
        synchronized (LOCK) {
            suppress = NO_SUKUN_CHUNKS.remove(chunk) != null;
        }
        if (suppress) {
            SUPPRESS_SUKUN_DEPTH.set(SUPPRESS_SUKUN_DEPTH.get() + 1);
        }
    }

    /**
     * Marks the start of processing {@code chunk}.
     *
     * @return the value to pass to {@link #exitChunk(boolean)}
     */
    public static boolean enterChunkTracked(String chunk) {
        boolean suppress = false;
        if (chunk != null) {
            LongTextSafetyHelper.enterChunkContext(chunk);
            synchronized (LOCK) {
                if (NO_SUKUN_CHUNKS.remove(chunk) != null) {
                    suppress = true;
                }
            }
        }
        if (suppress) {
            SUPPRESS_SUKUN_DEPTH.set(SUPPRESS_SUKUN_DEPTH.get() + 1);
        }
        return suppress;
    }

    public static void exitChunk(boolean suppressed) {
        LongTextSafetyHelper.exitChunkContext();
        if (!suppressed) {
            return;
        }
        int depth = SUPPRESS_SUKUN_DEPTH.get();
        SUPPRESS_SUKUN_DEPTH.set(depth <= 1 ? 0 : depth - 1);
    }

    public static boolean isSuppressSukunActive() {
        Integer depth = SUPPRESS_SUKUN_DEPTH.get();
        return depth != null && depth > 0;
    }

    // ---------------------------------------------------------------------
    // Planning
    // ---------------------------------------------------------------------

    public static String[] splitSentencesSafely(String text) {
        if (text == null || text.isEmpty()) {
            return new String[0];
        }
        List<ChunkPlan> plans = planSegments(text, true);
        String[] sentences = new String[plans.size()];
        for (int i = 0; i < plans.size(); i++) {
            sentences[i] = plans.get(i).text;
        }
        return sentences;
    }

    public static List<ChunkPlan> planSegments(String text, boolean splitEmoji) {
        if (text == null) {
            return Collections.emptyList();
        }
        String s = KeyboardDiacriticHelper.expandStandaloneMarksInContext(
                text.replace("\r\n", "\n").replace('\r', '\n'));
        if (s.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<int[]> protectedSpans = findProtectedSpans(s);
        List<ChunkPlan> plans = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        int len = s.length();
        boolean inQuote = false;
        int i = 0;
        while (i < len) {
            int protectedEnd = findProtectedSpanEnd(protectedSpans, i);
            if (protectedEnd > i) {
                buf.append(s, i, protectedEnd);
                i = protectedEnd;
                continue;
            }
            char c = s.charAt(i);

            // Line break.
            if (c == '\n') {
                int[] cluster = consumeBoundaryCluster(s, i, PAUSE_NEWLINE_MS, true);
                flushBuffer(plans, buf, cluster[1], false, false);
                i = cluster[0];
                continue;
            }

            // Divider line (-----, *****, ...).
            int dividerEnd = checkDividerRunEnd(s, i, len);
            if (dividerEnd > i) {
                int pause = (i > 0 && s.charAt(i - 1) == '\n') ? PAUSE_PARAGRAPH_MS : PAUSE_MEDIUM_MS;
                int[] cluster = consumeBoundaryCluster(s, dividerEnd, pause, true);
                flushBuffer(plans, buf, cluster[1], false, false);
                i = cluster[0];
                continue;
            }

            // Emoji run: becomes its own chunk.
            if (splitEmoji) {
                int emojiEnd = EmojiPipelineHelper.findEmojiRunEnd(s, i);
                if (emojiEnd > i) {
                    if (isSpeakableChunk(buf.toString())) {
                        flushBuffer(plans, buf, PAUSE_EMOJI_MS, true, false);
                    } else {
                        buf.setLength(0);
                    }
                    String emoji = s.substring(i, emojiEnd);
                    boolean latinContext = hasLatinOnlyContext(s, i, emojiEnd);
                    int j = emojiEnd;
                    while (j < len && isHorizontalSpace(s.charAt(j))) {
                        j++;
                    }
                    int pause;
                    if (j < len) {
                        pause = PAUSE_EMOJI_MS;
                        i = j;
                        int[] cluster = consumeBoundaryCluster(s, j, 0, true);
                        if (cluster[0] > j && cluster[1] > 0) {
                            pause = Math.max(PAUSE_EMOJI_MS, cluster[1]);
                            i = cluster[0];
                        }
                    } else {
                        i = len;
                        pause = 0;
                    }
                    plans.add(new ChunkPlan(emoji, pause, false, latinContext));
                    continue;
                }
            }

            // Ellipsis.
            int ellipsisEnd = checkEllipsisEnd(s, i, len);
            if (ellipsisEnd > i) {
                int[] cluster = consumeBoundaryCluster(s, ellipsisEnd, PAUSE_MEDIUM_MS, true);
                flushBuffer(plans, buf, cluster[1], false, false);
                i = cluster[0];
                continue;
            }

            // Sentence end: . ! ? ؟ ۔
            if (c == '.' || c == '!' || c == '?' || c == '؟' || c == '۔') {
                char prev = i > 0 ? s.charAt(i - 1) : 0;
                int next = i + 1;
                char after = next < len ? s.charAt(next) : 0;
                boolean decimalPoint = c == '.' && isAnyDigit(prev) && isAnyDigit(after);
                boolean latinAbbrev = c == '.' && isAsciiLetter(prev) && isAsciiLetter(after);
                // A dot between Arabic letters right after a one-letter word (e.g. "د.محمد").
                boolean arabicAbbrev = c == '.' && i >= 1 && isArabicLetter(prev) && isArabicLetter(after)
                        && (i == 1 || !isArabicLetter(s.charAt(i - 2)));
                if (decimalPoint || latinAbbrev || arabicAbbrev) {
                    buf.append(c);
                    i = next;
                    continue;
                }
                boolean listItem = c == '.' && isAnyDigit(prev) && !isAnyDigit(after) && isOnlyDigits(buf.toString());
                buf.append(c == '۔' ? '.' : c);
                int[] cluster = consumeBoundaryCluster(s, next, listItem ? PAUSE_LIST_ITEM_MS : PAUSE_SENTENCE_MS, true);
                flushBuffer(plans, buf, cluster[1], false, false);
                i = cluster[0];
                continue;
            }

            // Semicolon / colon (but not a time like 10:30).
            if (c == '؛' || c == ';' || c == ':') {
                char prev = i > 0 ? s.charAt(i - 1) : 0;
                i++;
                char after = i < len ? s.charAt(i) : 0;
                buf.append(c);
                if (c != ':' || !isAnyDigit(prev) || !isAnyDigit(after)) {
                    int[] cluster = consumeBoundaryCluster(s, i, PAUSE_MEDIUM_MS, true);
                    flushBuffer(plans, buf, cluster[1], false, false);
                    i = cluster[0];
                }
                continue;
            }

            // Comma (but not a thousands separator like 1,000).
            if (c == '،' || c == ',') {
                char prev = i > 0 ? s.charAt(i - 1) : 0;
                i++;
                char after = i < len ? s.charAt(i) : 0;
                buf.append(c);
                if (!isAnyDigit(prev) || !isAnyDigit(after)) {
                    int[] cluster = consumeBoundaryCluster(s, i, PAUSE_COMMA_MS, true);
                    flushBuffer(plans, buf, cluster[1], false, false);
                    i = cluster[0];
                }
                continue;
            }

            // Dashes: — always pauses, – and - only when they are not a numeric range.
            if (c == '—' || c == '–' || c == '-') {
                char prev = i > 0 ? s.charAt(i - 1) : ' ';
                int next = i + 1;
                char after = next < len ? s.charAt(next) : ' ';
                boolean numericRange = isAnyDigit(prev) && isAnyDigit(after);
                if (!numericRange && c == '-') {
                    int left = i - 1;
                    while (left >= 0 && isHorizontalSpace(s.charAt(left))) {
                        left--;
                    }
                    int right = next;
                    while (right < len && isHorizontalSpace(s.charAt(right))) {
                        right++;
                    }
                    if (left >= 0 && right < len && isAnyDigit(s.charAt(left)) && isAnyDigit(s.charAt(right))) {
                        numericRange = true;
                    }
                }
                boolean pauses = c == '—'
                        || (c == '–' && !numericRange)
                        || (c == '-' && !numericRange
                            && (Character.isWhitespace(prev) || prev == 0)
                            && (Character.isWhitespace(after) || after == 0));
                if (pauses) {
                    int[] cluster = consumeBoundaryCluster(s, next, PAUSE_DASH_MS, true);
                    if (isSpeakableChunk(buf.toString())) {
                        flushBuffer(plans, buf, cluster[1], false, false);
                    } else {
                        buf.setLength(0);
                    }
                    i = cluster[0];
                    continue;
                }
            }

            // Opening quote or bracket.
            if (isOpenQuoteOrBracket(c, s, i, inQuote)) {
                int close = findClosingBracketOrQuote(s, i, c);
                if (shouldSplitBracket(s, i, c, close, splitEmoji)) {
                    if (c == '"') {
                        inQuote = true;
                    }
                    if (isSpeakableChunk(buf.toString())) {
                        flushBuffer(plans, buf, PAUSE_EMOJI_MS, true, false);
                    } else {
                        buf.setLength(0);
                    }
                    i++;
                    while (i < len && isHorizontalSpace(s.charAt(i))) {
                        i++;
                    }
                } else if (close > i) {
                    // Short bracketed text: read it inline without the brackets.
                    String inner = s.substring(i + 1, close).trim();
                    if (!inner.isEmpty()) {
                        if (buf.length() > 0 && !Character.isWhitespace(buf.charAt(buf.length() - 1))) {
                            buf.append(' ');
                        }
                        buf.append(inner);
                    }
                    i = close + 1;
                } else {
                    i++;
                }
                continue;
            }

            // Closing quote or bracket.
            if (isClosingBracketOrQuote(c, inQuote)) {
                if (c == '"') {
                    inQuote = false;
                }
                int j = i + 1;
                while (j < len && isHorizontalSpace(s.charAt(j))) {
                    j++;
                }
                char mark = findFirstSentenceMarkInCluster(s, j);
                if (mark != 0) {
                    buf.append(mark);
                }
                if (j < len && s.charAt(j) == '\n') {
                    int[] cluster = consumeBoundaryCluster(s, j, PAUSE_NEWLINE_MS, true);
                    flushBuffer(plans, buf, cluster[1], false, false);
                    i = cluster[0];
                } else {
                    int[] cluster = consumeBoundaryCluster(s, j, PAUSE_EMOJI_MS, true);
                    if (cluster[0] < len && isSpeakableChunk(buf.toString())) {
                        flushBuffer(plans, buf, cluster[1], false, false);
                        i = cluster[0];
                    } else if (cluster[0] >= len) {
                        i = len;
                    } else {
                        i = cluster[0];
                    }
                }
                continue;
            }

            buf.append(c);
            i++;
        }
        if (buf.length() > 0) {
            flushBuffer(plans, buf, 0, false, false);
        }

        // Drop chunks with nothing to say, keeping the longest pause they carried.
        List<ChunkPlan> result = new ArrayList<>(plans.size());
        for (int k = 0; k < plans.size(); k++) {
            ChunkPlan plan = plans.get(k);
            if (isSpeakableChunk(plan.text)) {
                result.add(plan);
            } else if (!result.isEmpty() && plan.pauseAfterMs > 0) {
                ChunkPlan last = result.get(result.size() - 1);
                if (plan.pauseAfterMs > last.pauseAfterMs) {
                    last.pauseAfterMs = plan.pauseAfterMs;
                }
            }
        }
        if (!result.isEmpty()) {
            result.get(result.size() - 1).pauseAfterMs = 0;
        }
        return result;
    }

    /**
     * Skips the run of spaces, line breaks and punctuation that follows a
     * boundary and returns {@code {end, pauseMs}}: the index after the run and
     * the longest pause any mark in it asks for.
     */
    private static int[] consumeBoundaryCluster(String text, int start, int pauseMs, boolean allowNewlines) {
        int len = text.length();
        int pos = start;
        int pause = pauseMs;
        int newlines = 0;
        while (pos < len) {
            char c = text.charAt(pos);
            if (isHorizontalSpace(c)) {
                pos++;
                continue;
            }
            if (c == '\n') {
                if (!allowNewlines) {
                    break;
                }
                newlines++;
                pause = Math.max(pause, newlines < 2 ? PAUSE_NEWLINE_MS : PAUSE_PARAGRAPH_MS);
                pos++;
                continue;
            }
            int dividerEnd = checkDividerRunEnd(text, pos, len);
            if (dividerEnd > pos) {
                pause = Math.max(pause, newlines > 0 ? PAUSE_PARAGRAPH_MS : PAUSE_MEDIUM_MS);
                pos = dividerEnd;
                continue;
            }
            int ellipsisEnd = checkEllipsisEnd(text, pos, len);
            if (ellipsisEnd > pos) {
                pause = Math.max(pause, PAUSE_MEDIUM_MS);
                pos = ellipsisEnd;
                continue;
            }
            if (c == '.' || c == '!' || c == '?' || c == '؟' || c == '۔') {
                pause = Math.max(pause, PAUSE_SENTENCE_MS);
            } else if (c == '؛' || c == ';' || c == ':') {
                pause = Math.max(pause, PAUSE_MEDIUM_MS);
            } else if (c == '،' || c == ',') {
                pause = Math.max(pause, PAUSE_COMMA_MS);
            } else if (c == '—' || c == '–' || c == ')' || c == ']' || c == '}'
                    || c == '»' || c == '”') {
                pause = Math.max(pause, PAUSE_EMOJI_MS);
            } else if (c == '-') {
                // A hyphen only belongs to the cluster when a space or the end follows it.
                int next = pos + 1;
                if (next < len && !Character.isWhitespace(text.charAt(next))) {
                    break;
                }
                pause = Math.max(pause, PAUSE_DASH_MS);
                pos = next;
                continue;
            } else {
                break;
            }
            pos++;
        }
        return new int[]{pos, pause};
    }

    private static void flushBuffer(List<ChunkPlan> plans, StringBuilder buf, int pauseMs,
                                    boolean suppressPausalEnding, boolean preferSecondaryEmoji) {
        String text = buf.toString().trim();
        buf.setLength(0);
        if (!text.isEmpty()) {
            plans.add(new ChunkPlan(text, pauseMs, suppressPausalEnding, preferSecondaryEmoji));
        }
    }

    private static boolean isSpeakableChunk(String text) {
        if (text == null) {
            return false;
        }
        String trimmed = text.trim();
        return !trimmed.isEmpty() && !EmojiPipelineHelper.isPunctuationOnly(trimmed);
    }

    /** URL and e-mail spans, without trailing punctuation. */
    private static List<int[]> findProtectedSpans(String text) {
        List<int[]> spans = new ArrayList<>();
        Matcher matcher = PAT_PROTECTED.matcher(text);
        while (matcher.find()) {
            int start = matcher.start();
            int end = matcher.end();
            while (end > start && isTrailingPunctuation(text.charAt(end - 1))) {
                end--;
            }
            if (end > start) {
                spans.add(new int[]{start, end});
            }
        }
        return spans;
    }

    private static boolean isTrailingPunctuation(char c) {
        switch (c) {
            case '.': case ',': case '،': case ';': case '؛': case ':':
            case '!': case '?': case '؟': case '…':
            case ')': case ']': case '}': case '"': case '«': case '»':
                return true;
            default:
                return false;
        }
    }

    private static int findProtectedSpanEnd(List<int[]> spans, int pos) {
        for (int i = 0; i < spans.size(); i++) {
            int[] span = spans.get(i);
            if (pos >= span[0] && pos < span[1]) {
                return span[1];
            }
        }
        return -1;
    }

    /**
     * A divider line: four or more dots, three or more slashes, or three or
     * more of the same character from - = * # _ \ &lt; &gt;.
     *
     * @return the end of the run, or -1
     */
    private static int checkDividerRunEnd(String text, int pos, int len) {
        char c = text.charAt(pos);
        int minRun;
        if (c == '.') {
            minRun = 4;
        } else if (c == '/' || isDividerChar(c)) {
            minRun = 3;
        } else {
            return -1;
        }
        int end = pos;
        while (end < len && text.charAt(end) == c) {
            end++;
        }
        return end - pos >= minRun ? end : -1;
    }

    private static boolean isDividerChar(char c) {
        return c == '-' || c == '=' || c == '*' || c == '#' || c == '_' || c == '\\' || c == '<' || c == '>';
    }

    /**
     * "…" (with any dots or further "…" after it) or exactly three dots.
     *
     * @return the end of the ellipsis, or -1
     */
    private static int checkEllipsisEnd(String text, int pos, int len) {
        char c = text.charAt(pos);
        if (c == '…') {
            int end = pos + 1;
            while (end < len && (text.charAt(end) == '…' || text.charAt(end) == '.')) {
                end++;
            }
            return end;
        }
        if (c == '.') {
            int end = pos;
            while (end < len && text.charAt(end) == '.') {
                end++;
            }
            if (end - pos == 3) {
                return end;
            }
        }
        return -1;
    }

    /** The first sentence mark in the cluster at {@code pos} (ignoring spaces), or 0. */
    private static char findFirstSentenceMarkInCluster(String text, int pos) {
        int len = text.length();
        while (pos < len) {
            char c = text.charAt(pos);
            if (isHorizontalSpace(c)) {
                pos++;
                continue;
            }
            switch (c) {
                case '.': case '!': case '?': case '؟':
                case '،': case ',': case '؛': case ';': case ':':
                    return c;
                case '۔':
                    return '.';
                default:
                    return 0;
            }
        }
        return 0;
    }

    private static boolean isOpenQuoteOrBracket(char c, String text, int pos, boolean inQuote) {
        if (c == '(' || c == '[' || c == '{' || c == '«' || c == '“') {
            return true;
        }
        if (c != '"' || inQuote) {
            return false;
        }
        // A straight quote opens only after a space or an opening punctuation mark.
        char prev = pos > 0 ? text.charAt(pos - 1) : ' ';
        return Character.isWhitespace(prev) || prev == '(' || prev == '[' || prev == ':' || prev == '،' || prev == ',';
    }

    private static boolean isClosingBracketOrQuote(char c, boolean inQuote) {
        if (c == ')' || c == ']' || c == '}' || c == '»' || c == '”') {
            return true;
        }
        return c == '"' && inQuote;
    }

    private static char matchingCloser(char open) {
        switch (open) {
            case '"':
                return '"';
            case '(':
                return ')';
            case '[':
                return ']';
            case '{':
                return '}';
            case '«':
                return '»';
            case '“':
                return '”';
            default:
                return 0;
        }
    }

    /** Index of the matching closer within the same line, or -1. */
    private static int findClosingBracketOrQuote(String text, int openPos, char open) {
        char closer = matchingCloser(open);
        if (closer == 0) {
            return -1;
        }
        int limit = Math.min(text.length(), openPos + MAX_BRACKET_SCAN);
        for (int i = openPos + 1; i < limit; i++) {
            char c = text.charAt(i);
            if (c == closer) {
                return i;
            }
            if (c == '\n') {
                break;
            }
        }
        return -1;
    }

    /**
     * Brackets become their own chunk when they hold a phrase (3+ characters
     * or several words) or emoji; short ones like "(1)" stay inline.
     */
    private static boolean shouldSplitBracket(String text, int openPos, char open, int closePos, boolean splitEmoji) {
        if (closePos < 0) {
            return text.length() - openPos > 3;
        }
        String inner = text.substring(openPos + 1, closePos).trim();
        if (inner.isEmpty()) {
            return false;
        }
        if (splitEmoji && EmojiPipelineHelper.hasEmoji(inner)) {
            return true;
        }
        if (inner.length() >= 3) {
            return true;
        }
        for (int i = 0; i < inner.length(); i++) {
            if (Character.isWhitespace(inner.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the text around an emoji (up to the sentence end, 40
     * characters each way) has Latin letters and no Arabic ones.
     */
    private static boolean hasLatinOnlyContext(String text, int start, int end) {
        boolean latin = false;
        for (int i = start - 1, n = 0; i >= 0 && n < CONTEXT_SCAN; i--, n++) {
            char c = text.charAt(i);
            if (isArabicLetter(c)) {
                return false;
            }
            if (isAsciiLetter(c)) {
                latin = true;
            }
            if (isSentenceStop(c)) {
                break;
            }
        }
        for (int i = end, n = 0; i < text.length() && n < CONTEXT_SCAN; i++, n++) {
            char c = text.charAt(i);
            if (isArabicLetter(c)) {
                return false;
            }
            if (isAsciiLetter(c)) {
                latin = true;
            }
            if (isSentenceStop(c)) {
                break;
            }
        }
        return latin;
    }

    private static boolean isSentenceStop(char c) {
        return c == '\n' || c == '.' || c == '؟' || c == '?' || c == '!';
    }

    /** A short list number like "1." or "١٢." (up to four digits). */
    private static boolean isOnlyDigits(String text) {
        if (text == null) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.length() > 4) {
            return false;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            if (!isAnyDigit(trimmed.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAnyDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= '٠' && c <= '٩') || (c >= '۰' && c <= '۹');
    }

    private static boolean isArabicLetter(char c) {
        return (c >= 'ء' && c <= 'ي') || c == 'ٰ' || c == 'ٱ';
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static boolean isHorizontalSpace(char c) {
        return c == ' ' || c == '\t' || c == ' ' || c == '‏' || c == '‎';
    }
}
