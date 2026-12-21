package app.sila.tts.persian;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** Port of splitText/splitSentences from the official speak_fa.py (via web/persian.js). */
public final class SentenceSplitter {

    public interface TokenCounter { int count(String text); }

    /** Cheap fallback when tokenizer.json is unavailable: ~1 token per Persian letter pair. */
    public static final TokenCounter CHAR_COUNTER = text -> Math.max(1, text.replace(" ", "").length() / 2);

    private static final Pattern HARD_BREAK = Pattern.compile("(?<=[.!؟])\\s+");
    private static final Pattern SOFT_BREAK = Pattern.compile("(?<=[،؛:])\\s+");
    private static final String[] BREAK_CHARS = {".", "!", "؟", "،", "؛", ":"};

    private SentenceSplitter() {}

    private static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        for (String w : s.trim().split("\\s+")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    private static boolean endsWithBreak(String s) {
        String t = s.trim();
        for (String c : BREAK_CHARS) if (t.endsWith(c)) return true;
        return false;
    }

    private static List<String> pack(List<String> wordList, TokenCounter count, int nChunks, int target) {
        List<String> out = new ArrayList<>();
        String cur = "";
        for (String word : wordList) {
            String trial = (cur + " " + word).trim();
            boolean owed = out.size() < nChunks - 1;
            if (!cur.isEmpty() && (count.count(trial) > 80 || (owed && count.count(trial) > target))) {
                out.add(cur); cur = word;
            } else cur = trial;
        }
        if (!cur.isEmpty()) out.add(cur);
        return out;
    }

    public static List<String> splitText(String text, TokenCounter count, int maxTokens, int minTokens) {
        text = String.join(" ", words(text));
        if (text.isEmpty()) return new ArrayList<>();
        List<String> result = recurse(text, count, maxTokens);
        List<String> merged = new ArrayList<>();
        for (String chunk : result) {
            if (!merged.isEmpty() && count.count(merged.get(merged.size() - 1) + " " + chunk) <= maxTokens) {
                merged.set(merged.size() - 1, merged.get(merged.size() - 1) + " " + chunk);
            } else merged.add(chunk);
        }
        for (int i = merged.size() - 1; i > 0; i--) {
            if (count.count(merged.get(i)) >= minTokens) continue;
            if (endsWithBreak(merged.get(i - 1))) continue;
            while (count.count(merged.get(i)) < minTokens) {
                List<String> prev = words(merged.get(i - 1));
                if (prev.size() < 2 || count.count(String.join(" ", prev.subList(0, prev.size() - 1))) < minTokens) break;
                merged.set(i - 1, String.join(" ", prev.subList(0, prev.size() - 1)));
                merged.set(i, prev.get(prev.size() - 1) + " " + merged.get(i));
            }
        }
        return merged;
    }

    private static List<String> recurse(String piece, TokenCounter count, int maxTokens) {
        if (count.count(piece) <= maxTokens) return new ArrayList<>(java.util.Collections.singletonList(piece));
        for (Pattern pattern : new Pattern[]{HARD_BREAK, SOFT_BREAK}) {
            List<String> parts = new ArrayList<>();
            for (String p : pattern.split(piece)) { String t = p.trim(); if (!t.isEmpty()) parts.add(t); }
            if (parts.size() > 1) {
                List<String> out = new ArrayList<>();
                for (String p : parts) out.addAll(recurse(p, count, maxTokens));
                return out;
            }
        }
        List<String> ws = words(piece);
        int total = count.count(piece);
        int nChunks = Math.max(1, (total + maxTokens - 1) / maxTokens);
        List<String> chunks = new ArrayList<>();
        for (int k = 0; k < 4; k++) {
            chunks = pack(ws, count, nChunks, (total + nChunks - 1) / nChunks);
            // pack() uses the 80-token hard cap from splitSentences defaults; acceptable here.
            if (chunks.size() <= nChunks) return chunks;
            nChunks = chunks.size();
        }
        return chunks;
    }

    public static List<String> splitSentences(String text, TokenCounter count, int maxTokens, int minTokens) {
        List<String> out = new ArrayList<>();
        String joined = String.join(" ", words(text));
        if (joined.isEmpty()) return out;
        for (String sentence : HARD_BREAK.split(joined)) {
            sentence = sentence.trim();
            if (sentence.isEmpty()) continue;
            boolean shortPiece = count.count(sentence) < minTokens
                    || (!out.isEmpty() && count.count(out.get(out.size() - 1)) < minTokens);
            if (!out.isEmpty() && shortPiece && count.count(out.get(out.size() - 1) + " " + sentence) <= maxTokens) {
                out.set(out.size() - 1, out.get(out.size() - 1) + " " + sentence);
            } else if (count.count(sentence) > maxTokens) {
                out.addAll(splitText(sentence, count, maxTokens, minTokens));
            } else out.add(sentence);
        }
        return out;
    }

    public static List<String> splitSentences(String text, TokenCounter count) {
        return splitSentences(text, count, 80, 8);
    }

    /** Helper for tests/debug. */
    public static List<String> wordsOf(String s) { return words(s); }
    public static List<String> asList(String[] a) { return Arrays.asList(a); }
}
