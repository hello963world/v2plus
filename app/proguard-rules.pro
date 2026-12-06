# R8 keep rules for V2PLUS release builds.
#
# Minification + resource shrinking are ON (isMinifyEnabled /
# isShrinkResources in app/build.gradle.kts; the manual sandbox pipeline
# runs the same rules through script/r8-dex.py instead of D8).
# Connect on the new core is device-confirmed (v1.2.3, Redmi Note 14),
# which was the gate for enabling this. Still device-test the flows in
# the checklist at the bottom after the first minified release.
#
# Why each rule exists (audited 2026-12-05 against reflection /
# serialization / native / layout references in app/src):
#  - No Class.forName / java.lang.reflect use in app code.
#  - Java Serialization models live in com.hamkar.v2plus.types.**
#    (ServerConfig, WarpConfig, InstalledAppSerialized) with exact
#    serialVersionUIDs; stored MMKV blobs must stay readable.
#  - Gson models (CountryConf/OutboundEntry, @SerializedName) are in
#    the same types package; parsing is reflective by field name.
#  - gomobile bindings (io.nekohasekai.libbox/libv2ray, go.*) are
#    called from native libv2ray.so via JNI by exact name.
#  - MMKV has a native bridge; FABProgressCircle is referenced from
#    layouts by fully-qualified name.
#  - Flag drawables (region_icon_*) and Lucide icons are referenced
#    via R.drawable constants / layouts / menus, never by
#    getIdentifier name lookup, so resource shrinking is safe.

# --- gomobile bindings (JNI by exact name from libv2ray.so) ---
-keep class io.nekohasekai.** { *; }
-keep class go.** { *; }

# --- App models: Java Serialization + Gson, exact names/fields ---
-keep class com.hamkar.v2plus.types.** { *; }

# Java Serialization generally (stored blobs across updates).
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

# --- Parcelable CREATOR (framework-reflective lookup) ---
# v1.2.10-beta.2 device crash (Redmi Note 14, on activity restore):
#   android.os.BadParcelableException: Parcelable protocol requires a
#   Parcelable.Creator object called CREATOR on class u61
# u61 = com.google.android.material.navigation.NavigationBarView$SavedState.
# The framework restores view state by looking up the public static
# CREATOR field REFLECTIVELY (Class.getField walks superclasses); no
# code references it statically, so R8 tree-shook it: in the beta.2
# mapping, androidx.customview.view.AbsSavedState (the class that
# declares CREATOR for every Material/AppCompat widget SavedState)
# has NO CREATOR field at all. AGP normally prevents this with its
# bundled default rules (proguard-android.txt); the manual pipeline
# merges only this file + AAR consumer rules, and neither contained
# the rule — Material's own consumer rules do not keep CREATOR.
# The fix is the standard AGP rule set, not a per-class hack: pin the
# CREATOR field NAME on every Parcelable implementor. The classes
# themselves may still be renamed (the obfuscated name is what gets
# written into the parcel at save time and read back on restore).
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
# Defense in depth for the exact crash class: every Material/AppCompat
# widget SavedState (NavigationBarView$SavedState,
# NavigationView$SavedState, Toolbar$SavedState, ...) extends
# AbsSavedState, and each of those classes declares its OWN static
# CREATOR in source — all of them were stripped in beta.2. The general
# rule above covers them (they all implement Parcelable through
# AbsSavedState); this pins the base class explicitly so a future edit
# to the general rule cannot silently reopen this crash.
-keepclassmembers class androidx.customview.view.AbsSavedState {
    public static final ** CREATOR;
}
# Regression gate: script/dex-check.py (mandatory post-build check)
# verifies, via the build mapping, that every *$SavedState class and
# AbsSavedState still resolve a static CREATOR field in the dex, and
# fails the build if this regresses.

# --- Gson (reflective field access) ---
-keep class com.google.gson.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keepattributes AnnotationDefault
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# --- Native bridges / layout-referenced custom view ---
-keep class com.tencent.mmkv.** { *; }
-keep class com.github.jorgecastilloprz.** { *; }

# --- Manifest components + providers ---
# AGP generates these keeps from the manifest automatically; they are
# spelled out so the manual pipeline (script/r8-dex.py, no AGP) is
# safe with this file alone. Keep this list in sync with
# AndroidManifest.xml (app components) — library components such as
# FileProvider / InitializationProvider / ProfileInstallReceiver /
# CameraX MetadataHolderService come from merged library manifests.
-keep class com.hamkar.v2plus.MainApplication { *; }
-keep class com.hamkar.v2plus.ui.MainActivity { *; }
-keep class com.hamkar.v2plus.ui.SettingsActivity { *; }
-keep class com.hamkar.v2plus.ui.EditTokenActivity { *; }
-keep class com.hamkar.v2plus.ui.QrCodeActivity { *; }
-keep class com.hamkar.v2plus.ui.PerAppTunnelingActivity { *; }
-keep class com.hamkar.v2plus.ui.LogActivity { *; }
-keep class com.hamkar.v2plus.bg.VPNService { *; }
-keep class com.hamkar.v2plus.bg.QSTileService { *; }
-keep class com.hamkar.v2plus.bg.UpgradeReceiver { *; }
-keep class androidx.core.content.FileProvider { *; }
-keep class androidx.startup.InitializationProvider { *; }
-keep class androidx.profileinstaller.ProfileInstallReceiver { *; }
-keep class androidx.camera.core.impl.MetadataHolderService { *; }

# --- Enums (values()/valueOf() may be reached reflectively) ---
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Optional compile-only classes of androidx.window (foldable OEM
# extensions, provided by the framework/OEM at runtime and accessed
# behind guards); R8 otherwise fails the build on the missing classes.
-dontwarn androidx.window.extensions.**
-dontwarn androidx.window.sidecar.**

# Kotlin metadata / coroutines: consumer rules from the AARs cover
# these in both Gradle and the manual pipeline; keep the attributes
# R8 needs to honor them, plus line numbers for readable crash logs.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Device-test checklist for the first minified release:
# connect (sing-box / xray / Warp), subscription update + ping,
# Auto Connect, kill-switch drop/reconnect, per-app tunneling,
# QR import (camera + gallery), clipboard/deep-link import,
# notification Disconnect/Stop, QS tile, in-app updater install,
# Logs copy report, stored servers/settings survive the update.

# --- AGP/aapt2-generated keeps (manual pipeline has no AGP!) ---
# v1.2.5 launch crash: R8 renamed/tree-shook layout custom-view classes
# (DrawerLayout->gu, RecyclerView->ur0, ConstraintLayout/AppBarLayout/
# MaterialToolbar/MaterialCardView/FloatingActionButton removed entirely)
# because nothing in code referenced them by name; LayoutInflater looks
# them up by FQCN from binary XML -> InflateException on first screen.
# AGP normally generates these keeps from layouts/manifest; spelled out
# here so script/r8-dex.py is safe with this file alone.
-keep public class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
-keep class * extends androidx.coordinatorlayout.widget.CoordinatorLayout$Behavior {
    public <init>();
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keep class * extends androidx.recyclerview.widget.RecyclerView$LayoutManager {
    public <init>();
    public <init>(android.content.Context, android.util.AttributeSet, int, int);
}
-keep class * extends androidx.preference.Preference {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
    public <init>(android.content.Context, android.util.AttributeSet, int, int);
}
-keep class * extends androidx.fragment.app.Fragment {
    public <init>();
}
# View inflaters are named by theme attribute strings, instantiated
# reflectively by AppCompatDelegate.
-keep class androidx.appcompat.app.AppCompatViewInflater { *; }
-keep class com.google.android.material.theme.MaterialComponentsViewInflater { *; }
# Startup initializers + CameraX config provider are named in manifest
# meta-data strings, loaded via Class.forName.
-keep class * implements androidx.startup.Initializer { *; }
-keep class androidx.camera.camera2.Camera2Config$DefaultProvider { *; }
# ServiceLoader entries in META-INF/services (coroutines Main dispatcher
# + exception handler); renamed in v1.2.5 -> ServiceConfigurationError.
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }
-keep class kotlinx.coroutines.android.AndroidExceptionPreHandler { *; }
# Manifest android:appComponentFactory is instantiated by the framework
# by exact class name before Application.onCreate; it was tree-shaken
# entirely in v1.2.5 (absent from dex+mapping) -> launch crash.
-keep class androidx.core.app.CoreComponentFactory { *; }
