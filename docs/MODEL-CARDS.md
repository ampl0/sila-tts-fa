# کارت مدل‌ها — Cilla Mini و Cilla Lite

منبع اصلی هر دو مدل: **mehdi-hf** روی Hugging Face (بر پایه Pocket TTS از Kyutai).

| | Cilla Mini | Cilla Lite |
|---|---|---|
| پارامترهای تولید | 18.2M (15.6M flow-LM ‏+ 2.6M Mimi decoder) | 100M |
| نرخ نمونه‌برداری | 24 kHz مونو | 24 kHz مونو |
| زبان | فارسی (fa) | فارسی (fa) |
| موتور سیلا | Phonon (پیشنهادی) و ONNX | ONNX |
| لایسنس | CC BY-NC 4.0 | CC BY-NC 4.0 |

## منابع رسمی

- **مینی / لایت اصلی (گِیت‌شده روی HF):** `mehdi-hf/cilla-mini` و `mehdi-hf/cilla-lite` —
  فقط با حساب HF و پذیرش شرایط دانلود می‌شوند؛ ما آن‌ها را در GitHub بازنشر نمی‌کنیم.
- **دموی مرورگری مینی (عمومی، استاتیک):** `mehdi-hf/cilla-mini-demo` — فایل‌های
  `model/` همان چیدمان Phonon هستند و منبع پک «مینی فونون» سیلا از همین‌جاست.
- **نسخه‌های ONNX کوانتایز شده (عمومی):** `nativelda/cilla-mini-quantized` و
  `nativelda/cilla-lite-quantized` — منبع پک‌های ONNX (INT8) و صداهای اضافه.
- **G2P:** `mehdi-hf/persian-g2p-tiny` (ByT5) — برای مدل G2P سفارشی؛ قرارداد سیلا در
  [G2P-AND-LEXICON.md](G2P-AND-LEXICON.md).

## پک‌های سیلا روی GitHub Releases

| فایل | محتوا | اندازه تقریبی |
|---|---|---|
| `sila-mini-phonon.zip` | پوشه مدل Phonon (config + tokenizer + model.safetensors + ‏۳ صدا) | ~108 MB |
| `sila-mini-onnx-int8.zip` | گراف‌های ONNX مینی INT8 + ثابت‌ها + توکنایزر + ۳ صدا | ~125 MB |
| `sila-lite-onnx-int8.zip` | گراف‌های ONNX لایت INT8 + ثابت‌ها + توکنایزر + ۳ صدا | ~300 MB |
| `sila-voices-extra.zip` | ۲۰ صدای آماده اضافه (‏.emb.bin) برای ONNX مینی/لایت | ~2 MB |

ساخت این پک‌ها: `tools/make_model_packs.py` (هش SHA-256 هر فایل در `SHA256SUMS.txt` و
داخل برنامه در `PackCatalog.kt` بررسی می‌شود).

## نکته‌های فنی مدل (از مستندات رسمی)

- متن را **جمله‌به‌جمله** بدهید؛ متن طولانی یک‌جا واژه تکرار یا حذف می‌کند.
- فقط خط فارسی خوانده می‌شود؛ واژه لاتین/ایموجی حذف می‌شود — از بانک واژه برای نام‌های خارجی استفاده کنید.
- صدای نمونه باید کامل و در انتها با مکث تمام شود (۳ تا ۱۰ ثانیه، جای ساکت).
- خطای کسره در واژه‌های نادر ممکن است رخ دهد (ارزیابی رسمی: WER روی ضبط واقعی ۱۰٫۴٪، CER ‏۳٫۹٪).
- استفاده تجاری: مجوز رسمی از [oncillaai.com/pricing](https://oncillaai.com/pricing/).

## وارد کردن مدل دستی

هر پوشه‌ای با این فایل‌ها کار می‌کند (از دکمه «مدل محلی / پوشه» در صفحه اصلی):

**فونون:** ‏`config.json`، `tokenizer.json`، `model.safetensors` (یا `model.q8.gguf`) و پوشه `voices/*.safetensors` (اختیاری)

**ONNX:** پوشه `onnx-int8/` (یا `int4`/`fp16`/`fp32`) با `flow_lm_kv.onnx`, `flow_lm.onnx`,
`flow_net.onnx`, `mimi_decoder.onnx`, `mimi_encoder.onnx`, `text_conditioner.onnx` به‌علاوه
`tts_constants.bin` و `tokenizer.json` در ریشه پک و `voices/*.emb.bin`.

پک‌های ZIP سایت‌های دیگر را هم می‌توانید با گزینه «فایل ZIP پک مدل» وارد کنید.
