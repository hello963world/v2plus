plugins {
    id("com.android.application")
    // No org.jetbrains.kotlin.android: AGP 9 provides built-in Kotlin
    // support, with the KGP version pinned in the root build file.
}

// Release signing — the owner's keystore, following his project-hub
// pattern: the keystore and its password file live at the project root,
// both passwords are read from wetasks-keystore.pw (trimmed), and neither
// file is committed (see .gitignore). The release signing config is only
// wired up when both files exist, so a fresh clone still builds unsigned.
val releaseKeystoreFile = rootProject.file("wetasks-release.jks")
val releaseKeystorePwFile = rootProject.file("wetasks-keystore.pw")
val releaseKeystoreOk = releaseKeystoreFile.exists() && releaseKeystorePwFile.exists()

android {
    namespace = "com.hamkar.v2plus"
    compileSdk = 37

    if (releaseKeystoreOk) {
        signingConfigs {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseKeystorePwFile.readText().trim()
                keyAlias = "wetasks"
                keyPassword = releaseKeystorePwFile.readText().trim()
                // minSdk 26: v2+ signing is sufficient (v1/JAR signing
                // is only needed below API 24) and dropping it removes
                // ~92 KB of META-INF signature files from the APK.
                // The manual sandbox pipeline should likewise sign
                // with --v1-signing false.
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    defaultConfig {
        applicationId = "com.hamkar.v2plus"
        // Android 8.0+ — the owner's compatibility floor. Every
        // dependency below still supports minSdk <= 26 (verified
        // against each AAR's manifest; the highest is 24).
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.2.4"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        // The app UI is English (Persian strings are hardcoded
        // toasts, not resources); library AARs otherwise pull in
        // ~85 locales. Keeping en+fa (fa for library dialogs on
        // Persian-locale devices) shrinks resources.arsc from
        // 1,387,460 to 797,408 bytes (measured with aapt2 link
        // -c en,fa on the 1.2.1 inputs). The manual sandbox
        // pipeline should pass the same -c en,fa to aapt2 link.
        resConfigs("en", "fa")
    }

    // Per-ABI split APKs in addition to the universal APK. The Go
    // core is ~25 MB compressed per ABI, so an arm64 split is
    // ~38 MB instead of the ~64 MB universal. universalApk stays
    // enabled and MUST keep being published as the canonical
    // V2PLUS-<version>.apk release asset: the in-app updater
    // prefers that exact name (AppUpdateLogic), so it keeps
    // downloading the universal build. Suggested split asset
    // names: V2PLUS-<version>-arm64-v8a.apk /
    // V2PLUS-<version>-armeabi-v7a.apk for manual downloads.
    // Do not drop the universal APK until the updater learns to
    // select an asset by device ABI.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    buildTypes {
        release {
            if (releaseKeystoreOk) {
                signingConfig = signingConfigs.getByName("release")
            }
            // R8 minification + resource shrinking. The dex was
            // 33 MB raw / ~10.2 MB in the APK (mostly CameraX +
            // Guava + media3 transitives); R8 cuts it to a single
            // ~4.3 MB dex (~1.8 MB compressed). Keep rules in
            // proguard-rules.pro cover the gomobile JNI bindings,
            // Java-serialization/Gson models, MMKV and manifest
            // components; flag/Lucide drawables are referenced via
            // R constants (no getIdentifier), so shrinking is safe.
            // The manual sandbox pipeline must run script/r8-dex.py
            // instead of D8 to match. Device-test connect /
            // subscription / QR / per-app / updater flows on the
            // first minified release (checklist in proguard-rules.pro).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        viewBinding = true
    }

    // Java 17 is the highest language level that is safe for Android:
    // higher bytecode risks D8/desugaring incompatibilities and JDK
    // APIs that ART does not provide, with no benefit at minSdk 26.
    // The build itself runs on JDK 21 LTS.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The Go core (sing-box v1.14.7 + xray-core v26.11.9, built with
    // Go 1.27.4 from the source in core/) ships as app/libs/libv2ray.aar
    // carrying the gomobile bindings (io.nekohasekai.libbox/libv2ray)
    // and libv2ray.so for both ABIs; the same .so files are also in
    // jniLibs for the manual sandbox build pipeline, hence pickFirsts.
    // libmmkv.so comes from the MMKV AAR below — do not duplicate it.
    // Legacy packaging (compressed .so, extracted at install) is kept
    // deliberately: uncompressed storage would more than double the APK
    // because the Go core is ~150 MB across both ABIs. 16 KB page-size
    // compatibility is provided by the ELF LOAD alignment of the arm64
    // .so files (0x4000), not by APK storage alignment.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            pickFirsts += setOf(
                "lib/arm64-v8a/libv2ray.so",
                "lib/armeabi-v7a/libv2ray.so",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Newest stable releases that still support minSdk 26
    // (see REBUILD_NOTES.md for the full before/after table).
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.fragment:fragment-ktx:1.9.1")
    implementation("androidx.activity:activity-ktx:1.13.0")
    // preference-ktx and cardview have no newer stable release.
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("androidx.drawerlayout:drawerlayout:1.2.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.camera:camera-core:1.7.0")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")

    implementation("com.google.code.gson:gson:2.15.0")
    // MMKV stays on the 1.3.x line deliberately: 2.x dropped
    // armeabi-v7a, which would crash 32-bit Android 8 devices.
    // 1.3.16 is the newest release shipping v7a, and its arm64
    // libmmkv.so is 16 KB page-aligned.
    implementation("com.tencent:mmkv:1.3.16")
    implementation("com.google.zxing:core:3.5.4")

    // FABProgressCircle is vendored in-source (com.github.jorgecastilloprz):
    // the JitPack artifact is no longer published. See REBUILD_NOTES.md.

    // Go core: gomobile bindings + libv2ray.so (both ABIs), built from
    // core/ with Go 1.27.4 / sing-box v1.14.7 / xray-core v26.11.9.
    implementation(files("libs/libv2ray.aar"))

    // JVM unit tests (in-app updater version/JSON logic).
    testImplementation("junit:junit:4.13.2")
}
