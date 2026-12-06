#!/usr/bin/env python3
"""Mandatory post-build dex gate for V2PLUS release/test APKs.

Two families of checks, both modelling crashes that only appear on a
device after R8 minification (unit/Robolectric tests run against
unobfuscated classes and cannot see them):

1. Required exact-name classes (the v1.2.5 launch-crash class):
   classes the framework, layout inflater, ServiceLoader or manifest
   reach BY NAME must be defined in the dex under their exact FQCN —
   CoreComponentFactory, the view inflater classes, every layout FQCN,
   every META-INF/services implementation, every app class.

2. SavedState CREATOR retention (the v1.2.10-beta.2 restore crash):
   android.os.BadParcelableException — "Parcelable protocol requires
   a Parcelable.Creator object called CREATOR on class u61" — when
   Android restored the bottom-navigation state. u61 was
   NavigationBarView$SavedState: R8 had tree-shaken the static CREATOR
   field that the class (and its base, androidx AbsSavedState)
   declares, because only the framework's parcel machinery reads it,
   reflectively. With --mapping <mapping.txt> this check verifies,
   for every original class whose name ends in $SavedState plus
   androidx.customview.view.AbsSavedState, that the obfuscated class
   in the dex still DECLARES a static field named exactly CREATOR,
   and that every CREATOR field recorded in the mapping kept the name
   CREATOR (not renamed). Fails the build on any miss.

Usage:
    dex-check.py <apk> [--mapping <mapping.txt>]

Exit code 0 = PASS, 1 = FAIL. The build pipeline must run this on
every signed APK (with that build's mapping) before it ships.
"""
import os
import re
import struct
import sys
import zipfile
import glob

ACC_STATIC = 0x0008


def parse_dex(data):
    """Return (defined, supers, statics):
    defined: set of dotted class names defined in this dex
    supers:  {dotted class name: dotted superclass name or None}
    statics: {dotted class name: set of static field names declared}
    """
    sid_size, sid_off = struct.unpack_from('<II', data, 0x38)
    tid_size, tid_off = struct.unpack_from('<II', data, 0x40)
    fid_size, fid_off = struct.unpack_from('<II', data, 0x50)
    cd_size, cd_off = struct.unpack_from('<II', data, 0x60)

    def read_str(i):
        off = struct.unpack_from('<I', data, sid_off + 4 * i)[0]
        p = off
        while data[p] & 0x80:
            p += 1
        p += 1
        end = data.index(b'\x00', p)
        return data[p:end].decode('utf-8', 'replace')

    strings = [None] * sid_size

    def S(i):
        if strings[i] is None:
            strings[i] = read_str(i)
        return strings[i]

    types = []
    for i in range(tid_size):
        di = struct.unpack_from('<I', data, tid_off + 4 * i)[0]
        types.append(S(di))

    def dotted(desc):
        if desc.startswith('L') and desc.endswith(';'):
            return desc[1:-1].replace('/', '.')
        return desc

    # field_ids: class_idx u16, type_idx u16, name_idx u32
    field_names = []
    for i in range(fid_size):
        _ci, _ti, ni = struct.unpack_from('<HHI', data, fid_off + 8 * i)
        field_names.append(S(ni))

    def uleb(off):
        val = 0
        shift = 0
        while True:
            b = data[off]
            off += 1
            val |= (b & 0x7F) << shift
            if not (b & 0x80):
                return val, off
            shift += 7

    defined, supers, statics = set(), {}, {}
    for i in range(cd_size):
        (ci, _acc, sup, _ifaces, _src, _ann,
         data_off, _sv) = struct.unpack_from('<IIIIIIII', data, cd_off + 32 * i)
        name = dotted(types[ci])
        defined.add(name)
        supers[name] = dotted(types[sup]) if sup != 0xFFFFFFFF else None
        fields = set()
        if data_off:
            off = data_off
            n_static, off = uleb(off)
            n_instance, off = uleb(off)
            n_direct, off = uleb(off)
            n_virtual, off = uleb(off)
            fidx = 0
            for _ in range(n_static):
                diff, off = uleb(off)
                flags, off = uleb(off)
                fidx += diff
                if flags & ACC_STATIC:
                    fields.add(field_names[fidx])
            # instance fields / methods not needed for this gate
        statics[name] = fields
    return defined, supers, statics


def parse_mapping(path):
    """Return (class_map, creator_fields):
    class_map:      {original dotted name: obfuscated dotted name}
    creator_fields: {original dotted name: obfuscated field name}
                    for every field originally named CREATOR.
    """
    class_map, creator_fields = {}, {}
    cur = None
    with open(path, encoding='utf-8', errors='replace') as fh:
        for line in fh:
            if line and not line[0].isspace() and ' -> ' in line:
                m = re.match(r'^(\S+) -> (\S+):\s*$', line.rstrip('\n'))
                if m:
                    cur = m.group(1)
                    class_map[cur] = m.group(2)
                else:
                    cur = None
                continue
            if cur and ' -> ' in line and '(' not in line:
                left, _, right = line.strip().partition(' -> ')
                fname = left.split()[-1] if left.split() else ''
                if fname == 'CREATOR':
                    creator_fields[cur] = right.strip()
    return class_map, creator_fields


def repo_root():
    here = os.path.dirname(os.path.abspath(__file__))
    cand = os.path.dirname(here)  # script/ -> repo root
    if os.path.isdir(os.path.join(cand, 'app', 'src', 'main', 'res')):
        return cand
    return os.path.expanduser('~/workspace/v2plus')


def main(argv):
    args = [a for a in argv[1:] if not a.startswith('--')]
    mapping = None
    if '--mapping' in argv:
        mapping = argv[argv.index('--mapping') + 1]
    if not args:
        print(__doc__)
        return 2
    apk = args[0]
    z = zipfile.ZipFile(apk)
    defined, supers, statics = set(), {}, {}
    for n in z.namelist():
        if re.fullmatch(r'classes\d*\.dex', n):
            d, s, f = parse_dex(z.read(n))
            defined |= d
            supers.update(s)
            statics.update(f)
    print(f'{apk}: {len(defined)} defined classes')

    failures = []

    # --- check 1: required exact-name classes (unchanged gate) ---
    required = {
        'androidx.core.app.CoreComponentFactory',
        'kotlinx.coroutines.android.AndroidDispatcherFactory',
        'kotlinx.coroutines.android.AndroidExceptionPreHandler',
        'androidx.appcompat.app.AppCompatViewInflater',
        'com.google.android.material.theme.MaterialComponentsViewInflater',
    }
    for f in glob.glob(os.path.join(
            repo_root(), 'app/src/main/res/layout*/*.xml')):
        txt = open(f, encoding='utf-8', errors='replace').read()
        for m in re.finditer(r'<([a-z][\w]*(?:\.[a-zA-Z][\w]*)+)[\s>]', txt):
            required.add(m.group(1))
        for m in re.finditer(r'class="([\w.]+)"', txt):
            if '.' in m.group(1):
                required.add(m.group(1))
    for n in z.namelist():
        if n.startswith('META-INF/services/'):
            for line in z.read(n).decode('utf-8', 'replace').splitlines():
                line = line.strip()
                if line and not line.startswith('#'):
                    required.add(line)
    required |= {c for c in defined
                 if c.startswith('com.hamkar.v2plus.') and '$' not in c}
    missing = sorted(r for r in required
                     if r not in defined and not r.startswith('android.'))
    print(f'required exact-name classes: {len(required)}')
    if missing:
        failures.append('missing exact-name classes: ' + ', '.join(missing))

    # --- check 2: SavedState CREATOR retention (needs the mapping) ---
    if mapping:
        class_map, creator_fields = parse_mapping(mapping)
        watched = {c for c in class_map if c.endswith('$SavedState')}
        watched.add('androidx.customview.view.AbsSavedState')
        checked = 0
        for orig in sorted(watched):
            obf = class_map.get(orig)
            if obf is None or obf not in defined:
                continue  # class not in this build at all; nothing to lose
            checked += 1
            if 'CREATOR' in statics.get(obf, set()):
                print(f'  CREATOR OK   {orig} -> {obf}')
            else:
                print(f'  CREATOR MISSING {orig} -> {obf}')
                failures.append(
                    f'{orig} (obfuscated {obf}) declares no static '
                    f'CREATOR field in dex — SavedState restore will '
                    f'crash with BadParcelableException')
        # any CREATOR recorded in the mapping must keep its name
        for orig, obf_name in sorted(creator_fields.items()):
            if obf_name != 'CREATOR':
                failures.append(
                    f'{orig}.CREATOR was renamed to {obf_name} in dex')
        print(f'SavedState CREATOR check: {checked} classes verified '
              f'against mapping')
    else:
        print('WARNING: no --mapping given; SavedState CREATOR check '
              'SKIPPED (builds must pass the mapping)')

    if failures:
        print('DEX CHECK FAIL:')
        for f in failures:
            print(' ', f)
        return 1
    print('DEX CHECK PASS')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
