# API محلی سیلا

سرور HTTP روی خود گوشی اجرا می‌شود (`java.net.ServerSocket`، بدون هیچ وابستگی).
از «تنظیمات > سرور و API محلی» روشنش کنید؛ نشانی روی صفحه تنظیمات نشان داده می‌شود.

```
http://<PHONE-IP>:8765          (پیش‌فرض؛ پورت در تنظیمات قابل تغییر است)
```

همه پاسخ‌ها این هدرها را دارند:

```
Access-Control-Allow-Origin: *
Access-Control-Allow-Methods: GET, POST, OPTIONS
Access-Control-Allow-Headers: Content-Type, Authorization
```

درخواست‌های `OPTIONS` (پیش‌از ارسال مرورگرها) با `204` پاسخ داده می‌شوند؛ پس از هر
صفحه وب در شبکه محلی می‌توانید مستقیم صدا بسازید.

## مسیرها

### `GET /`
رابط وب فارسی سیلا (یک فایل HTML، آفلاین): متن، انتخاب صدا، سرعت، پخش و دریافت WAV.

### `GET /health`
```json
{"status":"ok","app":"SilaTTS","version":"1.0.0","sample_rate":24000,
 "voices":["parisa","voice1","voice2"],"model_installed":true}
```

### `GET /v1/models`
فهرست مدل‌های منطقی سیلا (`sila-mini` و `sila-lite`) با قالب OpenAI.

### `GET /v1/voices`
```json
{"object":"list","data":[{"id":"parisa","object":"voice","name":"پریسا","engine":"phonon","language":"fa","languages":["fa"]}]}
```
`GET /api/voices` هم همان فهرست را به صورت آرایه ساده از شناسه‌ها می‌دهد (سازگار با دموی رسمی Cilla).

### `POST /v1/audio/speech` (سازگار با OpenAI)
درخواست:
```json
{"model":"sila-mini","input":"سلام، حال شما چطور است؟","voice":"parisa","speed":1.0,"response_format":"wav"}
```
- `input` یا `text`: متن فارسی (اگر خالی باشد 400 برمی‌گردد)
- `voice`: شناسه صدا (اختیاری، پیش‌فرض صدای فعال برنامه)
- `speed`: بازه 0.25 تا 4 (با WSOLA و حفظ زیر و بمی)
- `response_format`: ‏`"wav"` (پیش‌فرض) یا `"pcm"` (PCM16 خام 24kHz)
- `temperature` / `temp` و `seed`: اختیاری در همین مسیرها هم کار می‌کنند

پاسخ: فایل صوتی (`audio/wav` یا `audio/pcm`). اگر مدلی نصب نباشد: `503`.

```bash
curl -X POST http://PHONE-IP:8765/v1/audio/speech \
  -H 'Content-Type: application/json' \
  -d '{"input":"سلام دنیا","voice":"voice1","speed":1.1}' --output out.wav
```

### `POST /tts` و `POST /api/speak`
میان‌بُرهای ساده‌تر: ‏`{"text":"…","voice":"parisa","speed":1.0}` و
‏`{"text":"…","voice":"parisa","temp":0.3,"seed":42}` (دومی با دموی رسمی Cilla سازگار است).

### `GET /docs`
صفحه مستندات HTML (با فهرست صداهای نصب‌شده زنده).

## نکته‌ها

- در هر لحظه فقط یک ساخت گفتار اجرا می‌شود (ترتیب درخواست‌ها حفظ می‌شود)؛ صف پشت سر هم انجام می‌شود.
- متن از همان خط لوله برنامه می‌گذرد: بانک واژه → G2P → کسره → نرمال‌ساز → جمله‌به‌جمله.
- برای اجرای کتابخانه‌ها (eos/pipe)، کافی است نشانی پایه را عوض کنید؛ بدنه پاسخ WAV استاندارد 24kHz مونو است.
- حالت «فقط خود گوشی» (127.0.0.1) در تنظیمات: سرور فقط روی گوشی گوش می‌دهد.
