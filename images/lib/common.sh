IMAGES_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
OUT_DIR=${OUT_DIR:-$IMAGES_DIR/out}
WORK_DIR=${WORK_DIR:-$IMAGES_DIR/work}

say()  { printf '\n== %s ==\n' "$*"; }
info() { printf '   %s\n' "$*"; }
warn() { printf '   ! %s\n' "$*" >&2; }
die()  { printf '%s: %s\n' "${0##*/}" "$*" >&2; exit 2; }

need() {
	local missing=
	for t in "$@"; do
		command -v "$t" >/dev/null 2>&1 || missing="$missing $t"
	done
	[ -z "$missing" ] || die "missing tools:$missing"
}

need_root() {
	[ "$(id --user)" = 0 ] || die "run as root: this mounts loop devices and makes device nodes"
}

export KBUILD_BUILD_USER=${KBUILD_BUILD_USER:-stryker}
export KBUILD_BUILD_HOST=${KBUILD_BUILD_HOST:-images}
export KBUILD_BUILD_TIMESTAMP=${KBUILD_BUILD_TIMESTAMP:-"Thu Jan  1 00:00:00 UTC 1970"}
export SOURCE_DATE_EPOCH=${SOURCE_DATE_EPOCH:-0}

# use the same compressor regardless of which tools the host has installed
gz() { gzip --best --no-name; }

pack_chroot() {
	local out=$1 dir=$2
	# rewrite member and hard link names, not relative symlink targets
	tar --create \
	    --directory="$dir" \
	    --owner=root --group=root --numeric-owner \
	    --mtime="@${SOURCE_DATE_EPOCH}" \
	    --sort=name \
	    --format=gnu \
	    --transform='flags=rh;s,^\./,release/,' --transform='flags=rh;s,^\.$,release,' \
	    . | gz > "$out"
}

pack_ext4() (
	local tree=$1 img=$2 size_mb=$3 uuid=$4
	# e2fsprogs 1.47.2 clamps inode times but treats epoch zero as the current time
	export LC_ALL=C
	if [ "$SOURCE_DATE_EPOCH" = 0 ]; then export SOURCE_DATE_EPOCH=1; fi
	rm --force "$img"
	mkfs.ext4 -q -b 4096 -L stryker -U "$uuid" -E "hash_seed=$uuid" \
	    -d "$tree" "$img" "${size_mb}M"
	resize2fs -M "$img"
	e2fsck -f -n "$img"
)

sha256_of() { sha256sum < "$1" | cut --delimiter=' ' --fields=1; }

record_artifact() {
	local file=$1
	# a standalone rebuild invalidates the last audit
	if [ -z "${ARTIFACTS_FILE:-}" ]; then
		rm --force "$OUT_DIR/artifacts.tsv"
		return
	fi
	printf '%s\t%s\t%s\n' "$(basename "$file")" "$(sha256_of "$file")" \
		"$(stat --format=%s "$file")" >> "$ARTIFACTS_FILE"
}

human() { numfmt --to=iec --suffix=B "$1" 2>/dev/null || echo "$1"; }
