#!/usr/bin/env python3
"""FE-1 pair-diff gate: light/dark layout + menu pairs must be
structurally identical apart from resource (token) swaps.

Every themed screen in this app ships as a hand-synced pair
(`*_light.xml` / `*_white.xml` vs `*_dark.xml`) whose only legitimate
differences are resource references: `@color/…`, `@drawable/…`,
`@style/…`, `@layout/…`, `@dimen/…`, `@string/…`, `@+id/…` and
`?attr/…` values. Any other difference — a changed literal, a missing
attribute, a reordered or extra element — means one theme drifted
from the other, which is exactly the "fixed in one theme, broken in
the other" defect class this gate exists to make unshippable.

Method: parse both files, normalise every resource-reference
attribute value to a placeholder, then compare the trees recursively
(tag, attribute set, normalised values, text, child order).

Usage: python3 script/layout_pair_diff.py [--root <repo>]
Exit code 0 only if every discovered pair matches and no themed
file is left unpaired.
"""
import os
import sys
import xml.etree.ElementTree as ET

PAIR_DIRS = (
    os.path.join("app", "src", "main", "res", "layout"),
    os.path.join("app", "src", "main", "res", "menu"),
)
LIGHT_SUFFIXES = ("_light.xml", "_white.xml")
DARK_SUFFIX = "_dark.xml"


def is_resource_ref(value):
    v = value.strip()
    return v.startswith("@") or v.startswith("?")


def normalised_attrs(elem):
    out = {}
    for key, value in elem.attrib.items():
        # Strip the namespace URI from attribute names ({ns}attr).
        name = key.rsplit("}", 1)[-1]
        out[name] = "{}" if is_resource_ref(value) else value.strip()
    return out


def first_diff(a, b, path):
    """Return a human-readable first difference, or None if equal."""
    tag_a = a.tag.rsplit("}", 1)[-1]
    tag_b = b.tag.rsplit("}", 1)[-1]
    if tag_a != tag_b:
        return f"{path}: element <{tag_a}> vs <{tag_b}>"
    attrs_a, attrs_b = normalised_attrs(a), normalised_attrs(b)
    if attrs_a != attrs_b:
        for key in sorted(set(attrs_a) | set(attrs_b)):
            if attrs_a.get(key) != attrs_b.get(key):
                return (f"{path}/@{key}: {attrs_a.get(key)!r} "
                        f"vs {attrs_b.get(key)!r}")
    text_a = (a.text or "").strip()
    text_b = (b.text or "").strip()
    if text_a != text_b:
        return f"{path}: text {text_a!r} vs {text_b!r}"
    children_a, children_b = list(a), list(b)
    if len(children_a) != len(children_b):
        return (f"{path}: {len(children_a)} children "
                f"vs {len(children_b)}")
    for i, (child_a, child_b) in enumerate(zip(children_a, children_b)):
        diff = first_diff(child_a, child_b, f"{path}/{tag_a}[{i}]")
        if diff:
            return diff
    return None


def discover_pairs(root):
    """Yield (light_path, dark_path) and collect unpaired files."""
    pairs, unpaired = [], []
    for rel in PAIR_DIRS:
        directory = os.path.join(root, rel)
        if not os.path.isdir(directory):
            continue
        names = sorted(os.listdir(directory))
        dark_stems = {n[: -len(DARK_SUFFIX)] for n in names
                      if n.endswith(DARK_SUFFIX)}
        paired_dark = set()
        for name in names:
            for suffix in LIGHT_SUFFIXES:
                if name.endswith(suffix):
                    stem = name[: -len(suffix)]
                    dark = stem + DARK_SUFFIX
                    if dark in names:
                        pairs.append((os.path.join(directory, name),
                                      os.path.join(directory, dark)))
                        paired_dark.add(stem)
                    else:
                        unpaired.append(os.path.join(rel, name))
        for stem in sorted(dark_stems - paired_dark):
            unpaired.append(os.path.join(rel, stem + DARK_SUFFIX))
    return pairs, unpaired


def main():
    args = sys.argv[1:]
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    if "--root" in args:
        root = args[args.index("--root") + 1]
    pairs, unpaired = discover_pairs(root)
    failures = []
    for light, dark in pairs:
        label = f"{os.path.basename(light)} <-> {os.path.basename(dark)}"
        try:
            tree_a = ET.parse(light).getroot()
            tree_b = ET.parse(dark).getroot()
        except ET.ParseError as e:
            failures.append(f"{label}: XML parse error: {e}")
            continue
        diff = first_diff(tree_a, tree_b, tree_a.tag.rsplit("}", 1)[-1])
        if diff:
            failures.append(f"{label}: {diff}")
        else:
            print(f"PAIR OK: {label}")
    for name in unpaired:
        failures.append(f"UNPAIRED themed file: {name}")
    if failures:
        print("LAYOUT PAIR GATE FAILED:", file=sys.stderr)
        for failure in failures:
            print("  " + failure, file=sys.stderr)
        return 1
    print(f"LAYOUT PAIR GATE PASSED: {len(pairs)} pairs, 0 unpaired")
    return 0


if __name__ == "__main__":
    sys.exit(main())
