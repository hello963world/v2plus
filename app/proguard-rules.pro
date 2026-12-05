# Rebuilt from a clean-room rewrite; the original shipped with R8 minification.
#
# Release minification is still OFF (isMinifyEnabled = false): the dex is
# 33 MB raw / 10.2 MB in the APK, mostly CameraX + Guava + media3 pulled in
# transitively, so R8 is the biggest remaining size win after per-ABI
# splits. Measured 2026-12-05 with these rules + manifest keeps + AAR
# consumer rules on the real inputs: R8 output is a single 4,263,944-byte
# dex (~1.79 MB compressed), saving ~8.45 MB in the APK. These keep rules
# are prepared so enabling it is a one-line change
# (isMinifyEnabled = true + isShrinkResources = true, and D8 -> R8 in the
# manual sandbox pipeline), but it must only ship after an on-device test
# of connect/subscription/QR/per-app flows, because several layers below
# are reached reflectively or from native code.
#
# Keep the gomobile bindings and the Java-serialization model classes intact.
-keep class io.nekohasekai.** { *; }
-keep class go.** { *; }
-keep class com.hamkar.v2plus.types.** { *; }

# Java Serialization (MMKV-stored models use exact field names +
# serialVersionUID; renaming breaks stored data across updates).
-keep class * implements java.io.Serializable { *; }
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    !static !transient <fields>;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# Gson models are parsed reflectively by field name.
-keep class com.google.gson.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keepattributes AnnotationDefault

# MMKV native bridge and the vendored FABProgressCircle view
# (referenced from layouts by fully-qualified name).
-keep class com.tencent.mmkv.** { *; }
-keep class com.github.jorgecastilloprz.** { *; }
