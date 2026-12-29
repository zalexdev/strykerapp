#!/bin/bash
set -euo pipefail

# a retry can recover a failed PR, but cannot change a single asset
: "${TAG:?}" "${GITHUB_REPOSITORY:?}"
options=()
while [[ ${1:-} != -- ]]; do
	options+=("${1:?expected -- before release files}")
	shift
done
shift
: "${1:?missing release files}"
if ! release=$(gh release view "$TAG" --repo "$GITHUB_REPOSITORY" --json assets,isDraft); then
	gh release create "$TAG" --repo "$GITHUB_REPOSITORY" "${options[@]}" "$@"
	release=$(gh release view "$TAG" --repo "$GITHUB_REPOSITORY" --json assets,isDraft)
fi

# an interrupted upload can leave a draft. never publish someone else's draft
if ! jq --exit-status '.isDraft == false' <<< "$release" >/dev/null; then
	printf '::error::review the draft for %s before retrying\n' "$TAG" >&2
	exit 1
fi

for file in "$@"; do
	digest=$(sha256sum "$file")
	if ! jq --exit-status --arg name "${file##*/}" --arg sha "sha256:${digest%% *}" \
		'any(.assets[]; .name == $name and .digest == $sha)' <<< "$release" >/dev/null; then
		printf '::error::missing or different release asset: %s\n' "$file" >&2
		exit 1
	fi
done
