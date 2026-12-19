package app.sila.tts.persian;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Conservative rule-based grapheme-to-phoneme hints (opt-in setting).
 * The Cilla models read ezafe/homographs from context; these rules only make
 * the reading explicit in cases that are orthographically unambiguous:
 *  1. Ezafe after a word ending in ه followed by another word:
 *     "خانه دوست" -> "خانه‌ی دوست" (the model then pronounces khāne-ye dust).
 *     Skipped when the next word is a pronoun/article-like token list below.
 *  2. A small built-in transliteration fix table (Latin names written in
 *     Persian letters with a space or ZWNJ): واتساپ -> واتس اپ, etc.
 * User word-bank pronunciations (Lexicon) always run first and win.
 * This is deliberately tiny: real homograph G2P needs a model — see
 * docs/G2P-AND-LEXICON.md for the ONNX G2P contract (persian-g2p-tiny etc.).
 */
public final class RuleG2p {

    private static final String ZWNJ = "‌";
    /** Words that should NOT receive an ezafe reading on the previous word. */
    private static final String[] NO_EZAFE_NEXT = {
            "را", "است", "بود", "شد", "می‌شود", "می‌شود.", "را.", "هم", "نیز", "دیگر", "دیگری",
            "من", "تو", "او", "ما", "شما", "آنها", "این", "آن", "که", "و", "یا", "با", "به", "از", "در", "بر", "بی",
    };

    private static final Map<String, String> FIXES = new LinkedHashMap<>();
    static {
        FIXES.put("واتساپ", "واتس اپ");
        FIXES.put("تلگرام", "تلگرام");
        FIXES.put("اینستاگرام", "اینستا گرام");
        FIXES.put("فیس‌بوک", "فیس بوک");
        FIXES.put("یوتیوب", "یوتیوب");
        FIXES.put("گوگل", "گوگل");
    }

    private RuleG2p() {}

    /** Both rule groups (back-compat / tests). */
    public static String apply(String text) { return apply(text, true, true); }

    /**
     * @param ezafe insert ی after ه-final words before another word (خانه‌ی دوست)
     * @param fixes built-in transliteration fixes (واتساپ -> واتس اپ)
     */
    public static String apply(String text, boolean ezafe, boolean fixes) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        String out = text;
        if (fixes) {
            for (Map.Entry<String, String> e : FIXES.entrySet()) {
                out = out.replace(e.getKey(), e.getValue());
            }
        }
        if (!ezafe) return out;
        // Tokenize keeping whitespace separators.
        java.util.List<String> toks = new java.util.ArrayList<>();
        int i = 0;
        while (i < out.length()) {
            int j = i;
            boolean space = Character.isWhitespace(out.charAt(i));
            while (j < out.length() && Character.isWhitespace(out.charAt(j)) == space) j++;
            toks.add(out.substring(i, j));
            i = j;
        }
        StringBuilder b = new StringBuilder(out.length() + 8);
        for (int k = 0; k < toks.size(); k++) {
            String tok = toks.get(k);
            b.append(tok);
            if (!tok.trim().isEmpty() && tok.endsWith("ه") && !endsWithBreak(tok)) {
                // Next non-space token?
                String next = null;
                for (int m = k + 1; m < toks.size(); m++) {
                    if (!toks.get(m).trim().isEmpty()) { next = toks.get(m); break; }
                }
                if (next != null && !startsWithNoEzafe(next) && !next.startsWith(ZWNJ)) {
                    b.append(ZWNJ).append("ی");
                }
            }
        }
        return b.toString();
    }

    private static boolean endsWithBreak(String t) {
        return t.endsWith(".") || t.endsWith("!") || t.endsWith("؟") || t.endsWith("،") || t.endsWith("؛") || t.endsWith(":");
    }
    private static boolean startsWithNoEzafe(String tok) {
        String t = tok.replaceAll("[.،؛:!?؟]+$", "");
        for (String w : NO_EZAFE_NEXT) if (t.equals(w)) return true;
        return false;
    }
}
