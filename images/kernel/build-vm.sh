#!/bin/bash
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
. "$HERE/../lib/common.sh"

KVER=${KVER:-6.18.49}
JOBS=${JOBS:-$(nproc)}
ARCH_DIR=$WORK_DIR/vm
O=$ARCH_DIR/build
DEST=$OUT_DIR/vm

if [ -z "${TREE:-}" ] && [ -z "${KVER_FORCED:-}" ]; then
	for c in "$IMAGES_DIR/../../linux-um-arm64" "$IMAGES_DIR/../../mlu-arm64" \
	         "$HOME/linux-um-arm64" "$HOME/mlu-arm64"; do
		[ -f "$c/Makefile" ] && { TREE=$c; break; }
		[ -f "$c/linux/Makefile" ] && { TREE=$c/linux; break; }
	done
fi
if [ -n "${TREE:-}" ]; then
	[ -f "$TREE/Makefile" ] || die "no kernel tree at $TREE"
	SRC=$(cd "$TREE" && pwd)
else
	SRC=$ARCH_DIR/linux-$KVER
fi

CROSS_BARE=${CROSS_COMPILE:-aarch64-linux-gnu-}
CROSS=$CROSS_BARE
export ARCH=arm64
export CROSS_COMPILE=$CROSS

if command -v ccache >/dev/null 2>&1 && [ "${CCACHE:-1}" = 1 ]; then
	export CCACHE_DIR=${CCACHE_DIR:-$WORK_DIR/ccache}
	export CCACHE_MAXSIZE=${CCACHE_MAXSIZE:-20G}
	export CCACHE_SLOPPINESS=time_macros,include_file_mtime,include_file_ctime
	mkdir -p "$CCACHE_DIR"
	CROSS="ccache $CROSS"
	export CROSS_COMPILE=$CROSS
fi

need make curl xz tar bc flex bison sha256sum
command -v "${CROSS_BARE}gcc" >/dev/null \
	|| die "no ${CROSS_BARE}gcc (apt install gcc-aarch64-linux-gnu), or set CROSS_COMPILE="

mkdir -p "$ARCH_DIR" "$DEST"

series=v${KVER%%.*}.x
tarball=linux-$KVER.tar.xz
base=https://cdn.kernel.org/pub/linux/kernel/$series

if [ -n "${TREE:-}" ]; then
	say "source: $SRC"
	info "$(git -C "$SRC" log --oneline -1 2>/dev/null || echo 'not a git checkout')"
	info "kernel: $(make -C "$SRC" -s kernelversion 2>/dev/null)"
	if [ -n "$(git -C "$SRC" status --porcelain 2>/dev/null | head -1)" ]; then
		warn "the tree has uncommitted changes; this build is not reproducible"
	fi
else
	# https://cdn.kernel.org/pub/linux/kernel/v6.x/sha256sums.asc
	if [ "$KVER" = 6.18.49 ]; then
		KERNEL_SHA256=ae826f33111fea6f1d279dde7299d7463c8dfd204aeb75a8fb5432bc60a28191
	fi
	: "${KERNEL_SHA256:?supply KERNEL_SHA256 for a custom kernel version}"
	if [ -d "$SRC" ]; then
		rm --recursive --force "$SRC"
	fi
	if [ ! -f "$ARCH_DIR/$tarball" ]; then
		say "fetching $tarball"
		curl --fail --location --progress-bar --output "$ARCH_DIR/$tarball.part" "$base/$tarball"
		mv "$ARCH_DIR/$tarball.part" "$ARCH_DIR/$tarball"
	fi
	[ "$(sha256_of "$ARCH_DIR/$tarball")" = "$KERNEL_SHA256" ] || die "checksum mismatch for $tarball"
	say "unpacking"
	tar --directory="$ARCH_DIR" --extract --file="$ARCH_DIR/$tarball"
fi
[ -f "$SRC/Makefile" ] || die "no kernel source at $SRC"

mkdir -p "$O"

if [ -n "${TREE:-}" ]; then
	stamp="$SRC@$(git -C "$SRC" rev-parse HEAD 2>/dev/null || printf unknown)"
else
	stamp="linux-$KVER@$KERNEL_SHA256"
fi
had=$(cat "$O/.stryker-source" 2>/dev/null || true)
if [ -e "$O/.config" ] || [ -n "$(ls -A "$O" 2>/dev/null)" ]; then
	if [ "$had" != "$stamp" ]; then
		say "output directory holds objects from another source -- starting clean"
		info "was ${had:-unknown}"
		info "now $stamp"
		rm -rf "$O"
		mkdir -p "$O"
	fi
fi
printf '%s\n' "$stamp" > "$O/.stryker-source"

say "configuring ($(make -C "$SRC" -s kernelversion))"
make -C "$SRC" O="$O" -j"$JOBS" defconfig >/dev/null

FRAGMENTS=("$HERE/config/vm.config" "$HERE/config/wireless.config")
[ "${TRIM:-1}" = 1 ] && FRAGMENTS+=("$HERE/config/vm-trim.config")
for extra in ${EXTRA_CONFIG:-}; do
	[ -f "$extra" ] || die "no such config fragment: $extra"
	FRAGMENTS+=("$extra")
done
"$SRC"/scripts/kconfig/merge_config.sh -m -O "$O" "$O/.config" "${FRAGMENTS[@]}" >/dev/null
make -C "$SRC" O="$O" -j"$JOBS" olddefconfig >/dev/null

say "checking the configuration took"
required=(
	VIRTIO_BLK VIRTIO_NET VIRTIO_CONSOLE NET_9P_VIRTIO 9P_FS
	SERIAL_AMBA_PL011_CONSOLE USB_XHCI_PCI USBIP_VHCI_HCD BLK_DEV_LOOP
	PACKET CFG80211 MAC80211
	RTL8XXXU RTW88_8812AU RTW88_8821AU ATH9K_HTC CARL9170 MT7601U MT76x0U
	MT76x2U RT2800USB RTL8187
)
missing=
for sym in "${required[@]}"; do
	grep -qx "CONFIG_$sym=y" "$O/.config" || missing="$missing $sym"
done
if [ -n "$missing" ]; then
	die "these did not survive olddefconfig:$missing
  Almost always an unmet dependency -- run
    make -C $SRC O=$O ARCH=arm64 menuconfig
  and search (/) for one of them to see what it now wants. Do not just drop
  it from the check: every symbol in that list is something an install fails
  on rather than fails to build."
fi
info "all ${#required[@]} required symbols are built in"

say "building Image and modules with $JOBS jobs"
make -C "$SRC" O="$O" -j"$JOBS" Image modules

release=$(make -C "$SRC" O="$O" -s kernelrelease)
info "kernel release: $release"

say "collecting"
rm -rf "$DEST/modules"
make -C "$SRC" O="$O" -j"$JOBS" INSTALL_MOD_PATH="$DEST/modules" \
	INSTALL_MOD_STRIP=1 modules_install >/dev/null
rm -f "$DEST/modules/lib/modules/$release/build" \
      "$DEST/modules/lib/modules/$release/source"

cp -f "$O/arch/arm64/boot/Image" "$DEST/Image"
cp -f "$O/.config" "$DEST/Image.config"
printf '%s\n' "$release" > "$DEST/kernel.release"
printf '%s\n' "$stamp" > "$DEST/kernel.source"
record_artifact "$DEST/Image"

printf '\n'
printf '%-22s %s\n' "Image:"   "$(human "$(stat -c%s "$DEST/Image")")"
printf '%-22s %s\n' "modules:" "$(du -sh "$DEST/modules" | cut -f1)"
printf '%-22s %s\n' "release:" "$release"
printf '%-22s %s\n' "config:"  "$DEST/Image.config"
printf '\n%s\n' "next: images/rootfs/build.sh (it installs these modules and builds the initrd)"
