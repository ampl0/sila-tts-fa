# NOTICE — مجوزها و انتساب

## کد پروژه سیلا (SilaTTS)

MIT — به‌جز اجزای اقتباس‌شده زیر که مجوز خودشان را دارند:

## اجزای اقتباسی در کد

| جزء | منبع | مجوز |
|---|---|---|
| رپر Kotlin فونون (`PhononHandle.kt`) | `gradium-ai/xn-ptts` ‏`android/PhononTTS.kt` | MIT OR Apache-2.0 |
| الگوهای نمونه موتور TTS سیستم (`ModelStore`/`FolderImport`/`PhononService`) | `gradium-ai/xn-ptts` ‏`android/tts-engine`, `android/engine-common` | MIT OR Apache-2.0 |
| جدول‌ها و منطق نرمال‌سازی فارسی (`PersianTables.java`, `PersianText.java`) | دموی رسمی `mehdi-hf/cilla-mini-demo` (`web/persian.js`) برگرفته از `normalize_fa.py` | همان شرایط منبع (دمو) — جدول‌ها داده مرجع‌اند |
| کتابخانه نیتیو `libptts_ffi.so` | `gradium-ai/xn-ptts` ‏(Rust) | MIT OR Apache-2.0 |
| حلقه تولید ONNX (`OnnxPocketCore.java`) | بازنویسی از سورس Kyutai ‏`pocket-tts` روی گراف‌های `nativelda/cilla-*-quantized` | بازنویسی مستقل؛ گراف‌ها CC BY-NC |

متن کامل MIT و Apache-2.0 در فایل‌های LICENSE ریپوهای بالادست موجود است.

## مدل‌ها و صداها (داخل APK نیستند؛ پک دانلودی‌اند)

- **Cilla Mini / Cilla Lite** — mehdi-hf: **CC BY-NC 4.0** (غیرتجاری).
- نسخه‌های ONNX: `nativelda/cilla-mini-quantized`, `nativelda/cilla-lite-quantized` — CC BY-NC 4.0.
- دموی فونون مینی: `mehdi-hf/cilla-mini-demo` (Space استاتیک عمومی).
- صداهای آماده از همان منابع؛ صدای «پریسا» با اجازه گوینده (طبق کارت مدل رسمی).

استفاده تجاری از وزن‌های Cilla نیازمند مجوز رسمی است: https://oncillaai.com/pricing

## کتابخانه‌های وابستگی (زمان اجرا)

- JNA 5.17 (LGPL 2.1) — فقط فراخوانی C
- ONNX Runtime Android 1.20 (MIT) — فقط نسخه کامل

## برچسب خروجی مصنوعی

گفتار تولیدشده با سیلا مصنوعی است. در اشتراک‌گذاری صدای شبیه‌سازی‌شده برچسب مناسب
بگذارید و فقط با اجازه گوینده شبیه‌سازی کنید.
