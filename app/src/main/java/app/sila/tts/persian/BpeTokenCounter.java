package app.sila.tts.persian;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Counts pieces with the model's own BPE merges (tokenizer.json), exactly as
 * makeTokenCounter in web/persian.js: only used to size sentence pieces.
 * Consecutive unknown pieces fuse into one token.
 */
public final class BpeTokenCounter implements SentenceSplitter.TokenCounter {

    private final Set<String> vocab;
    private final Map<String, Integer> rank; // "a\u0001b" -> merge order
    private final Map<String, Integer> cache = new HashMap<>();

    public BpeTokenCounter(Set<String> vocab, List<String[]> merges) {
        this.vocab = vocab;
        this.rank = new HashMap<>();
        for (int i = 0; i < merges.size(); i++) {
            String[] m = merges.get(i);
            if (m.length >= 2) rank.put(m[0] + "\u0001" + m[1], i);
        }
    }

    private int wordTokens(String word) {
        Integer hit = cache.get(word);
        if (hit != null) return hit;
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < word.length(); ) {
            int cp = word.codePointAt(i);
            parts.add(new String(Character.toChars(cp)));
            i += Character.charCount(cp);
        }
        for (;;) {
            int best = -1, bestRank = Integer.MAX_VALUE;
            for (int i = 0; i + 1 < parts.size(); i++) {
                Integer r = rank.get(parts.get(i) + "\u0001" + parts.get(i + 1));
                if (r != null && r < bestRank) { bestRank = r; best = i; }
            }
            if (best < 0) break;
            parts.set(best, parts.get(best) + parts.get(best + 1));
            parts.remove(best + 1);
        }
        int n = 0;
        boolean prevUnknown = false;
        for (String p : parts) {
            boolean unknown = !vocab.contains(p);
            if (!(unknown && prevUnknown)) n++;
            prevUnknown = unknown;
        }
        cache.put(word, n);
        return n;
    }

    @Override public int count(String text) {
        int total = 0;
        for (String w : text.replace(PersianText.ZWNJ, " ").split(" ")) {
            if (!w.isEmpty()) total += wordTokens("▁" + w);
        }
        return total;
    }
}
