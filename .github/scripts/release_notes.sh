#!/usr/bin/env bash
# release_notes.sh — Build release notes for a published APK.
#
# Writes markdown to stdout. Three modes, matching the three things that publish
# APKs in this repo:
#
#   version  — a versioned release. The body comes from changelog.md (see
#              parse_changelog.sh). Falls back to the commit log when the version
#              has no changelog section, so a release is never published blank.
#   nightly  — a rolling build from main (also used for manual test builds).
#              Summarises what changed since the previous nightly.
#   pr       — a pull-request build. Summarises the PR's commits and, where
#              possible, its linked issue.
#
# Usage:
#   release_notes.sh version <version> [changelog_file]
#   release_notes.sh nightly
#   release_notes.sh pr <number>
#
# Environment (all read defensively; missing values degrade rather than fail):
#   GITHUB_REPOSITORY, GITHUB_SHA, GH_TOKEN
#
# Every mode ends with an "APK" section describing exactly what was built, because
# these Releases are how people download the app — a bare "assets attached" note
# leaves the user guessing which of several files to install.

set -uo pipefail

MODE="${1:-}"
REPO="${GITHUB_REPOSITORY:-}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# `gh` is used for the parts that need the API (PR titles, commit ranges). Without a
# token, or without the CLI, those sections are skipped instead of failing the job.
have_gh() {
    command -v gh >/dev/null 2>&1 && [ -n "${GH_TOKEN:-}${GITHUB_TOKEN:-}" ]
}

# Sanitise arbitrary commit subjects for markdown: they routinely contain PR references
# like "feat(lyrics): x (#2)" and stray formatting characters.
first_line() {
    printf '%s' "$1" | head -n 1 | cut -c1-200
}

# ---------------------------------------------------------------- shared: APK block
print_apk_section() {
    cat <<'APKDOC'

---

### 📦 Which file do I install?

| File | Use this when |
| --- | --- |
| `Meld-Improved.apk` | **Almost everyone.** FOSS build: self-updater, on-device translation. No Google Cast. |
| `Meld-Improved-with-Google-Cast.apk` | You cast to a TV/Chromecast **and** have Google Play Services. |
| `Meld-Improved-izzy.apk` | IzzyOnDroid / F-Droid. No proprietary dependencies at all: no Cast, no updater, no on-device translation. |

All APKs are release builds, signed with the same key, and support `arm64-v8a`,
`armeabi-v7a`, `x86` and `x86_64`.

If Android refuses to install over an existing copy, the signing key changed —
uninstall the old version first (your library is restored from your YouTube Music
account, but downloaded files and local settings live in the app's storage).
APKDOC
}

# ---------------------------------------------------------------- mode: version
mode_version() {
    local version="${1:-}"
    local changelog="${2:-changelog.md}"

    if [ -z "$version" ]; then
        echo "release_notes.sh: version mode needs a version" >&2
        return 1
    fi

    local body=""
    if [ -x "$SCRIPT_DIR/parse_changelog.sh" ] && [ -f "$changelog" ]; then
        body="$(bash "$SCRIPT_DIR/parse_changelog.sh" "$version" "$changelog" 2>/dev/null || true)"
    fi

    if [ -n "$body" ]; then
        printf '%s\n' "$body"
    else
        # No changelog section: derive notes from commits rather than publishing empty
        # notes. `git describe` gives the previous tag when one exists.
        echo "> This version has no section in \`changelog.md\`, so the notes below are"
        echo "> generated from the commit history."
        echo
        local previous_tag
        previous_tag="$(git describe --tags --abbrev=0 2>/dev/null || true)"
        if [ -n "$previous_tag" ]; then
            echo "### Changes since $previous_tag"
            git log "$previous_tag..HEAD" --no-merges --pretty=format:'- %s' | head -40
            echo
        else
            echo "### Recent changes"
            git log --no-merges --pretty=format:'- %s' -40
            echo
        fi
        echo
    fi

    print_apk_section
}

# ---------------------------------------------------------------- mode: nightly
mode_nightly() {
    local sha="${GITHUB_SHA:-$(git rev-parse HEAD 2>/dev/null || echo unknown)}"
    local short_sha="${sha:0:7}"

    echo "Automated build of \`main\` at \`$short_sha\`."
    echo
    echo "> Nightlies are unreleased snapshots. They may be broken. Install the"
    echo "> versioned release instead unless you are specifically testing something"
    echo "> from the commits below."

    # The previous nightly's target commit is the useful baseline. It is stored as the
    # release's targetCommitish, so no extra state is needed.
    if have_gh && [ -n "$REPO" ]; then
        local previous_sha
        previous_sha="$(gh release view nightly --repo "$REPO" --json targetCommitish \
            --jq .targetCommitish 2>/dev/null || true)"
        if [ -n "$previous_sha" ] && [ "$previous_sha" != "$sha" ]; then
            echo
            echo "## Changes since the previous nightly"
            echo
            gh api "repos/$REPO/compare/$previous_sha...$sha" \
                --jq '.commits[] | "- \(.commit.message | split("\n")[0]) (`\(.sha[0:7])`)"' \
                2>/dev/null | head -40 || true
        fi
    fi

    # Always include the head commits: the compare above is unavailable on a first run,
    # on a force-push, or when the API is unreachable.
    echo
    echo "## Latest commits"
    echo
    { git log --no-merges --pretty=format:'- %s (`%h`)' -15 2>/dev/null || echo "- $sha"; } 
    echo

    print_apk_section
}

# ---------------------------------------------------------------- mode: pr
mode_pr() {
    local number="${1:-}"
    if [ -z "$number" ]; then
        echo "release_notes.sh: pr mode needs a pull request number" >&2
        return 1
    fi

    local title="" base_sha=""
    if have_gh && [ -n "$REPO" ]; then
        title="$(gh pr view "$number" --repo "$REPO" --json title --jq .title 2>/dev/null || true)"
        base_sha="$(gh pr view "$number" --repo "$REPO" --json baseRefOid --jq .baseRefOid 2>/dev/null || true)"
    fi

    # `pr_title_prefix.yml` prepends a literal "merge - " to every PR title, which is
    # meaningless once the PR title becomes a release title. Strip it.
    title="${title#merge - }"

    if [ -n "$title" ]; then
        echo "# $title"
        echo
    fi
    echo "Build of pull request #$number. **This is a test build, not a release.**"
    echo
    echo "It is published so the APK can be downloaded directly instead of as a zip"
    echo "artifact, and so a reviewer can install exactly what CI built."

    # Commits unique to the PR, when the base is known.
    if [ -n "$base_sha" ]; then
        local commits
        commits="$(git log "$base_sha..HEAD" --no-merges --pretty=format:'- %s' 2>/dev/null | head -30 || true)"
        if [ -n "$commits" ]; then
            echo
            echo "## Commits in this PR"
            echo
            printf '%s\n' "$commits"
            echo
        fi
    fi

    if have_gh && [ -n "$REPO" ]; then
        local body
        body="$(gh pr view "$number" --repo "$REPO" --json body --jq .body 2>/dev/null || true)"
        if [ -n "$body" ]; then
            echo
            echo "## Pull request description"
            echo
            # Keep it readable: cap the description so the release body stays scannable.
            printf '%s\n' "$body" | head -60
        fi

        local linked
        linked="$(gh pr view "$number" --repo "$REPO" --json closingIssuesReferences \
            --jq '.closingIssuesReferences[].number' 2>/dev/null || true)"
        if [ -n "$linked" ]; then
            echo
            echo "Closes: $(printf '#%s ' $linked)"
        fi
    fi

    print_apk_section
}

case "$MODE" in
    version) shift; mode_version "$@" ;;
    nightly) mode_nightly ;;
    pr) shift; mode_pr "$@" ;;
    *)
        echo "Usage: $0 {version <ver> [changelog] | nightly | pr <number>}" >&2
        exit 2
        ;;
esac
