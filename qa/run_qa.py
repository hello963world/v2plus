#!/usr/bin/env python3
"""QA test runner for V2PLUS (no Gradle in sandbox).

Stage 1 (pure JVM unit tests): compiles the production subset under
test + app/src/test tests with kotlinc 2.5.0 and runs JUnitCore.
Stage 2 (Robolectric): compiles qa/QaRobolectricTest.java against the
manual-build harness (~/workspace/.manual-build/modern) and runs it.

Usage: python3 qa/run_qa.py [--unit|--robo]
Exit code 0 only if every executed stage passes.
"""
import glob
import os
import subprocess
import sys
import zipfile

HOME = os.path.expanduser("~")
REPO = os.path.join(HOME, "workspace/v2plus")
BASE = os.path.join(HOME, "workspace/.manual-build/modern")
ROBO = os.path.join(BASE, "robo")
WORK = os.path.join(BASE, "work")
JAVA = os.path.join(HOME, "workspace/tools/jdk/bin/java")
JAVAC = os.path.join(HOME, "workspace/tools/jdk/bin/javac")
ANDROID_JAR = os.path.join(
    HOME, "workspace/tools/android-sdk/platforms/android-37/android.jar")
KOTLINC_JAR = os.path.join(BASE, "tools/kotlin-compiler-embeddable-2.5.0.jar")
QA_OUT = os.path.join(REPO, "qa/build")
TMP = os.path.join(QA_OUT, "tmp")


def run(cmd, timeout=900):
    print("+", " ".join(cmd[:6]), "..." if len(cmd) > 6 else "")
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    tail = (r.stdout or "")[-8000:]
    if tail:
        print(tail)
    if r.returncode != 0:
        print((r.stderr or "")[-8000:], file=sys.stderr)
    return r.returncode


def app_jars():
    jars = []
    for p in sorted(glob.glob(os.path.join(WORK, "aar/*/classes.jar")) +
                    glob.glob(os.path.join(WORK, "aar/*/libs/*.jar")) +
                    glob.glob(os.path.join(BASE, "deps/*.jar"))):
        name = os.path.basename(p)
        if name.startswith(("guava-", "listenablefuture-", "kotlin-stdlib-",
                            "annotation-", "error_prone", "checker-qual",
                            "j2objc", "jspecify", "failureaccess")):
            continue
        jars.append(p)
    return jars


def libv2ray_classes():
    """Extract classes.jar from app/libs/libv2ray.aar (bindings)."""
    out = os.path.join(QA_OUT, "libv2ray-classes.jar")
    aar = os.path.join(REPO, "app/libs/libv2ray.aar")
    if os.path.exists(aar):
        with zipfile.ZipFile(aar) as z:
            with open(out, "wb") as f:
                f.write(z.read("classes.jar"))
        return out
    return None


def stage_pairs():
    print("=== Stage 0: layout pair-diff gate (FE-1) ===")
    gate = os.path.join(REPO, "script/layout_pair_diff.py")
    return run([sys.executable, gate, "--root", REPO])


def stage_unit():
    print("=== Stage 1: pure JVM unit tests ===")
    os.makedirs(TMP, exist_ok=True)
    out = os.path.join(QA_OUT, "unit-classes")
    os.makedirs(out, exist_ok=True)
    junit = os.path.join(ROBO, "lib/junit-4.13.2.jar")
    hamcrest = os.path.join(ROBO, "lib/hamcrest-core-1.3.jar")
    stdlib = os.path.join(BASE, "deps/kotlin-stdlib-2.5.0.jar")
    # Trimmed classpath: only what the subset under test imports.
    # (All-AAR classpath makes kotlinc crawl on this sandbox.)
    slim = [
        os.path.join(WORK, "aar/material-1.14.0/classes.jar"),
        os.path.join(WORK, "aar/mmkv-1.3.16/classes.jar"),
        os.path.join(WORK, "aar/core-1.19.1/classes.jar"),
        # Motion.kt (unit subset since Dec 5, 2026) references them.
        os.path.join(WORK, "aar/recyclerview-1.4.0/classes.jar"),
        os.path.join(WORK, "aar/coordinatorlayout-1.1.0/classes.jar"),
        os.path.join(BASE, "deps/gson-2.15.0.jar"),
    ]
    cp = [ANDROID_JAR, junit, hamcrest, stdlib,
          os.path.join(BASE, "deps/annotation-jvm-1.10.0.jar"),
          os.path.join(WORK, "rclasses")] + [p for p in slim if os.path.exists(p)]
    lv = libv2ray_classes()
    if lv:
        cp.append(lv)
    main = os.path.join(REPO, "app/src/main/java/com/hamkar/v2plus")
    test = os.path.join(REPO, "app/src/test/java/com/hamkar/v2plus")
    sources = [
        os.path.join(main, "ui/FlagResolver.kt"),
        os.path.join(main, "ui/AppUpdateLogic.kt"),
        os.path.join(main, "ui/AppUpdateState.kt"),
        os.path.join(main, "ui/QrPixelRotation.kt"),
        os.path.join(main, "core/KillSwitchPolicy.kt"),
        os.path.join(main, "core/ConnectSoundPolicy.kt"),
        os.path.join(main, "core/ConnectHapticPatterns.kt"),
        os.path.join(main, "core/SelectionRestore.kt"),
        os.path.join(main, "ui/SubscriptionParsing.kt"),
        os.path.join(main, "ui/BrandResolver.kt"),
        os.path.join(main, "ui/ServerEndpointInfo.kt"),
        os.path.join(main, "ui/LocationsLogic.kt"),
        os.path.join(main, "data/RecentLocations.kt"),
        os.path.join(main, "data/ProtectedTime.kt"),
        os.path.join(main, "ui/HomeLogic.kt"),
        os.path.join(main, "ui/ImportPolicy.kt"),
        os.path.join(main, "core/PerAppPolicy.kt"),
        os.path.join(main, "bg/QSTilePolicy.kt"),
        os.path.join(main, "core/PingGate.kt"),
        os.path.join(main, "core/ConnectMode.kt"),
        os.path.join(main, "core/VpnNotification.kt"),
        os.path.join(main, "core/TokenParser.kt"),
        os.path.join(main, "core/SettingsValidation.kt"),
        os.path.join(main, "core/HashCheckGate.kt"),
        os.path.join(main, "core/SessionRestorePolicy.kt"),
        os.path.join(main, "core/AppState.kt"),
        os.path.join(main, "core/CrashLog.kt"),
        os.path.join(main, "core/Breadcrumbs.kt"),
        os.path.join(main, "core/SpeedTest.kt"),
        os.path.join(main, "core/JankMonitor.kt"),
        os.path.join(main, "core/uilog/UiLogLogic.kt"),
        os.path.join(main, "core/uilog/UiLog.kt"),
        os.path.join(main, "ui/WorldMapData.kt"),
        os.path.join(main, "data/SettingsStore.kt"),
        os.path.join(main, "data/BlobCodec.kt"),
        os.path.join(main, "types/Country.kt"),
        os.path.join(main, "types/ServerConfig.kt"),
        os.path.join(main, "types/WarpConfig.kt"),
        os.path.join(main, "types/InstalledApp.kt"),
        os.path.join(test, "ui/FlagResolverTest.kt"),
        os.path.join(test, "ui/BrandResolverTest.kt"),
        os.path.join(test, "ui/ServerEndpointInfoTest.kt"),
        os.path.join(test, "ui/LocationsLogicTest.kt"),
        os.path.join(test, "ui/FlagResolverQaTest.kt"),
        os.path.join(test, "ui/AppUpdateLogicTest.kt"),
        os.path.join(test, "ui/AppUpdateLogicQaTest.kt"),
        os.path.join(test, "ui/AppUpdateStateTest.kt"),
        os.path.join(test, "ui/QrPixelRotationTest.kt"),
        os.path.join(test, "ui/WorldMapDataTest.kt"),
        os.path.join(test, "ui/AppUpdateUxLogicTest.kt"),
        os.path.join(test, "ui/AppUpdateBetaLogicTest.kt"),
        os.path.join(test, "core/KillSwitchPolicyTest.kt"),
        os.path.join(test, "core/ConnectSoundPolicyTest.kt"),
        os.path.join(test, "core/ConnectHapticsTest.kt"),
        os.path.join(test, "core/SelectionRestoreTest.kt"),
        os.path.join(test, "ui/SubscriptionParsingTest.kt"),
        os.path.join(test, "ui/SubscriptionShapesTest.kt"),
        os.path.join(test, "core/PerAppPolicyTest.kt"),
        os.path.join(test, "bg/QSTilePolicyTest.kt"),
        os.path.join(test, "core/PingGateTest.kt"),
        os.path.join(test, "core/ConnectModeTest.kt"),
        os.path.join(test, "core/VpnNotificationTest.kt"),
        os.path.join(test, "core/log/AppLogLogicTest.kt"),
        os.path.join(test, "core/SpeedFormatTest.kt"),
        os.path.join(test, "core/TokenParserTest.kt"),
        os.path.join(test, "core/SettingsValidationTest.kt"),
        os.path.join(test, "core/HashCheckGateTest.kt"),
        os.path.join(test, "core/SessionRestorePolicyTest.kt"),
        os.path.join(test, "core/BreadcrumbsTest.kt"),
        os.path.join(test, "core/SpeedTestCoreTest.kt"),
        os.path.join(test, "core/uilog/UiLogLogicTest.kt"),
        os.path.join(test, "data/BlobCodecTest.kt"),
        os.path.join(test, "data/ProtectedTimeTest.kt"),
        os.path.join(test, "data/DeveloperModeTest.kt"),
        os.path.join(test, "data/SettingsStorePersistenceTest.kt"),
        os.path.join(test, "data/NetSecSettingsTest.kt"),
        os.path.join(test, "ui/ImportPolicyTest.kt"),
    ]
    sources += [
        os.path.join(REPO, "app/src/main/java/com/github/jorgecastilloprz/FABProgressCircle.kt"),
        # FABProgressCircle's pulse loops run on Motion tokens
        # (Dec 5, 2026), so the token hub joins the unit subset.
        os.path.join(main, "ui/Motion.kt"),
        # ReportCopy (core/log, in the subset below) routes its
        # user-facing messages through the central Notifier.
        os.path.join(main, "ui/Notifier.kt"),
    ]
    sources += sorted(glob.glob(os.path.join(main, "core/log/*.kt")))
    sources = [s for s in sources if os.path.exists(s)]
    compiler_cp = os.pathsep.join([
        KOTLINC_JAR, stdlib,
        os.path.join(BASE, "tools/kotlin-reflect-2.5.0.jar"),
        os.path.join(BASE, "deps/annotations-23.0.0.jar"),
        os.path.join(BASE, "deps/kotlinx-coroutines-core-jvm-1.11.0.jar"),
    ])
    cmd = [JAVA, "-Xmx2g", f"-Djava.io.tmpdir={TMP}", "-cp", compiler_cp,
           "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
           "-classpath", os.pathsep.join(cp),
           "-jvm-target", "17", "-no-stdlib", "-no-reflect",
           "-d", out] + sources
    if run(cmd) != 0:
        print("UNIT COMPILE FAILED")
        return 1
    run_cp = os.pathsep.join([out, junit, hamcrest, stdlib, ANDROID_JAR,
                              os.path.join(BASE, "deps/gson-2.15.0.jar"),
                              os.path.join(WORK, "rclasses")] +
                             [p for p in slim if os.path.exists(p)] +
                             ([lv] if lv else []))
    classes = [
        "com.hamkar.v2plus.ui.FlagResolverTest",
        "com.hamkar.v2plus.ui.BrandResolverTest",
        "com.hamkar.v2plus.ui.ServerEndpointInfoTest",
        "com.hamkar.v2plus.ui.LocationsLogicTest",
        "com.hamkar.v2plus.ui.FlagResolverQaTest",
        "com.hamkar.v2plus.ui.AppUpdateLogicTest",
        "com.hamkar.v2plus.ui.AppUpdateLogicQaTest",
        "com.hamkar.v2plus.ui.AppUpdateStateTest",
        "com.hamkar.v2plus.ui.QrPixelRotationTest",
        "com.hamkar.v2plus.ui.WorldMapDataTest",
        "com.hamkar.v2plus.ui.AppUpdateUxLogicTest",
        "com.hamkar.v2plus.ui.AppUpdateBetaLogicTest",
        "com.hamkar.v2plus.core.KillSwitchPolicyTest",
        "com.hamkar.v2plus.core.ConnectSoundPolicyTest",
        "com.hamkar.v2plus.core.ConnectHapticsTest",
        "com.hamkar.v2plus.core.SelectionRestoreTest",
        "com.hamkar.v2plus.ui.SubscriptionParsingTest",
        "com.hamkar.v2plus.ui.SubscriptionShapesTest",
        "com.hamkar.v2plus.core.PerAppPolicyTest",
        "com.hamkar.v2plus.bg.QSTilePolicyTest",
        "com.hamkar.v2plus.core.PingGateTest",
        "com.hamkar.v2plus.core.ConnectModeTest",
        "com.hamkar.v2plus.core.VpnNotificationTest",
        "com.hamkar.v2plus.core.log.AppLogLogicTest",
        "com.hamkar.v2plus.core.SpeedFormatTest",
        "com.hamkar.v2plus.core.TokenParserTest",
        "com.hamkar.v2plus.core.SettingsValidationTest",
        "com.hamkar.v2plus.core.HashCheckGateTest",
        "com.hamkar.v2plus.core.SessionRestorePolicyTest",
        "com.hamkar.v2plus.core.BreadcrumbsTest",
        "com.hamkar.v2plus.core.SpeedTestCoreTest",
        "com.hamkar.v2plus.core.uilog.UiLogLogicTest",
        "com.hamkar.v2plus.data.BlobCodecTest",
        "com.hamkar.v2plus.data.ProtectedTimeTest",
        "com.hamkar.v2plus.data.DeveloperModeTest",
        "com.hamkar.v2plus.data.SettingsStorePersistenceTest",
        "com.hamkar.v2plus.data.NetSecSettingsTest",
        "com.hamkar.v2plus.ui.ImportPolicyTest",
    ]
    return run([JAVA, f"-Djava.io.tmpdir={TMP}",
                f"-Dworldmap.asset={os.path.join(REPO, 'app/src/main/assets/world_map.bin')}",
                "-cp", run_cp,
                "org.junit.runner.JUnitCore"] + classes)


def stage_robo():
    print("=== Stage 2: Robolectric tests ===")
    os.makedirs(TMP, exist_ok=True)
    robo_jars = [p for p in sorted(glob.glob(os.path.join(ROBO, "lib/*.jar")))
                 if not os.path.basename(p).startswith(
                     ("android-all", "kotlin-stdlib-"))]
    robo_jars += sorted(glob.glob(os.path.join(ROBO, "aarx/*/classes.jar")))
    classes_out = os.path.join(QA_OUT, "robo-classes")
    os.makedirs(classes_out, exist_ok=True)
    cp = os.pathsep.join(
        [classes_out, ROBO,
         os.path.join(WORK, "appclasses"),
         os.path.join(WORK, "rclasses"),
         os.path.join(BASE, "deps/kotlin-stdlib-2.5.0.jar")]
        + robo_jars + app_jars() + [ANDROID_JAR])
    rc = run([JAVAC, "-cp", ANDROID_JAR + os.pathsep + cp, "-d", classes_out,
              os.path.join(REPO, "qa/QaRobolectricTest.java"),
              os.path.join(REPO, "qa/QaRound2RobolectricTest.java"),
              os.path.join(REPO, "qa/QaRound3RobolectricTest.java"),
              os.path.join(REPO, "qa/QaExpressRobolectricTest.java"),
              os.path.join(REPO, "qa/QaClickThroughRobolectricTest.java"),
              os.path.join(REPO, "qa/QaClickCrashRobolectricTest.java"),
              os.path.join(REPO, "qa/QaLocationsClickTest.java"),
              os.path.join(REPO, "qa/QaClickSecondaryRobolectricTest.java"),
              os.path.join(REPO, "qa/QaDeveloperModeRobolectricTest.java"),
              os.path.join(REPO, "qa/QaSettingsPersistenceRobolectricTest.java"),
              os.path.join(REPO, "qa/QaSavedStateRestoreRobolectricTest.java"),
              os.path.join(REPO, "qa/QaFlowFixesRobolectricTest.java"),
              os.path.join(REPO, "qa/QaPanelReentryRobolectricTest.java"),
              os.path.join(REPO, "qa/QaPerAppHeaderRobolectricTest.java"),
              os.path.join(REPO, "qa/QaLayoutDumpRobolectricTest.java"),
              os.path.join(REPO, "qa/QaFlagAssetsRobolectricTest.java"),
              os.path.join(REPO, "qa/QaSpacingBoundsRobolectricTest.java"),
              os.path.join(REPO, "qa/QaWorldMapRobolectricTest.java"),
              os.path.join(REPO, "qa/QaShapeAlignmentRobolectricTest.java"),
              os.path.join(REPO, "qa/QaSettingsIconTintRobolectricTest.java"),
              os.path.join(REPO, "qa/QaEdgeToEdgeRobolectricTest.java"),
              os.path.join(REPO, "qa/QaMotionRobolectricTest.java"),
              os.path.join(REPO, "qa/QaConnectButtonRobolectricTest.java"),
              os.path.join(REPO, "qa/QaPulseSmoothnessRobolectricTest.java"),
              os.path.join(REPO, "qa/QaConnectSoundsRobolectricTest.java"),
              os.path.join(REPO, "qa/QaConnectHapticsRobolectricTest.java"),
              os.path.join(REPO, "qa/QaNotifierRobolectricTest.java"),
              os.path.join(REPO, "qa/QaDiagnosticsGateRobolectricTest.java"),
              os.path.join(REPO, "qa/QaNetSecRobolectricTest.java"),
              os.path.join(REPO, "qa/QaQualityRowRobolectricTest.java"),
              os.path.join(REPO, "qa/QaPopupStyleRobolectricTest.java"),
              os.path.join(REPO, "qa/QaConnectedInfoRobolectricTest.java"),
              os.path.join(REPO, "qa/QaSettingsAbsorbRobolectricTest.java"),
              os.path.join(REPO, "qa/QaLoginHeaderRobolectricTest.java")])
    if rc != 0:
        print("ROBO COMPILE FAILED")
        return rc
    opens = []
    for mod in ("java.base/java.lang", "java.base/java.util",
                "java.base/java.io", "java.base/java.net",
                "java.base/java.security", "java.base/java.nio",
                "java.base/sun.nio.ch", "java.base/sun.security.ssl",
                "java.base/sun.security.util", "java.base/java.text",
                "java.base/java.time", "java.desktop/java.awt.font"):
        opens += [f"--add-opens={mod}=ALL-UNNAMED"]
    cmd = [JAVA, "-Xmx2g", f"-Djava.io.tmpdir={TMP}"] + opens + [
        "-Drobolectric.offline=true",
        f"-Drobolectric.dependency.dir={os.path.join(ROBO, 'lib')}",
        "-cp", cp,
        "org.junit.runner.JUnitCore", "QaRobolectricTest",
        "QaRound2RobolectricTest", "QaRound3RobolectricTest",
        "QaExpressRobolectricTest", "QaClickThroughRobolectricTest",
        "QaClickCrashRobolectricTest", "QaLocationsClickTest",
        "QaClickSecondaryRobolectricTest", "QaDeveloperModeRobolectricTest",
        "QaSettingsPersistenceRobolectricTest",
        "QaSavedStateRestoreRobolectricTest", "QaFlowFixesRobolectricTest",
        "QaPanelReentryRobolectricTest", "QaPerAppHeaderRobolectricTest",
        "QaLayoutDumpRobolectricTest", "QaFlagAssetsRobolectricTest",
        "QaSpacingBoundsRobolectricTest", "QaWorldMapRobolectricTest",
        "QaShapeAlignmentRobolectricTest",
        "QaSettingsIconTintRobolectricTest", "QaEdgeToEdgeRobolectricTest",
        "QaMotionRobolectricTest", "QaConnectButtonRobolectricTest",
        "QaPulseSmoothnessRobolectricTest", "QaConnectSoundsRobolectricTest",
        "QaConnectHapticsRobolectricTest",
        "QaNotifierRobolectricTest",
        "QaDiagnosticsGateRobolectricTest", "QaNetSecRobolectricTest",
        "QaQualityRowRobolectricTest",
        "QaPopupStyleRobolectricTest",
        "QaConnectedInfoRobolectricTest",
        "QaSettingsAbsorbRobolectricTest",
        "QaLoginHeaderRobolectricTest",
    ]
    return run(cmd)


if __name__ == "__main__":
    args = sys.argv[1:]
    results = {}
    # The pair-diff gate is pure-Python and instant: it runs in
    # every mode so a one-theme-only layout edit fails before any
    # compile stage starts.
    results["pairs"] = stage_pairs()
    if not args or "--unit" in args:
        results["unit"] = stage_unit()
    if not args or "--robo" in args:
        results["robo"] = stage_robo()
    print("QA RESULTS:", results)
    sys.exit(0 if all(v == 0 for v in results.values()) else 1)
