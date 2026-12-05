plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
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
    compileSdk = 34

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
        minSdk = 21
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    // The recovered libv2ray.so is shipped as a prebuilt jniLib (both ABIs).
    // libmmkv.so comes from the MMKV AAR dependency below — do not duplicate it.
    packaging {
        jniLibs {
            useLegacyPackaging = true // == extractNativeLibs=true in the original
        }
    }
}

dependencies {
    // Versions recovered from META-INF/*.version files in the original APK.
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.fragment:fragment-ktx:1.3.6")
    implementation("androidx.activity:activity-ktx:1.8.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("androidx.drawerlayout:drawerlayout:1.1.1")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.viewpager2:viewpager2:1.1.0-beta02")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.1")
    implementation("androidx.camera:camera-core:1.0.0-beta07")
    implementation("androidx.camera:camera-camera2:1.0.0-beta07")
    implementation("androidx.camera:camera-lifecycle:1.0.0-beta07")
    implementation("androidx.camera:camera-view:1.0.0-alpha14")

    // Exact versions of these three were not recorded in the APK; the closest
    // contemporary releases are used (see REBUILD_NOTES.md).
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("com.tencent:mmkv:1.3.7")
    implementation("com.google.zxing:core:3.5.3")

    // FABProgressCircle is vendored in-source (com.github.jorgecastilloprz):
    // the JitPack artifact is no longer published. See REBUILD_NOTES.md.
}
