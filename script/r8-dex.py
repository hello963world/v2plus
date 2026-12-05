#!/usr/bin/env python3
"""R8 dex step for the manual sandbox build pipeline.

The Gradle build minifies with R8 (isMinifyEnabled + isShrinkResources
in app/build.gradle.kts). The manual pipeline
(~/.manual-build/modern/build-<version>.py) historically ran D8, which
does no shrinking/obfuscation. This script is the drop-in R8
equivalent for that pipeline's dex step:

    D8:  java -cp d8.jar com.android.tools.r8.D8 --release \
             --min-api 26 --lib android.jar --output dex/ \
             appclasses.jar rclasses.jar <library jars...>
    R8:  python3 script/r8-dex.py --output dex/ \
             --mapping mapping.txt

It collects the same inputs the manual build already produced
(appclasses.jar + rclasses.jar + resolved library jars/AAR classes
from ~/.manual-build/modern), concatenates app/proguard-rules.pro with
every AAR's consumer proguard.txt, and runs R8 in release mode.
Resource shrinking has no manual-pipeline equivalent here (aapt2 link
already restricts locales with -c en,fa); unused-resource removal is
Gradle-only for now and worth far less than the dex win.

Keep the mapping.txt from every release build: crash logs and the
in-app diagnostic report are only readable with it.
"""
import argparse
import glob
import json
import os
import subprocess
import sys
import zlib

HOME = os.path.expanduser("~")
# Same exclusions as the manual build's dependency resolution.
EXCLUDE = {
    ("androidx.compose.runtime", "runtime-annotation-jvm"),
    ("androidx.tracing", "tracing-ktx"),
    ("androidx.savedstate", "savedstate-ktx"),
}


def collect_jars(base):
    work = os.path.join(base, "work")
    deps = os.path.join(base, "deps")
    arts = [
        a
        for a in json.load(open(os.path.join(base, "resolved.json")))
        if a.get("file") and (a["g"], a["a"]) not in EXCLUDE
    ]
    arts.append({"file": "savedstate-ktx-1.4.0.aar"})
    jars = []
    for a in arts:
        f = a["file"]
        if f.endswith(".jar"):
            jars.append(os.path.join(deps, f))
        else:
            dest = os.path.join(work, "aar", f[:-4])
            if os.path.exists(os.path.join(dest, "classes.jar")):
                jars.append(os.path.join(dest, "classes.jar"))
            jars += sorted(glob.glob(os.path.join(dest, "libs/*.jar")))
    jars.append(os.path.join(work, "aar/libv2ray/classes.jar"))
    return work, jars


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--base", default=f"{HOME}/workspace/.manual-build/modern",
                    help="manual-build dir (resolved.json, deps/, work/)")
    ap.add_argument("--output", required=True, help="dex output directory")
    ap.add_argument("--mapping", default=None,
                    help="where to write mapping.txt (default: <output>/mapping.txt)")
    ap.add_argument("--java", default=f"{HOME}/workspace/tools/jdk/bin/java")
    ap.add_argument("--d8-jar",
                    default=f"{HOME}/workspace/tools/android-sdk/build-tools/37.0.0/lib/d8.jar")
    ap.add_argument("--android-jar",
                    default=f"{HOME}/workspace/tools/android-sdk/platforms/android-37/android.jar")
    ap.add_argument("--min-api", default="26")
    ap.add_argument("--heap", default="2g",
                    help="JVM heap for R8 (lower it under memory pressure)")
    args = ap.parse_args()

    repo = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    work, jars = collect_jars(args.base)
    inputs = [os.path.join(work, "appclasses.jar"),
              os.path.join(work, "rclasses.jar")] + jars
    missing = [p for p in inputs if not os.path.exists(p)]
    if missing:
        sys.exit(f"missing inputs (run the manual build first): {missing}")

    # app rules + every AAR's consumer rules (what AGP would merge).
    parts = [open(os.path.join(repo, "app/proguard-rules.pro")).read()]
    for p in sorted(glob.glob(os.path.join(work, "aar/*/proguard.txt"))):
        parts.append(open(p, errors="replace").read())
    # AGP also merges consumer rules bundled in plain jars under
    # META-INF/proguard/*.pro (e.g. kotlinx-coroutines, whose rules keep
    # the ServiceLoader MainDispatcherFactory). Standalone R8 does not
    # read them from program jars, which renamed those classes in
    # v1.2.5; extract and merge them explicitly.
    import zipfile
    for jar in jars:
        try:
            with zipfile.ZipFile(jar) as z:
                for name in sorted(z.namelist()):
                    if name.startswith("META-INF/proguard/") and name.endswith(".pro"):
                        parts.append(z.read(name).decode("utf-8", "replace"))
        except (OSError, zipfile.BadZipFile):
            pass
    os.makedirs(args.output, exist_ok=True)
    pg_conf = os.path.join(args.output, "r8.pro")
    with open(pg_conf, "w") as f:
        f.write("\n".join(parts))

    mapping = args.mapping or os.path.join(args.output, "mapping.txt")
    env = dict(os.environ)
    env.setdefault("TMPDIR", f"{HOME}/workspace/.tmp")
    cmd = [args.java, f"-Xmx{args.heap}", "-cp", args.d8_jar,
           "com.android.tools.r8.R8", "--release",
           "--min-api", args.min_api,
           "--lib", args.android_jar,
           "--pg-conf", pg_conf,
           "--pg-map-output", mapping,
           "--output", args.output] + inputs
    print(len(jars), "library jars; running R8...")
    r = subprocess.run(cmd, capture_output=True, text=True, env=env)
    if r.stdout.strip():
        print(r.stdout[-2000:])
    if r.stderr.strip():
        print(r.stderr[-4000:], file=sys.stderr)
    print("rc", r.returncode)
    if r.returncode != 0:
        sys.exit(r.returncode)
    total = 0
    for d in sorted(glob.glob(os.path.join(args.output, "*.dex"))):
        raw = os.path.getsize(d)
        total += raw
        comp = len(zlib.compress(open(d, "rb").read(), 6))
        print(f"{d}: {raw} bytes raw, ~{comp} zlib")
    print(f"total dex: {total} bytes; mapping: {mapping} "
          f"({os.path.getsize(mapping)} bytes)")


if __name__ == "__main__":
    main()
