# معماری سیلا

```
┌────────────────────────────── سیلا (یک پروسس) ──────────────────────────────┐
│  MainActivity ─┐   SilaTtsService (سیستم اندروید) ─┐   LocalTtsServer ─┐   │
│  Voices/Lexicon/Settings                          │                     │   │
└───────────────┼───────────────────────────────────┼─────────────────────┘   │
                ▼                                   ▼                     ▼     │
        SynthPipeline (مشترک هر سه ورودی)                                        │
        lexicon → custom G2P → RuleG2p/Ezafe → PersianText.normalize          │
        → SentenceSplitter (BPE-sized pieces)                                 │
                │                                                             │
        ┌───────┴────────┐                                                    │
        ▼                ▼                                                    │
  PhononEngine      OnnxEngine (فقط نسخه کامل)                                 │
  libptts_ffi.so    ORT: text_conditioner/flow_lm_kv/flow_net/                │
  (JNA, Rust)       mimi_decoder (+mimi_encoder برای کلون)                     │
        └───────┬────────┘                                                    │
                ▼  float32 24kHz mono, per-sentence post: cleanStart/trim/    │
                   timeStretch(WSOLA) → AudioTrack | WAV | callback | HTTP    │
└──────────────────────────────────────────────────────────────────────────────┘
```

## تصمیم‌های کلیدی

- **دو نسخه (flavor):** `mini` (فقط Phonon + JNA — APK کوچک) و `full` (+ ONNX Runtime).
  موتور ONNX در سورس `src/full` است و از طریق reflection ساخته می‌شود تا نسخه کوچک
  هیچ وابستگی ORT نداشته باشد.
- **Views خالص، بدون AndroidX/Compose:** APK کوچک‌تر، بیلد سریع‌تر و هسته خالص Java
  قابل تست روی دسکتاپ (همان درسی که از CleanVoice آموختیم).
- **هسته خالص Java** (`persian/`, `audio/`): نرمال‌ساز، بانک واژه، G2P، WAV و DSP
  بدون import اندروید — تست دسکتاپ در `tools/host-test`.
- **مدل داخل APK نیست:** پک‌ها از GitHub Releases دانلود (SHA-256) یا از پوشه محلی وارد
  می‌شوند (`ModelManager`)؛ APK پایه سبک می‌ماند.
- **یک مدل در حافظه:** `EngineManager` یک موتور را نگه می‌دارد؛ خط لوله همه ورودی‌ها
  (UI، سرویس سیستم، سرور) یکی است تا رفتار تلفظ همه‌جا یکسان باشد.
- **سرور بدون وابستگی:** `ServerSocket` خام + CORS روی همه پاسخ‌ها + پیش‌فرض پورت 8765.
- **ابزارک‌ها به‌صورت کد** در صفحات فرعی ساخته می‌شوند تا تنظیمات زیاد (بیش از ۲۵ کلید)
  بدون XML عظیم مدیریت شود؛ صفحه اصلی XML است.
