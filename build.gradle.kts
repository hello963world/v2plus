// Top-level build file — modernized toolchain (see REBUILD_NOTES.md):
// AGP 9.4.1 / Gradle 9.8.1 / Kotlin 2.5.0, compileSdk 37, minSdk 26.
//
// AGP 9 has built-in Kotlin support: the org.jetbrains.kotlin.android
// plugin is no longer applied in the app module. The Kotlin version is
// pinned to 2.5.0 (the newest KGP fully supported by AGP 9.4) through
// the buildscript classpath below.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.4.1" apply false
}
