# سیلا — SilaTTS

**صدای فارسی روی گوشی شما؛ آفلاین، سریع و خصوصی.**
A tiny, fast, fully-offline Persian text-to-speech app for Android, built on
[mehdi-hf](https://huggingface.co/mehdi-hf)'s **Cilla Mini (18M)** and
**Cilla Lite (100M)** models, with the official Gradium **Phonon** runtime
for the fastest path and an **ONNX** engine for voice cloning and Lite.

> مدل‌ها را می‌توانید از صفحه [Releases](https://github.com/ampl0/sila-tts-fa/releases)
> بگیرید (پک‌های جداگانه، با بررسی SHA-256 داخل برنامه) یا از پوشه محلی وارد کنید.
> وزن‌های Cilla تحت مجوز **CC BY-NC 4.0** (غیرتجاری) هستند؛ کد سیلا MIT است.


<p align="center">
  <img src="docs/screenshots/main.jpg" width="320" alt="صفحه اصلی سیلا — گفتار فارسی روی گوشی">
</p>
<p align="center"><sub>صفحه اصلی سیلا (اجرای واقعی روی دستگاه مجازی PenguDroid) — اسکرین‌شات کامل در <code>docs/test-evidence/</code></sub></p>

<p align="center">
  <img src="docs/screenshots/models-dialog.jpg" width="300" alt="مدیریت مدل‌ها — همه پک‌ها با وضعیت نصب">
  &nbsp;
  <img src="docs/screenshots/settings-features.jpg" width="300" alt="تنظیمات — قابلیت‌های اضافی">
</p>
<p align="center"><sub>راست: مدیریت مدل‌ها (مینی فونون/ONNX، لایت ONNX، صداهای اضافه — با دانلود/حذف/خروجی ZIP) • چپ: تنظیمات و قابلیت‌های اضافی</sub></p>

---

## چرا سیلا؟

| | |
|---|---|
| **کاملاً آفلاین** | گفتار روی خود گوشی ساخته می‌شود؛ هیچ متنی به سرور ابری نمی‌رود |
| **سریع و سبک** | دو موتور: Phonon (بومی Rust، جریانی) و ONNX INT8/INT4؛ نُخ پردازش قابل تنظیم، مدل انتخابی Mini/Lite |
| **فارسیِ درست** | نرمال‌ساز رسمی Cilla (اعداد به حروف، نیم‌فاصله، علائم) + بانک واژه شخصی + قواعد G2P + کسره اضافه |
| **شبیه‌سازی صدا** | ضبط در برنامه یا وارد کردن فایل صوتی → ساخت صدای شخصی روی گوشی (موتور ONNX) |
| **صدای سیستم** | در تنظیمات اندروید به‌عنوان موتور گفتار فارسی انتخابش کنید (TalkBack، کتاب‌خوان…) |
| **سرور و API محلی** | API سازگار با OpenAI روی شبکه محلی + رابط وب فارسی + هدر CORS برای همه |
| **قابلیت‌های قابل خاموش/روشن** | در «تنظیمات > قابلیت‌های اضافی» هر ویژگی جدا کنترل می‌شود |

## نصب سریع

1. APK مناسب گوشی را از [Releases](https://github.com/ampl0/sila-tts-fa/releases) بگیرید:
   - `sila-mini-*-arm64-v8a-release.apk` — نسخه کوچک (موتور فونون، بدون ONNX)
   - `sila-full-*-arm64-v8a-release.apk` — نسخه کامل (+ ONNX و شبیه‌سازی صدا)
2. برنامه را باز کنید و روی صفحه اصلی **«دانلود مدل مینی (فونون)»** بزنید (~۱۰۸ مگابایت، یک‌بار).
   یا مدل را از پوشه‌ای در گوشی وارد کنید (دکمه «مدل محلی / پوشه»).
3. متن فارسی بنویسید و **پخش گفتار** را بزنید. تمام!

برای صدای سیستم: در برنامه به «تنظیمات > موتور گفتار سیستم» بروید یا در اندروید:
**تنظیمات > دسترسی‌پذیری > خروجی صدا > سیلا**.

## API محلی

در «تنظیمات > سرور و API محلی» سرور را روشن کنید؛ آدرس روی شبکه محلی نمایش داده می‌شود:

```bash
curl -X POST http://PHONE-IP:8765/v1/audio/speech \
  -H 'Content-Type: application/json' \
  -d '{"model":"sila-mini","input":"سلام، حال شما چطور است؟","voice":"parisa","speed":1.0,"response_format":"wav"}' \
  --output speech.wav
```

رابط وب: `http://PHONE-IP:8765` — مستندات کامل: [`docs/API.md`](docs/API.md)

## صداها

پریسا، صدای زن ۱، صدای مرد ۲ (فونون) و با پک ONNX ده‌ها صدای آماده دیگر +
صدای شخصی خودتان. فهرست کامل و راهنمای شبیه‌سازی: [`docs/VOICE-CLONING.md`](docs/VOICE-CLONING.md)

## تلفظ دلخواه (بانک واژه / G2P / کسره)

- **بانک واژه**: «نیویورک» ← «نیویورک سیتی» — از منوی «بانک واژه و G2P» (ورود CSV/JSON هم هست)
- **کسره اضافه خودکار**: خانه دوست ← خانه‌ی دوست (کلید جدا در تنظیمات)
- **مدل G2P سفارشی ONNX**: پوشه `files/g2p` با قرارداد [`docs/G2P-AND-LEXICON.md`](docs/G2P-AND-LEXICON.md)

جزئیات: [docs/G2P-AND-LEXICON.md](docs/G2P-AND-LEXICON.md)

## ساخت از سورس

```bash
# 1) کتابخانه بومی فونون (Rust + NDK) — یک‌بار
export ANDROID_NDK_HOME=/path/to/ndk
bash tools/build-phonon.sh

# 2) ساخت APKها
./gradlew assembleMiniRelease assembleFullRelease
# خروجی: app/build/outputs/apk/{mini,full}/release/*-release.apk (پک‌های per-ABI)

# 3) (اختیاری) پک‌های مدل برای انتشار
python3 tools/make_model_packs.py --src-miniphonon … --src-minionnx … --out dist/
```

راهنمای گام‌به‌گام بازتولید برای ایجنت‌ها و توسعه‌دهندگان:
[`docs/AI-REPRODUCE-GUIDE.md`](docs/AI-REPRODUCE-GUIDE.md)

## مستندات

- [سفر پروژه (چطور ساخته شد)](docs/PROJECT-JOURNEY.md)
- [ایده و فرایند](docs/IDEA-AND-PROCESS.md)
- [معماری](docs/ARCHITECTURE.md)
- [کارت مدل‌ها و منابع](docs/MODEL-CARDS.md)
- [مستندات API](docs/API.md)
- [تست‌ها و نتایج اندازه‌گیری](docs/TESTING.md)
- [دام‌های تکراری و درس‌ها (چرا باگ‌های واقعی از تست رد شدند)](docs/PITFALLS-AND-LESSONS.md)
- [عملکرد روی گوشی](docs/DEVICE-PERFORMANCE.md)
- [بهینه‌سازی سرعت و شتاب سخت‌افزاری (CPU/GPU/NPU، سامسونگ/شیائومی)](docs/PERFORMANCE.md)
- [مجوزها و انتساب](NOTICE.md)

## مجوزها

- کد سیلا: MIT (به‌جز فایل‌های اقتباس‌شده با انتساب در NOTICE.md)
- وزن‌های Cilla Mini/Lite و صداها: **CC BY-NC 4.0** — غیرتجاری؛ تجاری از oncillaai.com
- موتور Phonon: MIT OR Apache-2.0 (Gradium)

خروجی گفتار سیلا مصنوعی است؛ در صدای شبیه‌سازی‌شده برچسب «مصنوعی» بگذارید و فقط با اجازه گوینده شبیه‌سازی کنید.

---
*English summary: SilaTTS is a tiny offline Persian TTS Android app (Cilla Mini/Lite via Phonon
native and ONNX engines), with a system TTS service, on-device voice cloning, a personal
pronunciation word-bank + G2P/ezafe controls, and a local OpenAI-compatible HTTP API with a
Persian web UI. Code MIT; model weights CC BY-NC 4.0.*
