plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.sila.tts"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.sila.tts"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
        // Phonon ships arm64-v8a + x86_64 only; the ABI splits below (no universal APK)
        // already keep 32-bit devices from installing a matching split.
    }

    flavorDimensions += "engine"
    productFlavors {
        // Tiny APK: Phonon native engine only (JNA + libptts_ffi.so). No model inside (~110 MB pack downloads).
        create("mini") {
            dimension = "engine"
        }
        // Full APK: + ONNX Runtime (Pocket-TTS graphs: Mini/Lite INT8/INT4, on-device WAV voice cloning).
        create("full") {
            dimension = "engine"
            applicationIdSuffix = ".full"
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        resources.excludes += "META-INF/*.kotlin_module"
    }
}

dependencies {
    implementation("net.java.dev.jna:jna:5.17.0@aar")
    add("fullImplementation", "com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
}
