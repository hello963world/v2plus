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
                enableV1Signing = true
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
        versionCode = 2
        versionName = "1.1.0"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            if (releaseKeystoreOk) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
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

    // The recovered libv2ray.so is shipped as a prebuilt jniLib (both
    // ABIs); libmmkv.so comes from the MMKV AAR below — do not
    // duplicate it. Legacy packaging (compressed .so, extracted at
    // install) is kept deliberately: uncompressed storage would grow
    // the APK from ~47 MB to ~124 MB because the Go core is ~111 MB
    // across both ABIs. 16 KB page-size compatibility is provided by
    // the ELF LOAD alignment of the .so files (both are 0x4000 after
    // the MMKV update), not by APK storage alignment.
    packaging {
        jniLibs {
            useLegacyPackaging = true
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
}
