# Rebuilt from a clean-room rewrite; the original shipped with R8 minification.
# Keep the gomobile bindings and the Java-serialization model classes intact if
# release minification is ever enabled.
-keep class io.nekohasekai.** { *; }
-keep class go.** { *; }
-keep class com.hamkar.v2plus.types.** { *; }
