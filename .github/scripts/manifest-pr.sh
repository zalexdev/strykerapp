#!/bin/bash
# Propose a stryker_manifest.json change as a pull request.
#
# The manifest pins the sha256 of every download, so it is never written by a
# build: it is reviewed. A workflow builds the artifact, runs
# images/lib/update-manifest.py, and hands the result to this, which puts the
# diff in front of a human before the app starts trusting it.
#
# usage: manifest-pr.sh <branch> <title> [extra-body-file]
set -euo pipefail

BRANCH=${1:?usage: manifest-pr.sh <branch> <title> [extra-body-file]}
TITLE=${2:?usage: manifest-pr.sh <branch> <title> [extra-body-file]}
EXTRA=${3:-}

cd "$(dirname "$0")/../.."
MANIFEST=stryker_manifest.json

case "$BRANCH" in
	(manifest/*) ;;
	(*) printf 'manifest-pr.sh: branch must start with manifest/\n' >&2; exit 1 ;;
esac
git check-ref-format "refs/heads/$BRANCH"

# do not replace staged changes or include them in the manifest commit
if ! git diff --cached --quiet; then
	printf 'manifest-pr.sh: index already contains staged changes\n' >&2
	exit 1
fi

git add -- "$MANIFEST"
if git diff --cached --quiet -- "$MANIFEST"; then
	printf 'manifest-pr.sh: %s is unchanged -- nothing to propose\n' "$MANIFEST"
	exit 0
fi

: "${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is required}"
BODY='check the SHA-256 values against the release before you merge'
if [ -n "$EXTRA" ] && [ -f "$EXTRA" ]; then
	printf -v BODY '%s\n\n<details><summary>build</summary>\n\n%s\n%s\n%s\n\n</details>' \
		"$BODY" '```' "$(< "$EXTRA")" '```'
fi

git switch --create "$BRANCH"
git -c user.name='github-actions[bot]' \
	-c user.email='41898282+github-actions[bot]@users.noreply.github.com' \
	commit --message="$TITLE" -- "$MANIFEST"
# an empty lease requires a new branch even if another run races this push
git push --force-with-lease="refs/heads/$BRANCH:" origin "HEAD:refs/heads/$BRANCH"

gh pr create --repo "$GITHUB_REPOSITORY" --base main --head "$BRANCH" \
	--title="$TITLE" --body="$BODY"
