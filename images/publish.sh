#!/bin/bash
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
. "$HERE/lib/common.sh"

BASE=${1:?usage: publish.sh <base-url>}
REPO=${REPO:-$IMAGES_DIR/..}
MANIFEST=${MANIFEST:-$REPO/stryker_manifest.json}
PUB=$OUT_DIR/publish
[ -s "$OUT_DIR/artifacts.tsv" ] || die "no audited build, run images/build-all.sh"

# use the same compatibility floors as the app, not the latest APK version
if [ -z "${VERSION_CODE:-}" ]; then
	while read -r field value; do
		if [ "$field" = versionCode ]; then VERSION_CODE=$value; break; fi
	done < "$REPO/app/build.gradle"
fi
[[ ${VERSION_CODE:-} =~ ^[1-9][0-9]*$ ]] || die "missing versionCode in app/build.gradle"

args=()
if [ "${APPLY:-0}" != 1 ] || [ "${DRY_RUN:-0}" = 1 ]; then
	args+=(--dry-run)
fi
python3 -I "$HERE/lib/update-manifest.py" "$MANIFEST" --images "$OUT_DIR" \
	--base-url "${BASE%/}" --version-code "$VERSION_CODE" "${args[@]}"

printf 'manifest block: %s\n' "$PUB/manifest-fragment.json"
