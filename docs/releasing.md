# Releasing

## Release retention policy

Only the **two latest stable releases** are kept on GitHub at any time.
After publishing a new stable release, every older stable release and its
git tag are pruned, so the Releases page always shows exactly the current
stable release and the one before it, plus the single beta prerelease
described below.

Prune with the GitHub CLI, keeping the two newest stable tags:

```bash
gh release list --repo hello963world/v2plus --limit 50
gh release delete <tag> --repo hello963world/v2plus --cleanup-tag --yes
```

`--cleanup-tag` removes the git tag together with the release. Verify with
`gh release list` that exactly two stable releases remain.

## Beta channel

In addition to stable releases, V2PLUS publishes a beta channel for
pre-release testing.

- **Exactly one beta prerelease exists at a time.** Publishing a new
  beta deletes the previous beta release and its tag.
- Beta tags use the form `vX.Y.Z-beta.N` (for example
  `v1.2.6-beta.1`) and are published as GitHub **prereleases**
  (`prerelease=true`), so they never become the "Latest" release and
  stable-channel update checks are unaffected.
- Beta assets use the same naming as stable:
  `V2PLUS-<version>.apk`, `V2PLUS-<version>-arm64-v8a.apk`, and
  `V2PLUS-<version>-armeabi-v7a.apk`, where `<version>` includes the
  beta suffix (for example `V2PLUS-1.2.6-beta.1-arm64-v8a.apk`).
- Beta release notes are written in English with the same structure
  as stable notes (Highlights, Improvements, Fixes, Downloads,
  Known issues / verification status, License) and state clearly
  that the build is a beta and what still needs device verification.
- The in-app updater offers beta builds only through its explicit
  beta download action; the normal update check follows stable only.
- Stable retention is unchanged: only the two latest stable releases
  are kept. The single beta prerelease is separate from that count,
  so the repository normally shows two stable releases plus one beta.

## Publishing checklist

1. Bump `versionName`/`versionCode` and build the signed universal and
   per-ABI APKs (see [building.md](building.md)).
2. Archive the R8 `mapping.txt` for the release outside the repository.
3. Create the GitHub release with the three APKs attached
   (`V2PLUS-<version>.apk`, `V2PLUS-<version>-arm64-v8a.apk`,
   `V2PLUS-<version>-armeabi-v7a.apk`); the universal asset name must stay
   exact for the in-app updater. For a beta, use a `vX.Y.Z-beta.N` tag and
   publish with `--prerelease`.
4. Prune older stable releases/tags per the retention policy above; for a
   beta, prune the previous beta release/tag so exactly one beta remains.
