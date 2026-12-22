import app.sila.tts.audio.AudioDsp;
import app.sila.tts.audio.WavIo;
import app.sila.tts.audio.VoicePrompt;
import app.sila.tts.persian.Lexicon;
import app.sila.tts.persian.PersianText;
import app.sila.tts.persian.RuleG2p;
import app.sila.tts.persian.SentenceSplitter;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/** Host (desktop JVM) tests for the pure-Java core. Exit code 0 = all pass. */
public class TestMain {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok, String detail) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name + " :: " + detail); }
    }

    static String unesc(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\\' && i + 5 < s.length() && s.charAt(i + 1) == 'u') {
                b.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                i += 5;
            } else if (s.charAt(i) == '\\' && i + 1 < s.length() && s.charAt(i + 1) == 't') { b.append('\t'); i++; }
            else b.append(s.charAt(i));
        }
        return b.toString();
    }

    public static void main(String[] args) throws Exception {
        // 1) Differential normalize vs official normalize_fa.py (corpus.tsv: in \t expected)
        File corpus = new File(System.getProperty("corpus", "/tmp/opencode/cilla/corpus.tsv"));
        if (corpus.isFile()) {
            List<String> lines = Files.readAllLines(corpus.toPath());
            int n = 0, bad = 0;
            for (String line : lines) {
                if (line.isEmpty()) continue;
                String[] p = line.split("\t", -1);
                if (p.length < 2) continue;
                String in = unesc(p[0]), exp = unesc(p[1]);
                String got = PersianText.normalize(in);
                n++;
                if (!got.equals(exp)) {
                    bad++;
                    System.out.println("  DIFF in=" + esc(in) + "\n       exp=" + esc(exp) + "\n       got=" + esc(got));
                }
            }
            check("normalize-vs-python x" + n, bad == 0, bad + " mismatches");
        } else {
            System.out.println("SKIP corpus (not found: " + corpus + ")");
        }

        check("number 1234567", PersianText.numberToWords(1234567).equals("یک میلیون و دویست و سی و چهار هزار و پانصد و شصت و هفت"),
                PersianText.numberToWords(1234567));
        check("number 305", PersianText.numberToWords(305).equals("سیصد و پنج"), PersianText.numberToWords(305));
        check("withEnd adds period", PersianText.withEnd("سلام").equals("سلام."), PersianText.withEnd("سلام"));
        check("withEnd keeps ؟", PersianText.withEnd("سلام؟").equals("سلام؟"), PersianText.withEnd("سلام؟"));

        // 2) Lexicon
        Lexicon lex = new Lexicon();
        int loaded = lex.loadFromText("word,replacement,note\nگوگل,گوگل سرچ\nشیر,حیوان شیر\nنیویورک = نیویورک سیتی\n");
        check("lexicon csv load", loaded == 3, "loaded=" + loaded);
        check("lexicon word", lex.apply("من شیر دوست دارم").contains("حیوان شیر"), lex.apply("من شیر دوست دارم"));
        check("lexicon phrase", lex.apply("در نیویورک زندگی میکنم").contains("نیویورک سیتی"), lex.apply("در نیویورک زندگی میکنم"));
        check("lexicon no partial", !lex.apply("شیراز زیباست").contains("حیوان"), lex.apply("شیراز زیباست"));
        Lexicon lexJ = new Lexicon();
        check("lexicon json load", lexJ.loadFromText("{\"تهران\":\"تهران پایتخت\"}") == 1 && lexJ.size() == 1, "" + lexJ.size());

        // 2b) Rule G2P
        String g = RuleG2p.apply("خانه دوست من بزرگ است");
        check("g2p ezafe after ه", g.contains("خانه‌" + "ی"), g);
        check("g2p no ezafe before است", !RuleG2p.apply("دوست من بزرگ است").contains("من‌" + "ی"), RuleG2p.apply("دوست من بزرگ است"));
        check("g2p واتساپ fix", RuleG2p.apply("واتساپ را باز کن").contains("واتس اپ"), RuleG2p.apply("واتساپ را باز کن"));
        check("g2p ezafe off", !RuleG2p.apply("خانه دوست من", false, true).contains("خانه‌" + "ی"), RuleG2p.apply("خانه دوست من", false, true));
        check("g2p fixes off", RuleG2p.apply("واتساپ را باز کن", true, false).contains("واتساپ"), RuleG2p.apply("واتساپ را باز کن", true, false));

        // 3) WAV roundtrip + resample
        float[] sig = new float[2400];
        for (int i = 0; i < sig.length; i++) sig[i] = (float) (0.5 * Math.sin(2 * Math.PI * 440 * i / 24000.0));
        File tmp = File.createTempFile("sila-test", ".wav");
        WavIo.write(tmp, sig, 24000);
        WavIo.Wav back = WavIo.read(tmp);
        double err = 0;
        for (int i = 0; i < Math.min(sig.length, back.samples.length); i++) err = Math.max(err, Math.abs(sig[i] - back.samples[i]));
        check("wav roundtrip", back.sampleRate == 24000 && back.samples.length == 2400 && err < 1e-3, "err=" + err + " len=" + back.samples.length);
        float[] rs = WavIo.resample(sig, 24000, 16000);
        check("resample 24k->16k", rs.length == 1600, "" + rs.length);

        // 4) DSP
        float[] noisy = new float[24000 + 4800];
        System.arraycopy(sig, 0, noisy, 2400, 2400);
        float[] trimmed = AudioDsp.trimSilence(sig, 24000, 120);
        check("trimSilence keeps tone", trimmed.length > 1000, "" + trimmed.length);
        float[] cleaned = AudioDsp.cleanStart(sig, 24000, 70, 20);
        float tailPeak = 0; for (int i = 2200; i < cleaned.length; i++) tailPeak = Math.max(tailPeak, Math.abs(cleaned[i]));
        check("cleanStart mutes 70ms", cleaned[0] == 0 && cleaned[1000] == 0 && tailPeak > 0.1,
                cleaned[0] + "," + cleaned[1000] + "," + tailPeak);
        float[] stretched = AudioDsp.timeStretch(sig, 24000, 1.25);
        check("timeStretch 1.25 shorter", Math.abs(stretched.length - sig.length / 1.25) < sig.length * 0.15,
                sig.length + " -> " + stretched.length);
        check("timeStretch 1.0 identity", AudioDsp.timeStretch(sig, 24000, 1.0).length == sig.length, "");
        float[] joined = AudioDsp.joinPieces(List.of(sig, sig), 24000, 0.15);
        check("joinPieces gap", joined.length == 4800 + 3600, "" + joined.length);

        // 5) Sentence splitting
        String longText = "این جمله اول است. این جمله دوم طولانی‌تر با جزئیات بیشتر است، و ادامه دارد؛ همین‌طور ادامه می‌یابد. "
                + "جمله سوم کوتاه است. " + "کلمه ".repeat(60) + "پایان. جمله آخر!";
        List<String> pieces = PersianText.textToPieces(longText, SentenceSplitter.CHAR_COUNTER);
        boolean allSized = true;
        for (String p : pieces) if (SentenceSplitter.CHAR_COUNTER.count(p) > 110) allSized = false;
        check("split pieces non-empty", !pieces.isEmpty(), "0 pieces");
        check("split pieces sized", allSized, pieces.toString());
        check("split keeps last", !pieces.isEmpty() && pieces.get(pieces.size() - 1).contains("جمله آخر"), pieces.toString());

        // 6) Long-text scenarios (paragraphs / giant sentence / empty) — splitting behaviour
        {
            String para1 = "این جمله نخست پاراگراف اول است. باران از بامداد آغاز شده و خیابان‌ها خیس‌اند. "
                    + "مردم با چترهای رنگی از کوچه‌ها می‌گذرند و صدای قطره‌ها روی برگ‌ها شنیده می‌شود. "
                    + "در انتهای کوچه، پیرمردی کتاب می‌خواند و گاه‌به‌گاه به آسمان نگاه می‌کند. "
                    + "هوای خنک پاییزی بوی خاک باران‌خورده را در هوا پخش کرده است. "
                    + "مدرسه‌ها تعطیل شده‌اند و بچه‌ها در خانه بازی می‌کنند.";
            String para2 = "در پاراگراف دوم، داستان ادامه پیدا می‌کند. پیرمرد کتاب را می‌بندد و برمی‌خیزد. "
                    + "او چای تازه‌ای دم می‌کند و کنار پنجره می‌نشیند. از دور، صدای قطار می‌آید و "
                    + "ابرها به‌آرامی از روی شهر رد می‌شوند. شب نزدیک است و چراغ‌های خیابان یکی‌یکی روشن می‌شوند. "
                    + "شهر کوچک در سکوت فرو می‌رود و فقط صدای باران می‌ماند.";
            long t0 = System.nanoTime();
            List<String> pieces1 = PersianText.textToPieces(para1, SentenceSplitter.CHAR_COUNTER);
            List<String> pieces12 = PersianText.textToPieces(para1 + " " + para2, SentenceSplitter.CHAR_COUNTER);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            check("long: 1 paragraph pieces", pieces1.size() >= 3, "pieces=" + pieces1.size());
            check("long: 2 paragraphs more pieces", pieces12.size() > pieces1.size(), pieces1.size() + " -> " + pieces12.size());
            boolean sized = true;
            for (String pc : pieces12) if (SentenceSplitter.CHAR_COUNTER.count(pc) > 96) sized = false;
            check("long: pieces bounded (~<=80tok style)", sized, pieces12.toString());
            // word preservation: joined pieces must contain every normalized word of input
            String joinedPieces = String.join(" ", pieces12);
            String normalizedInput = PersianText.normalize(PersianText.withEnd(para1 + " " + para2));
            List<String> inWords = SentenceSplitter.wordsOf(normalizedInput), outWords = SentenceSplitter.wordsOf(joinedPieces);
            check("long: words preserved", inWords.equals(outWords), inWords.size() + " vs " + outWords.size());
            check("long: split fast", ms < 5000, ms + "ms");

            String giant = "کلمه ".repeat(300).trim(); // one giant sentence, no punctuation
            List<String> gp = PersianText.textToPieces(giant, SentenceSplitter.CHAR_COUNTER);
            boolean gSized = true;
            for (String pc : gp) if (SentenceSplitter.CHAR_COUNTER.count(pc) > 96) gSized = false;
            int gWords = 0; for (String pc : gp) gWords += SentenceSplitter.wordsOf(pc).size();
            check("giant sentence split into many", gp.size() >= 5 && gSized && gWords == 300,
                    "pieces=" + gp.size() + " words=" + gWords);

            check("empty text -> no pieces", PersianText.textToPieces("   ", SentenceSplitter.CHAR_COUNTER).isEmpty(), "");
            check("punct only -> no pieces", PersianText.textToPieces("؟؟؟", SentenceSplitter.CHAR_COUNTER).isEmpty(),
                    PersianText.textToPieces("؟؟؟", SentenceSplitter.CHAR_COUNTER).toString());
        }

        // 7) Streaming WAV write (bounded-memory export path)
        {
            java.io.File sf = File.createTempFile("sila-stream", ".wav");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(sf)) {
                WavIo.writeHeader(fos, 24000);
                WavIo.writePcm16(fos, new float[]{0.1f, -0.2f, 0.3f});
                WavIo.writePcm16(fos, new float[]{0.0f, 0.5f});
                fos.flush();
            }
            WavIo.patchHeader(sf, 24000, 10);
            WavIo.Wav sw = WavIo.read(sf);
            check("streaming wav roundtrip", sw.samples.length == 5 && sw.sampleRate == 24000
                    && Math.abs(sw.samples[4] - 0.5f) < 0.01, "len=" + sw.samples.length);
            sf.delete();
        }

        // 8) Voice-clone prompt window (fixed 4 s mimi_encoder): the Dec-2025
        // "cloned voice is a different/girl voice" bug was cropping prompts >4 s
        // mid-word and dropping the trailing pause. These tests lock the rules.
        {
            int sr = 24000, frame = 480;
            // 12 s "speech": amplitude-modulated tone, 1 s leading silence, 0.7 s trailing silence.
            float[] longP = new float[sr * 12];
            for (int i = sr; i < sr * 11; i++) longP[i] = (float) (0.18 * Math.sin(i * 0.055)) * (0.6f + 0.4f * (float) Math.sin(i * 0.002));
            float[] w = VoicePrompt.prepareWindow(longP, sr);
            check("clone window is exactly 4 s", w.length == 96000, "len=" + w.length);
            int lastNz = VoicePrompt.lastNonZero(w);
            check("clone window keeps 3.92 s speech", lastNz > 96000 - 1920 - frame * 2 && lastNz <= 96000 - 1920,
                    "lastNonZero=" + lastNz);
            check("clone window ends on 80 ms pause", VoicePrompt.trailingZeros(w) >= 1900,
                    "zeros=" + VoicePrompt.trailingZeros(w));
            float pk = VoicePrompt.peak(w);
            check("clone window peak-normalised", pk > 0.85f && pk <= 0.91f, "peak=" + pk);
            float[] quiet = VoicePrompt.withGain(longP, 0.15f); // ~-31 dBFS phone recording
            float[] qw = VoicePrompt.prepareWindow(quiet, sr);
            check("quiet prompt amplified", VoicePrompt.peak(qw) > 0.85f, "peak=" + VoicePrompt.peak(qw));
            float[] shortP = new float[sr]; // 1 s speech
            for (int i = 0; i < shortP.length; i++) shortP[i] = (float) (0.1 * Math.sin(i * 0.05));
            float[] sw2 = VoicePrompt.prepareWindow(shortP, sr);
            check("short prompt padded with silence", sw2.length == 96000 && VoicePrompt.trailingZeros(sw2) >= 96000 - 24000 - 100,
                    "zeros=" + VoicePrompt.trailingZeros(sw2));
            boolean threw = false;
            try { VoicePrompt.prepareWindow(new float[sr], sr); } catch (IllegalArgumentException e) { threw = true; }
            check("silent prompt rejected", threw, "");
            boolean threw2 = false;
            try { VoicePrompt.prepareWindow(new float[0], sr); } catch (IllegalArgumentException e) { threw2 = true; }
            check("empty prompt rejected", threw2, "");
        }

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        System.exit(failed == 0 ? 0 : 1);
    }

    static String esc(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 128) b.append(c); else b.append(String.format("\\u%04x", (int) c));
        }
        return b.toString();
    }
}
