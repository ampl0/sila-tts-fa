# راهنمای بازتولید برای ایجنت هوش مصنوعی / توسعه‌دهنده

هدف: بازسازی سیلا از صفر در یک کانتینر لینوکسی (≥۱۰GB دیسک، ۲ هسته کافی است، اینترنت لازم).

قاعده طلایی (از تجربه CleanVoice): **ارزان‌ترین تست اول** — تست دسکتاپ ← استاتیک →
بیلد APK ← اجرای headless. هرگز برای فهمیدن یک نماد، دستگاه مجازی بوت نکنید.
توکن‌ها را با اسم ارجاع دهید (`$GH_TOKEN`)، هیچ‌وقت چاپ/کامیت نکنید.

## ۱. آماده‌سازی محیط

```bash
# Android SDK (بدون اندروید استودیو)
mkdir -p sdk/cmdline-tools && cd sdk/cmdline-tools
curl -sL -o /tmp/cmdtools.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
unzip -qo /tmp/cmdtools.zip && mv cmdline-tools latest && cd ../..
export ANDROID_HOME=$PWD/sdk
yes | sdk/cmdline-tools/latest/bin/sdkmanager --licenses >/dev/null
sdk/cmdline-tools/latest/bin/sdkmanager "platform-tools" "platforms;android-34" "build-tools;34.0.0" "ndk;27.2.12479018"
printf 'sdk.dir=%s/sdk\n' "$PWD" > local.properties

# Gradle 8.7
curl -sL -o /tmp/gradle.zip https://services.gradle.org/distributions/gradle-8.7-bin.zip
unzip -qo /tmp/gradle.zip -d /tmp/gradle-dist
/tmp/gradle-dist/gradle-8.7/bin/gradle wrapper --gradle-version 8.7 --distribution-type bin
```

## ۲. کتابخانه بومی فونون (یک‌بار، ~۱۰-۲۰ دقیقه)

```bash
curl -sSf https://sh.rustup.rs | sh -s -- -y --profile minimal
export PATH="$HOME/.cargo/bin:$PATH"
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk
export ANDROID_NDK_HOME=$PWD/sdk/ndk/27.2.12479018
bash tools/build-phonon.sh        # خروجی: app/src/main/jniLibs/{arm64-v8a,x86_64}/libptts_ffi.so
```

## ۳. تست‌های هسته (بدون اندروید، چند ثانیه)

```bash
mkdir -p /tmp/hostcheck/classes
javac -d /tmp/hostcheck/classes app/src/main/java/app/sila/tts/persian/*.java app/src/main/java/app/sila/tts/audio/*.java
javac -cp /tmp/hostcheck/classes -d /tmp/hostcheck/classes tools/host-test/TestMain.java
java -cp /tmp/hostcheck/classes TestMain     # انتظار: RESULT passed=25 failed=0
# (تست تفاضلی نرمال‌ساز با corpus.tsv در /tmp کار می‌کند؛ بدون آن فقط آن یک مورد SKIP می‌شود)
```

## ۴. تست دسکتاپ مدل فونون (اختیاری ولی توصیه‌شده)

```bash
curl -sL -o /tmp/ptts.tar.gz https://github.com/gradium-ai/xn-ptts/releases/download/v0.9.0/ptts-0.9.0-x86_64-unknown-linux-gnu.tar.gz
mkdir -p /tmp/ptts-cli && tar xzf /tmp/ptts.tar.gz -C /tmp/ptts-cli
B=https://huggingface.co/spaces/mehdi-hf/cilla-mini-demo/resolve/main
mkdir -p /tmp/mini/model/voices
curl -sL -o /tmp/mini/model/config.json        $B/model/config.json
curl -sL -o /tmp/mini/model/tokenizer.json     $B/model/tokenizer.json
curl -sL -o /tmp/mini/model/model.safetensors $B/model/model.safetensors
for v in parisa voice1 voice2; do curl -sL -o /tmp/mini/model/voices/$v.safetensors $B/model/voices/$v.safetensors; done
/tmp/ptts-cli/ptts-0.9.0-x86_64-unknown-linux-gnu/ptts --model /tmp/mini/model --lang none \
  --voice parisa --threads 2 -o /tmp/hello.wav "سلام، حال شما چطور است؟"
```

## ۵. تست موتور ONNX روی دسکتاپ

```bash
curl -sL -o /tmp/ort.jar https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.20.0/onnxruntime-1.20.0.jar
B=https://huggingface.co/nativelda/cilla-mini-quantized/resolve/main
mkdir -p /tmp/minionnx/voices; cd /tmp/minionnx
for f in flow_lm flow_lm_kv flow_net mimi_decoder mimi_encoder text_conditioner; do curl -sL -o $f.onnx $B/onnx-int8/$f.onnx; done
curl -sL -o tts_constants.bin $B/tts_constants.bin
curl -sL -o voices/parisa.emb.bin $B/precomputed-voices/parisa.emb.bin
cd -  # برگشت به ریشه پروژه
javac -cp /tmp/ort.jar -d /tmp/hostcheck/onnx-classes \
  app/src/full/java/app/sila/tts/engine/OnnxPocketCore.java tools/host-test/OnnxHostTest.java
java -cp /tmp/hostcheck/onnx-classes:/tmp/ort.jar OnnxHostTest /tmp/minionnx /tmp/minionnx \
  /tmp/minionnx/voices/parisa.emb.bin "1380,4000,140,163,1284,121,4001,3999" 42 /tmp/onnx-host.wav
# انتظار: ONNX_HOST_PASS (صدای ~۱٫۸ ثانیه‌ای)
```

## ۶. بیلد APK

```bash
./gradlew assembleMiniRelease assembleFullRelease --console=plain
# انتظار: app/build/outputs/apk/{mini,full}/release/app-*-arm64-v8a-release.apk
#         و نسخه x86_64 برای شبیه‌ساز
```

## ۷. پک‌های مدل و انتشار

```bash
python3 tools/make_model_packs.py --src-miniphonon /tmp/mini --src-minionnx /tmp/minionnx \
    --src-liteonnx /tmp/liteonnx --src-voices /tmp/voices-extra --out dist/
# هش‌های SHA256 را در app/.../PackCatalog.kt جایگزین کنید، کامیت و تگ v1.0.0 بزنید:
git tag v1.0.0 && git push origin main v1.0.0   # CI بقیه را می‌سازد و به Release وصله می‌کند
```

## ساختار پروژه برای بازتولید از روی توضیح

`namespace app.sila.tts`، minSdk 26، target/compile 34، Java 17، بدون AndroidX؛
وابستگی‌ها فقط JNA ‏`5.17.0@aar` و (فقط flavor کامل) ORT ‏`1.20.0`. هسته در `persian/` و
`audio/` خالص Java است؛ UI با Views و XML؛ سرویس سیستم در `service/SilaTtsService.kt`؛
سرور در `server/LocalTtsServer.kt`.
