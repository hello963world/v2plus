# Releasing

## Release retention policy

Only the **two latest releases** are kept on GitHub at any time. After
publishing a new release, every older release and its git tag are pruned,
so the Releases page always shows exactly the current release and the one
before it.

Prune with the GitHub CLI, keeping the two newest tags:

```bash
gh release list --repo hello963world/v2plus --limit 50
gh release delete <tag> --repo hello963world/v2plus --cleanup-tag --yes
```

`--cleanup-tag` removes the git tag together with the release. Verify with
`gh release list` that exactly two releases remain.

## Publishing checklist

1. Bump `versionName`/`versionCode` and build the signed universal and
   per-ABI APKs (see [building.md](building.md)).
2. Archive the R8 `mapping.txt` for the release outside the repository.
3. Create the GitHub release with the three APKs attached
   (`V2PLUS-<version>.apk`, `V2PLUS-<version>-arm64-v8a.apk`,
   `V2PLUS-<version>-armeabi-v7a.apk`); the universal asset name must stay
   exact for the in-app updater.
4. Prune older releases/tags per the retention policy above.
