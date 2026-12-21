package app.sila.tts.persian;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Persian front-end: a faithful Java port of the official Cilla demo's
 * web/persian.js (itself a port of normalize_fa.py / speak_fa.py).
 * Pure Java (no Android imports) so it is unit-testable on the desktop JVM.
 * Steps: NFC, strip invisibles/diacritics, Arabic->Persian letters, digits,
 * percent, numbers to words, punctuation map, keep only model alphabet,
 * ZWNJ cleanup, leading punctuation strip.
 */
public final class PersianText {

    public static final String ZWNJ = "\u200C";
    private static final String L = PersianTables.PERSIAN_LETTERS;
    private static final String PUNCT = PersianTables.KEPT_PUNCT;
    private static final Pattern DIACRITICS = Pattern.compile("[\u064B-\u0655\u0670\u06D6-\u06ED\u0656-\u065F]");
    private static final Pattern INVISIBLES = Pattern.compile("[\u200B\u200D\u200E\u200F\u202A-\u202E\u2066-\u2069\uFEFF\u00AD]");
    private static final Pattern ZWNJ_RUN = Pattern.compile(ZWNJ + "+");
    private static final Pattern SPACE_ZWNJ = Pattern.compile("\\s*" + ZWNJ + "\\s*");
    private static final Pattern BAD_ZWNJ = Pattern.compile("(?<![" + L + "])" + ZWNJ + "|" + ZWNJ + "(?![" + L + "])");
    private static final Pattern SPACE_BEFORE_PUNCT = Pattern.compile("\\s+((?:[" + escapeClass(PUNCT) + "]))");
    private static final Pattern DUP_PUNCT = Pattern.compile("([" + escapeClass(PUNCT) + "])\\1+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern THOUSANDS = Pattern.compile("(?<=[0-9]),(?=[0-9]{3}(?![\\p{L}\\p{N}\\p{M}_]))");
    private static final Pattern NUMBER = Pattern.compile("([0-9]+)(?:\\.([0-9]+))?");

    private PersianText() {}

    private static String escapeClass(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ("\\][]-^".indexOf(c) >= 0) b.append('\\');
            b.append(c);
        }
        return b.toString();
    }

    private static String mapChars(String text, java.util.Map<String, String> map) {
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            String rep = map.get(ch);
            b.append(rep != null ? rep : ch);
            i += Character.charCount(cp);
        }
        return b.toString();
    }

    private static String underThousand(long n) {
        List<String> parts = new ArrayList<>();
        if (n >= 100) { parts.add(PersianTables.HUNDREDS[(int) (n / 100)]); n %= 100; }
        if (n >= 20) { parts.add(PersianTables.TENS[(int) (n / 10)]); n %= 10; }
        if (n >= 10 && n < 20) { parts.add(PersianTables.TEENS[(int) (n - 10)]); n = 0; }
        if (n > 0) parts.add(PersianTables.ONES[(int) n]);
        return String.join(PersianTables.JOIN, parts);
    }

    public static String numberToWords(long n) {
        if (n == 0) return "صفر";
        List<String> parts = new ArrayList<>();
        for (Object[] scale : PersianTables.SCALES) {
            long value = ((Number) scale[0]).longValue();
            if (n >= value) {
                long count = n / value;
                n %= value;
                String head = (count == 1 && value == 1000) ? "" : underThousand(count) + " ";
                parts.add((head + (String) scale[1]).trim());
            }
        }
        if (n > 0) parts.add(underThousand(n));
        return String.join(PersianTables.JOIN, parts);
    }

    private static String digitsOneByOne(String digits) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            if (b.length() > 0) b.append(' ');
            char d = digits.charAt(i);
            b.append(d == '0' ? "صفر" : PersianTables.ONES[d - '0']);
        }
        return b.toString();
    }

    private static String numberTokenToWords(String whole, String frac) {
        if (whole.length() > PersianTables.MAX_NUMBER_DIGITS || (whole.startsWith("0") && whole.length() > 1)) {
            return " " + digitsOneByOne(whole) + (frac != null && !frac.isEmpty() ? " " + digitsOneByOne(frac) : "") + " ";
        }
        whole = whole.replaceFirst("^0+", "");
        if (whole.isEmpty()) whole = "0";
        String words = numberToWords(Long.parseLong(whole));
        if (frac != null && !frac.isEmpty()) {
            frac = frac.replaceAll("0+$", "");
            if (frac.isEmpty()) return " " + words + " ";
            String unit = frac.length() < PersianTables.FRACTION_UNITS.length ? PersianTables.FRACTION_UNITS[frac.length()] : null;
            words += unit != null ? " ممیز " + numberToWords(Long.parseLong(frac)) + " " + unit : " ممیز " + digitsOneByOne(frac);
        }
        return " " + words + " ";
    }

    public static String numbersToWords(String text) {
        text = THOUSANDS.matcher(text).replaceAll("");
        Matcher m = NUMBER.matcher(text);
        // NOTE: manual append — Matcher.appendReplacement/appendTail(StringBuilder)
        // are Java 9+ and missing on older Android (NoSuchMethodError at runtime).
        StringBuilder b = new StringBuilder();
        int last = 0;
        while (m.find()) {
            b.append(text, last, m.start());
            b.append(numberTokenToWords(m.group(1), m.group(2)));
            last = m.end();
        }
        b.append(text, last, text.length());
        return b.toString();
    }

    public static String normalize(String text) { return normalize(text, true); }

    public static String normalize(String text, boolean spellNumbers) {
        if (text == null) return "";
        text = Normalizer.normalize(text, Normalizer.Form.NFC);
        text = INVISIBLES.matcher(text).replaceAll("");
        text = DIACRITICS.matcher(text).replaceAll("");
        text = mapChars(text, PersianTables.CHAR_MAP);
        text = mapChars(text, PersianTables.DIGIT_MAP);
        text = text.replace("٬", "").replace("٫", ".");
        text = text.replaceAll("[٪%]", " درصد ");
        if (spellNumbers) text = numbersToWords(text);
        text = mapChars(text, PersianTables.PUNCT_MAP);
        String allowed = L + PUNCT + " " + ZWNJ;
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            b.append(allowed.indexOf(c) >= 0 ? c : ' ');
        }
        text = b.toString();
        text = ZWNJ_RUN.matcher(text).replaceAll(ZWNJ);
        Matcher zm = SPACE_ZWNJ.matcher(text);
        StringBuilder zb = new StringBuilder();
        int zlast = 0;
        while (zm.find()) {
            zb.append(text, zlast, zm.start());
            zb.append(zm.group().contains(" ") ? " " : ZWNJ);
            zlast = zm.end();
        }
        zb.append(text, zlast, text.length());
        text = BAD_ZWNJ.matcher(zb.toString()).replaceAll("");
        text = SPACE_BEFORE_PUNCT.matcher(text).replaceAll("$1");
        text = DUP_PUNCT.matcher(text).replaceAll("$1");
        text = WHITESPACE.matcher(text).replaceAll(" ").trim();
        int i = 0;
        while (i < text.length() && (PUNCT.indexOf(text.charAt(i)) >= 0 || text.charAt(i) == ' ')) i++;
        return text.substring(i);
    }

    public static String withEnd(String text) {
        text = text.trim();
        if (text.isEmpty()) return text;
        char last = text.charAt(text.length() - 1);
        return ".؟!".indexOf(last) >= 0 ? text : text + ".";
    }

    /** Sentence pieces ready for the model (one sentence at a time, like speak_fa.py). */
    public static List<String> textToPieces(String text, SentenceSplitter.TokenCounter count) {
        return SentenceSplitter.splitSentences(normalize(withEnd(text)), count, 80, 8);
    }

    public static List<String> textToPieces(String text, SentenceSplitter.TokenCounter count, int maxTokens) {
        return SentenceSplitter.splitSentences(normalize(withEnd(text)), count, maxTokens, 8);
    }
}
