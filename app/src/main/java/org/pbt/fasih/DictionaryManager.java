package org.pbt.fasih;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The dictionaries of Fasih:
 * 1. Default Dictionary (Assets: Dictionaries/Default-dic.json) - Chars, Diacritics, Symbols, Currencies, Abbreviations, Phrase Rules.
 * 2. Custom User Dictionary (Files: user_dictionary.json) - User custom pronunciations & flexible Arabic regex matching.
 * 3. Emoji Dictionary (Assets: Dictionaries/emojis.json) - High-performance prefix-tree (Trie) emoji replacement.
 */
public final class DictionaryManager {

    private static final String TAG = "DictionaryManager";
    private static final String DEFAULT_DIC_ASSET = "Dictionaries/Default-dic.json";
    private static final String EMOJI_ASSET = "Dictionaries/emojis.json";
    private static final String USER_DIC_FILE = "user-dic.json";
    private static final String USER_DIC_DIR = "Dictionaries";

    public static final String PREF_READ_EMOJIS = "read_emojis";

    public static class CompiledRule {
        final String original;
        final String replacement;
        final Pattern pattern;
        final String quotedReplacement;
        final char filterChar;
        /**
         * Pieces of the key that every match contains, in the form {@link #canonicalBare} gives a
         * text (see {@link #anchorsOf}); empty when the key has none. A text whose canonical form
         * lacks one of them cannot match, so the rule is skipped without running its pattern.
         */
        final String[] anchors;

        CompiledRule(String orig, String repl, Pattern pattern) {
            this.original = orig;
            this.replacement = repl;
            this.pattern = pattern;
            this.quotedReplacement = java.util.regex.Matcher.quoteReplacement(repl);

            char found = 0;
            String clean = orig.replaceAll("[\\u064B-\\u065F\\u0670\\u0640]", "").trim();
            for (int i = 0; i < clean.length(); i++) {
                char c = clean.charAt(i);
                if ("بتثجحخدذرزسشصضطظعغفقكلمنهة".indexOf(c) != -1) {
                    found = c;
                    break;
                }
            }
            this.filterChar = found;
            this.anchors = anchorsOf(orig);
        }
    }

    /** The marks {@link FasihPrepHelper#buildFlexibleRegexFasih} lets appear between the letters of a key. */
    static boolean isFlexibleMark(char c) {
        return (c >= '\u064B' && c <= '\u065F') || c == '\u0670' || c == '\u0640';
    }

    /**
     * One letter for each group of letters a rule pattern treats as the same: the patterns of
     * {@link FasihPrepHelper#buildFlexibleRegexFasih} let ا match ٱ, أ and إ match ا, ي match ى,
     * و match ؤ and ئ match ء. Whenever a pattern letter matches a text letter, both map to the
     * same letter here.
     */
    static char canonicalLetter(char c) {
        switch (c) {
            case 'ٱ': case 'أ': case 'إ':
                return 'ا';
            case 'ى':
                return 'ي';
            case 'ؤ':
                return 'و';
            case 'ئ':
                return 'ء';
            default:
                return c;
        }
    }

    /** {@code text} without diacritics and tatweel, its letters in {@link #canonicalLetter} form. */
    static String canonicalBare(CharSequence text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!isFlexibleMark(c)) {
                out.append(canonicalLetter(c));
            }
        }
        return out.toString();
    }

    /**
     * The runs of Arabic-block characters of a key, between its spaces and other characters, in
     * {@link #canonicalBare} form. In the key's pattern only diacritics and tatweel may come between
     * two letters of a run, and each letter matches only letters of its own group, so every match,
     * in canonical form, contains each run.
     */
    static String[] anchorsOf(String key) {
        if (key == null) {
            return new String[0];
        }
        String bare = canonicalBare(key.trim());
        List<String> runs = new ArrayList<>();
        int runStart = -1;
        for (int i = 0; i <= bare.length(); i++) {
            char c = i < bare.length() ? bare.charAt(i) : ' ';
            boolean arabic = c >= '\u0600' && c <= '\u06FF';
            if (arabic && runStart < 0) {
                runStart = i;
            } else if (!arabic && runStart >= 0) {
                runs.add(bare.substring(runStart, i));
                runStart = -1;
            }
        }
        return runs.toArray(new String[0]);
    }

    private static final Map<String, String> charNames = new HashMap<>();
    private static final Map<String, String> diacriticNames = new HashMap<>();
    private static final Map<String, String> symbols = new HashMap<>();
    private static final Map<String, String> currencies = new HashMap<>();
    private static final Map<String, String> abbreviations = new HashMap<>();
    private static final Map<String, String> phraseRules = new HashMap<>();
    private static final List<CompiledRule> defaultCompiledRules = new ArrayList<>();

    private static final String AR_LETTER = "[\\u0621-\\u064A\\u0670\\u0671]";
    private static final String TASHKEEL_PATTERN = "[\\u064B-\\u065F\\u0670\\u0640]*";
    private static final String AR_ANY_PRECEDING = "[\\u0621-\\u064A\\u0670\\u0671\\u064B-\\u065F\\u0640]";

    private static volatile boolean isDefaultLoaded = false;
    private static final Object defaultLock = new Object();

    /**
     * Builds the diacritic-tolerant pattern used for dictionary rules. The Fasih version keeps
     * the original behaviour and adds the matching rules described in FasihPrepHelper.
     */
    public static Pattern buildFlexibleRegex(String orig) {
        return FasihPrepHelper.buildFlexibleRegexFasih(orig);
    }

    /** Reads a whole stream as UTF-8 (decoded at the end, so no character is split between reads). */
    static String readUtf8(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    public static void loadDefault(Context context) {
        EmojiPipelineHelper.setAppContext(context);
        if (isDefaultLoaded || context == null) return;
        synchronized (defaultLock) {
            if (isDefaultLoaded) return;
            try (InputStream is = context.getAssets().open(DEFAULT_DIC_ASSET);
                 InputStreamReader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {

                StringBuilder sb = new StringBuilder();
                char[] buf = new char[8192];
                int read;
                while ((read = reader.read(buf)) != -1) {
                    sb.append(buf, 0, read);
                }

                JSONArray arr = new JSONArray(sb.toString());
                int count = arr.length();
                List<Map.Entry<String, String>> rulesToCompile = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    String cp = obj.optString("cp");
                    String tts = obj.optString("tts");
                    String type = obj.optString("type", "char");

                    if (cp == null || cp.isEmpty() || tts == null || tts.isEmpty()) continue;

                    switch (type) {
                        case "phrase":
                        case "word": {
                            // Fasih adapts some entries to its voices (or drops them: null).
                            String adapted = FasihPrepHelper.adaptDefaultDictEntry(cp, tts);
                            if (adapted == null) break;
                            phraseRules.put(cp, adapted);
                            String cleanCp = cp.replaceAll("[\\u064B-\\u065F\\u0670\\u0640]", "").trim();
                            if (cleanCp.length() > 1 && !cp.equals(adapted)) {
                                rulesToCompile.add(new java.util.AbstractMap.SimpleEntry<>(cp, adapted));
                            }
                            break;
                        }
                        case "abbreviation":
                            abbreviations.put(cp, tts);
                            break;
                        case "currency":
                            currencies.put(cp, tts);
                            break;
                        case "symbol":
                            symbols.put(cp, tts);
                            break;
                        case "diacritic":
                            diacriticNames.put(cp, tts);
                            break;
                        case "char":
                        default:
                            charNames.put(cp, tts);
                            break;
                    }
                }

                FasihPrepHelper.addFasihExtraWordRules(phraseRules, rulesToCompile);
                rulesToCompile.sort((a, b) -> Integer.compare(b.getKey().length(), a.getKey().length()));
                defaultCompiledRules.clear();
                for (Map.Entry<String, String> entry : rulesToCompile) {
                    Pattern p = buildFlexibleRegex(entry.getKey());
                    if (p != null) {
                        defaultCompiledRules.add(new CompiledRule(entry.getKey(), entry.getValue(), p));
                    }
                }

                isDefaultLoaded = true;
                Log.i(TAG, "Default dictionary loaded: " + defaultCompiledRules.size() + " active speech rules, " + count + " total entries.");
            } catch (Exception e) {
                Log.e(TAG, "Error loading Default-dic.json", e);
            }
        }
    }

    /** Applies the default rules without touching protected spans (numbers, user placeholders). */
    public static String applyDefaultRulesProtected(String text) {
        return NumberRoutingHelper.applyDefaultRulesProtected(text, defaultCompiledRules, isDefaultLoaded);
    }

    public static String applyDefaultRules(String text) {
        if (text == null || text.isEmpty() || !isDefaultLoaded || defaultCompiledRules.isEmpty()) {
            return text;
        }
        String result = text;
        for (CompiledRule rule : defaultCompiledRules) {
            if (rule.pattern != null) {
                if (rule.filterChar != 0 && result.indexOf(rule.filterChar) == -1) {
                    continue;
                }
                try {
                    result = rule.pattern.matcher(result).replaceAll(rule.quotedReplacement);
                } catch (Exception ignored) {}
            }
        }
        return result;
    }

    public static Map<String, String> getCharNames() { return charNames; }
    public static Map<String, String> getDiacriticNames() { return diacriticNames; }
    public static Map<String, String> getSymbols() { return symbols; }
    public static Map<String, String> getCurrencies() { return currencies; }
    public static Map<String, String> getAbbreviations() { return abbreviations; }
    public static Map<String, String> getPhraseRules() { return phraseRules; }
    public static boolean isDefaultLoaded() { return isDefaultLoaded; }

    // 2. EMOJI DICTIONARY SUBSYSTEM (TRIE)
    // Shared with EmojiPipelineHelper, which does the variation-selector aware matching.
    static class TrieNode {
        Map<Character, TrieNode> children;
        String tts;
    }

    static final TrieNode emojiRoot = new TrieNode();
    static final Map<String, String> allEmojiAndSymbols = new HashMap<>();
    static volatile boolean isEmojiLoaded = false;
    private static final Object emojiLock = new Object();

    public static void initEmojiAsync(Context context) {
        EmojiPipelineHelper.setAppContext(context);
        if (isEmojiLoaded) return;
        new Thread(() -> loadEmoji(context)).start();
    }

    /**
     * Determines whether a given character sequence represents a genuine Emoji
     * or a Country Flag (to be spoken in continuous speech when enabled), as
     * opposed to technical symbols, mathematical operators, geometric shapes,
     * currencies, or keyboard keys (which should ONLY be spoken in single-char
     * spelling or keyboard typing mode).
     */
    public static boolean isGenuineEmojiOrFlag(String cp) {
        return EmojiPipelineHelper.isGenuineEmojiOrFlag(cp);
    }

    public static void loadEmoji(Context context) {
        if (isEmojiLoaded || context == null) return;
        synchronized (emojiLock) {
            if (isEmojiLoaded) return;
            try (InputStream is = context.getAssets().open(EMOJI_ASSET);
                 InputStreamReader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {

                StringBuilder sb = new StringBuilder();
                char[] buf = new char[8192];
                int read;
                while ((read = reader.read(buf)) != -1) {
                    sb.append(buf, 0, read);
                }

                JSONArray arr = new JSONArray(sb.toString());
                int count = arr.length();
                int emojiCount = 0;
                for (int i = 0; i < count; i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    String cp = obj.optString("cp");
                    String tts = obj.optString("tts");
                    if (cp != null && !cp.isEmpty() && tts != null && !tts.isEmpty()) {
                        allEmojiAndSymbols.put(cp, tts);

                        if (isGenuineEmojiOrFlag(cp)) {
                            insertEmoji(cp, tts);
                            emojiCount++;
                        }
                    }
                }
                isEmojiLoaded = true;
                Log.i(TAG, "Emoji dictionary loaded: " + emojiCount + " continuous emojis/flags, " + count + " total symbols.");
            } catch (Exception e) {
                Log.e(TAG, "Failed to load emojis.json", e);
            }
        }
    }

    private static void insertEmoji(String cp, String tts) {
        TrieNode current = emojiRoot;
        for (int i = 0; i < cp.length(); i++) {
            char ch = cp.charAt(i);
            if (current.children == null) {
                current.children = new HashMap<>();
            }
            TrieNode next = current.children.get(ch);
            if (next == null) {
                next = new TrieNode();
                current.children.put(ch, next);
            }
            current = next;
        }
        current.tts = tts;
    }

    public static String replaceEmojis(String text) {
        return EmojiPipelineHelper.replaceEmojis(text);
    }

    public static String getEmojiOrSymbolName(String text) {
        return EmojiPipelineHelper.getEmojiOrSymbolName(text);
    }

    public static boolean isEmojiLoaded() { return isEmojiLoaded; }

    // 3. USER CUSTOM DICTIONARY SUBSYSTEM
    public static class UserEntry {
        private final String original;
        private final String replacement;

        public UserEntry(String original, String replacement) {
            this.original = original != null ? original.trim() : "";
            this.replacement = replacement != null ? replacement.trim() : "";
        }

        public String getOriginal() { return original; }
        public String getReplacement() { return replacement; }
    }

    public static class IndexedUserEntry {
        private final int index;
        private final UserEntry entry;

        public IndexedUserEntry(int index, UserEntry entry) {
            this.index = index;
            this.entry = entry;
        }

        public int getIndex() { return index; }
        public UserEntry getEntry() { return entry; }
    }

    public static final class UserDict {
        private final File file;
        private final List<UserEntry> entries = new ArrayList<>();
        private long lastLoadedModifiedTime = 0;

        public UserDict(Context context) {
            File dir = new File(context.getFilesDir(), USER_DIC_DIR);
            if (!dir.exists()) {
                dir.mkdirs();
            }
            this.file = new File(dir, USER_DIC_FILE);
            File oldFile = new File(context.getFilesDir(), "user_dictionary.json");
            if (oldFile.exists() && !this.file.exists()) {
                oldFile.renameTo(this.file);
            }
            load();
        }

        public synchronized void checkAndReload() {
            if (file != null && file.exists()) {
                long currentModified = file.lastModified();
                if (currentModified != lastLoadedModifiedTime) {
                    load();
                }
            }
        }

        public synchronized void load() {
            entries.clear();
            if (file == null || !file.exists()) {
                lastLoadedModifiedTime = 0;
                return;
            }
            lastLoadedModifiedTime = file.lastModified();
            try (FileInputStream fis = new FileInputStream(file)) {
                String json = readUtf8(fis);
                if (json.trim().isEmpty()) return;
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    String orig = obj.optString("original", "").trim();
                    String repl = obj.optString("replacement", "").trim();
                    if (!orig.isEmpty() && !repl.isEmpty()) {
                        entries.add(new UserEntry(orig, repl));
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to load user dictionary", e);
            } finally {
                rebuildCompiledRules();
            }
        }

        private synchronized void save() {
            try {
                JSONArray arr = new JSONArray();
                for (UserEntry entry : entries) {
                    JSONObject obj = new JSONObject();
                    obj.put("original", entry.getOriginal());
                    obj.put("replacement", entry.getReplacement());
                    arr.put(obj);
                }
                // Written to a temporary file first: an interrupted save never loses the dictionary.
                File tmp = new File(file.getPath() + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
                    fos.getFD().sync();
                }
                if (!tmp.renameTo(file)) {
                    file.delete();
                    if (!tmp.renameTo(file)) {
                        throw new java.io.IOException("Could not replace " + file);
                    }
                }
                lastLoadedModifiedTime = file.lastModified();
            } catch (Exception e) {
                Log.e(TAG, "Failed to save user dictionary", e);
            } finally {
                rebuildCompiledRules();
            }
        }

        public synchronized List<UserEntry> getAll() {
            checkAndReload();
            return new ArrayList<>(entries);
        }

        public synchronized void add(String original, String replacement) {
            if (original == null || original.trim().isEmpty() || replacement == null || replacement.trim().isEmpty()) {
                return;
            }
            checkAndReload();
            entries.add(new UserEntry(original, replacement));
            save();
        }

        public synchronized void update(int index, String original, String replacement) {
            checkAndReload();
            if (index >= 0 && index < entries.size()) {
                if (original == null || original.trim().isEmpty() || replacement == null || replacement.trim().isEmpty()) {
                    return;
                }
                entries.set(index, new UserEntry(original, replacement));
                save();
            }
        }

        public synchronized void delete(int index) {
            checkAndReload();
            if (index >= 0 && index < entries.size()) {
                entries.remove(index);
                save();
            }
        }

        public synchronized void clearAll() {
            entries.clear();
            save();
        }

        public File getFile() {
            return file;
        }

        /**
         * Import entries from a JSON InputStream.
         * Validates format: must be a JSONArray of objects with "original"+"replacement" keys.
         * @return number of entries imported, or -1 if format is invalid.
         */
        public synchronized int importEntries(InputStream inputStream) {
            try {
                String json = readUtf8(inputStream).trim();
                if (!validateDictionaryJson(json)) {
                    return -1;
                }

                checkAndReload();
                JSONArray arr = new JSONArray(json);
                int imported = 0;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    String orig = obj.optString("original", obj.optString("cp", "")).trim();
                    String repl = obj.optString("replacement", obj.optString("tts", "")).trim();
                    if (!orig.isEmpty() && !repl.isEmpty()) {
                        boolean exists = false;
                        for (UserEntry e : entries) {
                            if (e.getOriginal().equals(orig) && e.getReplacement().equals(repl)) {
                                exists = true;
                                break;
                            }
                        }
                        if (!exists) {
                            entries.add(new UserEntry(orig, repl));
                            imported++;
                        }
                    }
                }
                if (imported > 0) {
                    save();
                }
                return imported;
            } catch (Exception e) {
                Log.e(TAG, "Failed to import dictionary", e);
                return -1;
            }
        }

        /**
         * Validates that the JSON string is a valid dictionary format:
         * A JSONArray where each element has ("original" and "replacement") OR ("cp" and "tts") non-empty string keys.
         */
        public static boolean validateDictionaryJson(String json) {
            if (json == null || json.isEmpty()) return false;
            try {
                JSONArray arr = new JSONArray(json);
                if (arr.length() == 0) return false;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    boolean hasUserKeys = obj.has("original") && obj.has("replacement");
                    boolean hasDefaultKeys = obj.has("cp") && obj.has("tts");
                    if (!hasUserKeys && !hasDefaultKeys) {
                        return false;
                    }
                    String orig = obj.optString("original", obj.optString("cp", "")).trim();
                    String repl = obj.optString("replacement", obj.optString("tts", "")).trim();
                    if (orig.isEmpty() || repl.isEmpty()) {
                        return false;
                    }
                }
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        /** Compiled form of the entries, rebuilt whenever they change (see UserDictEngine). */
        private List<UserDictEngine.CompiledUserRule> engineRules = Collections.emptyList();

        public synchronized List<IndexedUserEntry> search(String query) {
            checkAndReload();
            List<IndexedUserEntry> result = new ArrayList<>();
            if (query == null || query.trim().isEmpty()) {
                for (int i = 0; i < entries.size(); i++) {
                    result.add(new IndexedUserEntry(i, entries.get(i)));
                }
                return result;
            }
            String q = query.trim().toLowerCase();
            for (int i = 0; i < entries.size(); i++) {
                UserEntry e = entries.get(i);
                if (e.getOriginal().toLowerCase().contains(q) || e.getReplacement().toLowerCase().contains(q)) {
                    result.add(new IndexedUserEntry(i, e));
                }
            }
            return result;
        }

        private void rebuildCompiledRules() {
            engineRules = UserDictEngine.compileRules(entries);
        }

        public synchronized String applyReplacements(String text) {
            if (text == null || text.isEmpty()) {
                return text;
            }
            checkAndReload();
            return UserDictEngine.applyProtected(text, engineRules);
        }
    }
}
