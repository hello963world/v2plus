# QA tests

Two stages, runnable without Gradle (sandbox blocks the Gradle daemon):

```bash
python3 qa/run_qa.py          # both stages
python3 qa/run_qa.py --unit   # pure JVM unit tests only
python3 qa/run_qa.py --robo   # Robolectric tests only
```

## Stage 1 — pure JVM unit tests (`app/src/test`)

Compiled with kotlinc 2.5.0 against the production subset and run with
JUnitCore. These also run under `./gradlew testDebugUnitTest` in CI.

- `FlagResolverTest` / `FlagResolverQaTest` — flag-emoji parsing
  (🇮🇷/🇩🇪 leading, mid-name, none, unsupported, name/code fallback).
  Regression: the old `substring(0, 2)` never matched a 4-char flag.
- `KillSwitchPolicyTest` — full state-machine matrix + backoff bounds.
- `SelectionRestoreTest` — fresh-open restore, stale/negative index
  clamping, null entries, empty list.
- `AppUpdateLogicTest` / `AppUpdateLogicQaTest` — version comparison,
  release parsing, trusted-URL boundaries, byte formatting.

## Stage 2 — Robolectric (`qa/QaRobolectricTest.java`)

Runs against the manual-build harness classes/resources in
`~/workspace/.manual-build/modern/work` (last manual build). Ids added
after that build are looked up by name and reported, not assumed.

- Options menu: ping/update/clipboard/QR/edit items + overflow items.
- Drawer order: "Software update" immediately before Exit (English
  label), Logs before it when present in built resources.
- Every layout inflates in Material3 light + dark.
- ConfigAdapter rows: ping states (`42ms` / `—` / `failed`) and
  flag-emoji stripping from display names.
- Settings/EditToken/PerApp activities create without crashing.

## Known failure (real bug, reported to fix agents)

`AppUpdateLogicQaTest.trustedAssetUrl_onlyCanonicalRepoReleasePath`
fails on the dot-segment URL
`https://github.com/hello963world/v2plus/releases/download/v1/../x.apk`:
`AppUpdateLogic.isTrustedReleaseAssetUrl` (AppUpdateLogic.kt) checks
host + path prefix + `.apk` suffix without normalizing `..` segments,
so it returns true. Low severity (still inside the repo's release
path after server normalization) but the trust check should reject
dot segments. Kept failing on purpose until fixed.

## Known limits

- Robolectric classes/resources come from the last manual build; rerun
  the manual build first if production code changed since.
- Subscription ping/update flows are Android+core bound; their state
  transitions are covered indirectly (adapter ping states, selection
  restore, kill-switch policy) rather than end-to-end here.
- No device/emulator verification (no KVM, arm-only natives).
