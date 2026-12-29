#!/bin/bash
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
. "$HERE/lib/common.sh"

need_root
mkdir --parents "$OUT_DIR"
# only the final audit can make this run eligible for publication
rm --force "$OUT_DIR/artifacts.tsv" "$OUT_DIR/artifacts.pending"
export ARTIFACTS_FILE="$OUT_DIR/artifacts.pending"
: > "$ARTIFACTS_FILE"

if [ "${CHROOT_ONLY:-0}" != 1 ]; then
	say "1/4  the VM kernel"
	bash "$HERE/kernel/build-vm.sh"
	if [ "${SKIP_UML:-0}" != 1 ]; then
		say "2/4  the UML kernel"
		bash "$HERE/kernel/build-uml.sh" || warn "no UML build, see the error above"
	fi
fi

say "3/4  the Debian system"
bash "$HERE/rootfs/build.sh"
if [ "${CHROOT_ONLY:-0}" != 1 ]; then
	bash "$HERE/rootfs/audit.sh" "$OUT_DIR/vm/rootfs.img"
	if [ "${SKIP_DRIVERS:-0}" != 1 ]; then
		say "4/4  the out-of-tree driver packages"
		bash "$HERE/drivers/add-driver.sh" all || warn "some optional drivers did not build"
	fi
else
	bash "$HERE/rootfs/audit.sh" "$WORK_DIR/rootfs/tree"
fi

{
	printf 'source %s\n' "${GITHUB_SHA:-$(git -C "$HERE" rev-parse HEAD 2>/dev/null || printf unknown)}"
	printf 'builder %s\nbinfmt %s\n' "${BUILDER:-local}" "${BINFMT:-local}"
	printf 'suite %s\nsnapshot %s\nepoch %s\n' "${SUITE:-trixie}" "${SNAPSHOT:-live}" "$SOURCE_DATE_EPOCH"
	if [ "${CHROOT_ONLY:-0}" = 1 ]; then
		printf 'CHROOT_ONLY=1 '
	else
		printf 'kernel %s\n' "$(< "$OUT_DIR/vm/kernel.release")"
		printf 'kernel source %s\n' "$(< "$OUT_DIR/vm/kernel.source")"
		printf 'SKIP_UML=%s SKIP_DRIVERS=%s ' "${SKIP_UML:-0}" "${SKIP_DRIVERS:-0}"
	fi
	printf 'images/build-all.sh\n'
} > "$OUT_DIR/BUILDINFO.txt"
mv "$ARTIFACTS_FILE" "$OUT_DIR/artifacts.tsv"
printf '\n%s\n' "next: images/publish.sh <base-url>   (writes the manifest block)"
