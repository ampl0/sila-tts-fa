# JNA (Phonon FFI) — required by upstream android guide
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn java.awt.**
# Custom Views instantiated from layouts/manifest
-keep class app.sila.tts.ui.** { *; }
# ONNX Runtime (full flavor)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
