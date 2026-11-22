# CI: builds, releases, and branch cleanup

What each workflow does, and what it publishes.

## Every APK is signed and published as a raw `.apk`

Gradle signs the release APK itself (`signingConfig = release` on the `release` build
type). Nothing post-signs. Signing needs four repository secrets:

| Secret | What it is |
| --- | --- |
| `KEYSTORE` | base64 of the `.jks`: `base64 -w0 release.jks` |
| `KEY_ALIAS` | key alias inside that keystore |
| `KEYSTORE_PASSWORD` | store password (`STORE_PASSWORD` is also accepted) |
| `KEY_PASSWORD` | key password |

If they are missing, the release build **fails** rather than producing an unsigned APK
(`METROLIST_REQUIRE_RELEASE_SIGNING=true`), and every build runs
`apksigner verify --print-certs` on the result.

Actions **artifacts are always zipped**. To get a file you can download and install
directly, each workflow publishes the `.apk` as a **GitHub Release asset** — Release
assets are served as raw files.

## What publishes what

| Workflow | Trigger | Publishes |
| --- | --- | --- |
| `build.yml` (Nightly) | push to `main` | Rolling `nightly` prerelease — `Meld-Improved-with-Google-Cast.apk` |
| `build_pr.yml` (Build PR) | pull request | `pr-<number>` prerelease — `Meld-Improved-pr-<number>.apk` |
| `release.yml` (Bump to new version) | `app/build.gradle.kts` changes on `main`, or manual | `v<version>` full release — all three APKs |
| `build_quick.yml` | manual dispatch | `test-<sha>` prerelease — `Meld-Improved-test.apk` |

Each release is replaced in place on re-run (the tag is deleted and recreated), so tags do
not accumulate.

### Asset names

| Asset | Variant |
| --- | --- |
| `Meld-Improved.apk` | `foss` — updater and on-device translation, no Google Cast |
| `Meld-Improved-with-Google-Cast.apk` | `gms` — plus Cast and Play Services |
| `Meld-Improved-izzy.apk` | `izzy` — no proprietary dependencies at all |

There are no debug APKs in CI. PR builds used to be `assembleFossDebug`; they now build
`foss` release so the published file is what a user would actually run.

`build.yml` no longer has a `build_debug` job. Every artifact it produced duplicated the
nightly release APK, and it cost ~15 minutes per push to `main`.

## Release notes

`.github/scripts/release_notes.sh` is the single source for all three modes:

- `version <ver>` — the `changelog.md` section for that version, falling back to the
  commit log when the section does not exist, so a release is never published blank.
- `nightly` — summary of what changed since the previous nightly, via the GitHub compare
  API, plus the latest commits.
- `pr <number>` — the PR title, its commits, its description, and any linked issues.

All three append a "which file do I install" table that matches the asset names above.

## Branch cleanup

`delete-merged-branches.yml` deletes branches whose PR is already **merged or closed**.
Runs every six hours and when a PR closes.

Safety rules, in order:

1. `main`, `master`, and every branch GitHub reports as **protected** are never touched.
2. A branch with an **open** PR is never touched — checked per branch, because a branch
   can be closed in one PR and reopened in another.
3. Only branches with a terminal-state PR are considered. An unmerged work-in-progress
   branch with no PR is left alone.
4. A failed delete is a warning, not a failure; one protected branch does not abort the
   sweep.

`workflow_dispatch` defaults to **`dry_run: true`** — run it manually first to see what it
would remove.

> Note: this deletes the branch that a merged PR came from, immediately. If you want to
> keep a branch after merging, either push a new commit to it before the PR closes, or add
> it to the repository's protected branches.

## Local builds

```bash
# Unsigned is fine locally; the guard only fires when asked for.
./gradlew assembleFossRelease

# Signed, using your own keystore.
METROLIST_RELEASE_KEYSTORE_PATH=/path/to/release.jks \
STORE_PASSWORD=… KEY_ALIAS=… KEY_PASSWORD=… \
./gradlew assembleFossRelease
```
