package app.sila.tts.persian;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Custom word bank: user pronunciations applied before normalization.
 *
 * Formats (auto-detected):
 *  - CSV:  word,replacement[,note]      (header optional: word,replacement)
 *  - TSV:  word<TAB>replacement
 *  - "word = replacement" or "word: replacement" lines
 *  - JSON object: {"word": "replacement", ...}  or [{"word":..,"say":..}]
 *
 * Keys may be multi-word phrases (longest match wins). Replacement is Persian
 * text fed to the model after the entry is substituted (it is normalized too).
 * Matching is done on whitespace tokens with surrounding punctuation preserved.
 */
public final class Lexicon {

    private final Map<String, String> entries = new LinkedHashMap<>();
    private List<String> keysLongestFirst = new ArrayList<>();

    public static final class Entry {
        public final String word, replacement, note;
        public Entry(String w, String r, String n) { word = w; replacement = r; note = n == null ? "" : n; }
    }

    public synchronized int size() { return entries.size(); }
    public synchronized boolean isEmpty() { return entries.isEmpty(); }

    public synchronized void put(String word, String replacement) {
        if (word == null || replacement == null) return;
        String w = word.trim(), r = replacement.trim();
        if (w.isEmpty() || r.isEmpty()) return;
        entries.put(w, r);
        rebuildIndex();
    }

    public synchronized void remove(String word) { entries.remove(word); rebuildIndex(); }
    public synchronized void clear() { entries.clear(); rebuildIndex(); }

    public synchronized List<Entry> entries() {
        List<Entry> out = new ArrayList<>();
        for (Map.Entry<String, String> e : entries.entrySet()) out.add(new Entry(e.getKey(), e.getValue(), ""));
        return out;
    }

    public synchronized Map<String, String> snapshot() { return new LinkedHashMap<>(entries); }

    public synchronized void replaceAll(Map<String, String> map) {
        entries.clear();
        if (map != null) entries.putAll(map);
        rebuildIndex();
    }

    private void rebuildIndex() {
        keysLongestFirst = new ArrayList<>(entries.keySet());
        keysLongestFirst.sort(Comparator.comparingInt(String::length).reversed());
    }

    /** Parse CSV/TSV/=/: /JSON lexicon text. Returns number of entries loaded. */
    public synchronized int loadFromText(String text) {
        if (text == null) return 0;
        String t = text.trim();
        if (t.startsWith("{") || t.startsWith("[")) return loadJson(t);
        int n = 0;
        try (BufferedReader r = new BufferedReader(new StringReader(text))) {
            String line;
            while ((line = r.readLine()) != null) {
                String s = line.trim();
                if (s.isEmpty() || s.startsWith("#") || s.startsWith("//")) continue;
                if (s.equalsIgnoreCase("word,replacement") || s.equalsIgnoreCase("word,replacement,note")) continue;
                String w = null, rep = null;
                if (s.contains("\t")) {
                    String[] p = s.split("\t", -1);
                    w = p[0]; rep = p.length > 1 ? p[1] : null;
                } else if (s.contains(" = ")) {
                    String[] p = s.split(" = ", 2); w = p[0]; rep = p[1];
                } else if (s.contains(",")) {
                    String[] p = splitCsv(s);
                    w = p[0]; rep = p.length > 1 ? p[1] : null;
                } else if (s.contains(":")) {
                    String[] p = s.split(":", 2); w = p[0]; rep = p[1];
                }
                if (w != null && rep != null && !w.trim().isEmpty() && !rep.trim().isEmpty()) {
                    entries.put(w.trim(), rep.trim().replaceAll("^\"|\"$", ""));
                    n++;
                }
            }
        } catch (IOException ignored) { }
        if (n > 0) rebuildIndex();
        return n;
    }

    public int loadFromReader(Reader reader) throws IOException {
        StringBuilder b = new StringBuilder();
        char[] buf = new char[8192];
        int r;
        while ((r = reader.read(buf)) > 0) b.append(buf, 0, r);
        return loadFromText(b.toString());
    }

    private int loadJson(String t) {
        // Minimal tolerant parser for {"word":"say"} and [{"word":..,"say"|"replacement":..}]
        int n = 0;
        try {
            if (t.startsWith("{")) {
                Map<String, String> m = parseFlatJsonObject(t);
                for (Map.Entry<String, String> e : m.entrySet()) { entries.put(e.getKey(), e.getValue()); n++; }
            } else {
                int i = 0;
                while (i < t.length()) {
                    int start = t.indexOf('{', i);
                    if (start < 0) break;
                    int end = matchingBrace(t, start);
                    if (end < 0) break;
                    Map<String, String> m = parseFlatJsonObject(t.substring(start, end + 1));
                    String w = first(m, "word", "text", "written");
                    String rep = first(m, "say", "replacement", "pronunciation", "read");
                    if (w != null && rep != null) { entries.put(w, rep); n++; }
                    i = end + 1;
                }
            }
        } catch (Exception ignored) { }
        if (n > 0) rebuildIndex();
        return n;
    }

    private static String first(Map<String, String> m, String... keys) {
        for (String k : keys) if (m.containsKey(k)) return m.get(k);
        return null;
    }

    private static int matchingBrace(String s, int start) {
        int depth = 0; boolean inStr = false, esc = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) { if (esc) esc = false; else if (c == '\\') esc = true; else if (c == '"') inStr = false; }
            else if (c == '"') inStr = true;
            else if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }

    private static Map<String, String> parseFlatJsonObject(String s) {
        Map<String, String> out = new LinkedHashMap<>();
        int i = 0;
        while (i < s.length()) {
            int q1 = s.indexOf('"', i);
            if (q1 < 0) break;
            StringBuilder key = new StringBuilder();
            i = readJsonString(s, q1, key);
            if (i < 0) break;
            int colon = s.indexOf(':', i);
            if (colon < 0) break;
            int q2 = s.indexOf('"', colon);
            if (q2 < 0) break;
            StringBuilder val = new StringBuilder();
            int end = readJsonString(s, q2, val);
            if (end < 0) break;
            out.put(key.toString(), val.toString());
            i = end;
        }
        return out;
    }

    private static int readJsonString(String s, int start, StringBuilder out) {
        // s[start] == '"'
        for (int i = start + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char e = s.charAt(++i);
                switch (e) {
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'r' -> out.append('\r');
                    case 'u' -> {
                        if (i + 4 < s.length()) { out.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16)); i += 4; }
                    }
                    default -> out.append(e);
                }
            } else if (c == '"') return i + 1;
            else out.append(c);
        }
        return -1;
    }

    private static String[] splitCsv(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQ = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') inQ = !inQ;
            else if (c == ',' && !inQ) { out.add(cur.toString()); cur.setLength(0); }
            else cur.append(c);
        }
        out.add(cur.toString());
        return out.toArray(new String[0]);
    }

    /** Apply phrase/word replacements. Punctuation around a token is preserved. */
    public String apply(String text) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        List<String> keys;
        Map<String, String> snap;
        synchronized (this) {
            if (entries.isEmpty()) return text;
            keys = new ArrayList<>(keysLongestFirst);
            snap = new LinkedHashMap<>(entries);
        }
        String out = text;
        for (String key : keys) {
            String rep = snap.get(key);
            if (rep == null) continue;
            out = replacePhrase(out, key, rep);
        }
        return out;
    }

    private static String replacePhrase(String text, String key, String replacement) {
        // Token-boundary replace: match key not preceded/followed by a letter/digit/ZWNJ.
        StringBuilder b = new StringBuilder(text.length());
        int i = 0, klen = key.length();
        while (i < text.length()) {
            int idx = text.indexOf(key, i);
            if (idx < 0) { b.append(text, i, text.length()); break; }
            boolean beforeOk = idx == 0 || !isWordChar(text.codePointBefore(idx));
            int after = idx + klen;
            boolean afterOk = after >= text.length() || !isWordChar(text.codePointAt(after));
            if (beforeOk && afterOk) {
                b.append(text, i, idx).append(replacement);
                i = after;
            } else {
                b.append(text, i, idx + 1);
                i = idx + 1;
            }
        }
        return b.toString();
    }

    private static boolean isWordChar(int cp) {
        return Character.isLetterOrDigit(cp) || cp == 0x200C;
    }

    /** Export as CSV (word,replacement). */
    public String toCsv() {
        StringBuilder b = new StringBuilder("word,replacement\n");
        for (Entry e : entries()) {
            b.append(csvField(e.word)).append(',').append(csvField(e.replacement)).append('\n');
        }
        return b.toString();
    }

    private static String csvField(String s) {
        if (s.contains(",") || s.contains("\"") || s.contains("\n")) return "\"" + s.replace("\"", "\"\"") + "\"";
        return s;
    }

    public List<String> sortedKeys() {
        List<String> ks = new ArrayList<>(snapshot().keySet());
        Collections.sort(ks);
        return ks;
    }
}
