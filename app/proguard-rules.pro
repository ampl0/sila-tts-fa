# JNA (Phonon FFI) — required by upstream android guide
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn java.awt.**
# Custom Views instantiated from layouts/manifest
-keep class app.sila.tts.ui.** { *; }
# ONNX Runtime (full flavor)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Reflection-created engines (full flavor): R8 must keep these classes AND
# their exact constructors/methods, or Class.forName(...).getConstructor()
# throws NoSuchMethodException at runtime (observed on device, Dec 21).
-keepnames class app.sila.tts.engine.OnnxEngine
-keepnames class app.sila.tts.engine.OnnxG2p
-keep class app.sila.tts.engine.OnnxEngine {
    public <init>(java.io.File, java.lang.String, int);
    public <init>(java.io.File, java.lang.String, int, java.lang.String, boolean);
    public java.lang.String cloneVoice(float[], java.lang.String, java.io.File);
    public java.lang.String backendSummary();
}
-keep class app.sila.tts.engine.OnnxG2p {
    public <init>(java.io.File);
    public java.lang.String pronounceText(java.lang.String);
}
