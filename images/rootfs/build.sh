#!/bin/bash
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
. "$HERE/../lib/common.sh"

SUITE=${SUITE:-trixie}
MIRROR=${MIRROR:-http://deb.debian.org/debian}
SECURITY=http://security.debian.org/debian-security
if [ -n "${SNAPSHOT:-}" ]; then
	[[ $SNAPSHOT =~ ^[0-9]{8}T[0-9]{6}Z$ ]] || die "invalid snapshot date"
	MIRROR=https://snapshot.debian.org/archive/debian/$SNAPSHOT
	SECURITY=https://snapshot.debian.org/archive/debian-security/$SNAPSHOT
fi
SIZE_MB=${SIZE_MB:-6144}
# TREE can point to the kernel checkout, never use it for the disposable rootfs
TREE=$WORK_DIR/rootfs/tree
VMOUT=$OUT_DIR/vm

# CHROOT_ONLY skips the 6 GB disk image and never reads a previous kernel build
CHROOT_ONLY=${CHROOT_ONLY:-0}
chroot_only() { [ "$CHROOT_ONLY" = 1 ]; }

need_root
need debootstrap dpkg-query python3 gzip tar chroot
KREL=
MODDIR=
if ! chroot_only; then
	need mkfs.ext4 resize2fs e2fsck
	[ -s "$VMOUT/kernel.release" ] || die "build the VM kernel first or set CHROOT_ONLY=1"
	KREL=$(< "$VMOUT/kernel.release")
	MODDIR=$VMOUT/modules/lib/modules/$KREL
	[ -d "$MODDIR" ] && [ -s "$VMOUT/Image.config" ] || die "missing modules or config for $KREL"
fi
QEMU=$(command -v qemu-aarch64-static || true)
[ -n "$QEMU" ] || die "missing qemu-aarch64-static (apt install qemu-user-static)"
BINFMT_DIR=${BINFMT_DIR:-/proc/sys/fs/binfmt_misc}
grep -q enabled "$BINFMT_DIR/qemu-aarch64" 2>/dev/null || die \
"qemu-aarch64 binfmt is not registered, so the arm64 chroot cannot run.
  systemctl restart binfmt-support
  or: docker run --privileged --rm tonistiigi/binfmt --install arm64"

mkdir --parents "$WORK_DIR/rootfs" "$OUT_DIR" "$VMOUT"

APT_CACHE=${APT_CACHE:-$WORK_DIR/apt-cache}
mkdir -p "$APT_CACHE"

cleanup() {
	umount -l "$TREE/var/cache/apt/archives" 2>/dev/null || true
	for m in dev/pts dev proc sys; do
		umount -l "$TREE/$m" 2>/dev/null || true
	done
}
trap cleanup EXIT

REUSE=0
if [ "${KEEP_TREE:-0}" = 1 ] && [ -s "$TREE/var/lib/dpkg/status" ]; then
	REUSE=1
	say "reusing the tree at $TREE"
else
	say "debootstrap $SUITE (stage 1)"
	rm -rf "$TREE"
	mkdir -p "$TREE/usr/bin"
	debootstrap --arch=arm64 --foreign --variant=minbase --include=ca-certificates \
		--cache-dir="$APT_CACHE" "$SUITE" "$TREE" "$MIRROR"
fi

cp -f "$QEMU" "$TREE/usr/bin/"

if [ "$REUSE" = 0 ]; then
	say "debootstrap (stage 2, under qemu)"
	chroot "$TREE" /debootstrap/debootstrap --second-stage

	say "installing packages"
	mkdir -p "$TREE"/{proc,sys,dev,dev/pts}
	mount -t proc proc "$TREE/proc"
	mount --rbind /sys "$TREE/sys"
	mount --rbind /dev "$TREE/dev"
	printf 'nameserver 1.1.1.1\n' > "$TREE/etc/resolv.conf"

	sources() {
		printf 'deb %s %s main contrib non-free non-free-firmware\n' \
			"$1" "$SUITE" "$1" "${SUITE}-updates" "$2" "${SUITE}-security" \
			> "$TREE/etc/apt/sources.list"
	}
	sources "${SNAPSHOT:+[check-valid-until=no] }$MIRROR" "${SNAPSHOT:+[check-valid-until=no] }$SECURITY"

	printf '#!/bin/sh\nexit 101\n' > "$TREE/usr/sbin/policy-rc.d"
	chmod +x "$TREE/usr/sbin/policy-rc.d"

	mkdir -p "$TREE/var/cache/apt/archives"
	mount --bind "$APT_CACHE" "$TREE/var/cache/apt/archives"

	PKGS=$(grep -vE '^\s*(#|$)' "$HERE/packages.list" | tr '\n' ' ')
	chroot "$TREE" /bin/bash -c "
		set -e
		export DEBIAN_FRONTEND=noninteractive
		apt-get --error-on=any update --quiet
		apt-get install --assume-yes --no-install-recommends $PKGS
	"
	# the snapshot pins the build, not security updates on installed systems
	if [ -n "${SNAPSHOT:-}" ]; then
		sources http://deb.debian.org/debian http://security.debian.org/debian-security
	fi

	cleanup
fi

say "checking every command the guest calls is present"
missing=
for c in sshd ssh-keygen resize2fs e2fsck ps ip iw iptables mount sed grep \
         hostname aircrack-ng airodump-ng aireplay-ng airmon-ng reaver wash \
         bully pixiewps mdk4 hydra nmap macchanger hcxdumptool hcxpcapngtool \
         tcpdump socat python3 depmod modprobe; do
	# Debian alternatives use absolute links into /etc/alternatives. Checking
	# $TREE/usr/sbin/iptables from the host resolves those links against the
	# host's /etc, so ask the guest shell instead.
	# shellcheck disable=SC2016 # the guest expands $1
	chroot "$TREE" /bin/sh -c \
		'PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; command -v "$1" >/dev/null 2>&1' sh "$c" ||
		missing="$missing $c"
done
[ -z "$missing" ] || die "the image would be missing:$missing
  Each of these is called by the guest's init or by a screen in the app, so an
  image without one boots and then fails at the moment a user presses a
  button. Add the package that carries it to packages.list."
info "all present"

say "configuring"

install -m 755 "$HERE/guest/stryker-guest-init" "$TREE/usr/local/sbin/stryker-guest-init"
install -m 755 "$HERE/guest/stryker-init"       "$TREE/stryker-init"
install -d -m 755 "$TREE/etc/ssh/sshd_config.d"
install -m 644 "$HERE/guest/sshd_stryker.conf"  "$TREE/etc/ssh/sshd_config.d/10-stryker.conf"
install -m 644 "$HERE/guest/stryker-guest.service" \
               "$TREE/etc/systemd/system/stryker-guest.service"
mkdir -p "$TREE/etc/systemd/system/multi-user.target.wants"
ln -sf ../stryker-guest.service \
	"$TREE/etc/systemd/system/multi-user.target.wants/stryker-guest.service"

rm -f "$TREE/etc/systemd/system/stryker-agent.service" \
      "$TREE/etc/systemd/system/multi-user.target.wants/stryker-agent.service" \
      "$TREE/etc/systemd/system/stryker-sshkeys.service" \
      "$TREE/etc/systemd/system/multi-user.target.wants/stryker-sshkeys.service" \
      "$TREE/usr/local/sbin/stryker-agentd"

install -d -m 755 "$TREE/usr/local/lib/stryker"
install -m 755 "$HERE/guest/systemctl-shim" "$TREE/usr/local/lib/stryker/systemctl"

install -m 644 "$HERE/guest/stryker_profile.sh" "$TREE/etc/stryker_profile.sh"
for rc in "$TREE/etc/profile" "$TREE/root/.bashrc"; do
	grep -q stryker_profile "$rc" 2>/dev/null && continue
	printf '\n[ -f /etc/stryker_profile.sh ] && . /etc/stryker_profile.sh\n' >> "$rc"
done

printf 'stryker\n' > "$TREE/etc/hostname"
printf '127.0.0.1\tlocalhost stryker\n::1\t\tlocalhost\n' > "$TREE/etc/hosts"

cat > "$TREE/etc/fstab" <<'EOF'
LABEL=stryker / ext4 defaults,noatime,errors=remount-ro 0 1
strykershare /sdcard/Stryker 9p trans=virtio,version=9p2000.L,msize=262144,nofail,x-systemd.device-timeout=5 0 0
EOF
mkdir -p "$TREE/sdcard/Stryker" "$TREE/host" "$TREE/root/.ssh"
chmod 700 "$TREE/root/.ssh"

mkdir -p "$TREE/etc/systemd/network"
cat > "$TREE/etc/systemd/network/10-eth.network" <<'EOF'
[Match]
Name=eth0 en*

[Network]
DHCP=yes
EOF
chroot "$TREE" systemctl enable systemd-networkd.service >/dev/null 2>&1 || true

chroot "$TREE" systemctl disable systemd-networkd-wait-online.service >/dev/null 2>&1 || true
chroot "$TREE" systemctl mask   systemd-networkd-wait-online.service >/dev/null 2>&1 || true
chroot "$TREE" systemctl mask   NetworkManager-wait-online.service   >/dev/null 2>&1 || true
chroot "$TREE" systemctl enable ssh.service                          >/dev/null 2>&1 || true

mkdir -p "$TREE/etc/systemd/system/serial-getty@ttyAMA0.service.d"

# prune-firmware.sh uses its static list when CHROOT_ONLY skips the module tree
bash "$HERE/prune-firmware.sh" "$TREE" "${MODDIR:-}"
bash "$HERE/scrub.sh" "$TREE"
bash "$HERE/audit.sh" "$TREE"
dpkg-query --admindir="$TREE/var/lib/dpkg/" --show > "$OUT_DIR/packages.tsv"

say "packing the chroot tarball"
pack_chroot "$OUT_DIR/chroot64-debian.tar.gz" "$TREE"
python3 -I "$HERE/../lib/check-chroot.py" "$OUT_DIR/chroot64-debian.tar.gz"
record_artifact "$OUT_DIR/chroot64-debian.tar.gz"

if chroot_only; then
	exit 0
fi

build_initrd() {
	say "installing kernel modules ($KREL)"
	mkdir -p "$TREE/lib/modules"
	rm -rf "$TREE"/lib/modules/*
	cp -a "$VMOUT/modules/lib/modules/$KREL" "$TREE/lib/modules/"
	rm -f "$TREE"/boot/initrd.img-* "$TREE"/boot/config-*
	mount -t proc proc "$TREE/proc" 2>/dev/null || true
	chroot "$TREE" depmod -a "$KREL"

	say "building the initrd"
	install -m 644 "$VMOUT/Image.config" "$TREE/boot/config-$KREL"

	mkdir -p "$TREE/etc/initramfs-tools"
	cat > "$TREE/etc/initramfs-tools/initramfs.conf" <<'EOF'
MODULES=list
BUSYBOX=auto
COMPRESS=zstd
DEVICE=
NFS=no
RUNSIZE=10%
EOF
	: > "$TREE/etc/initramfs-tools/modules"
	mount -t sysfs sysfs "$TREE/sys" 2>/dev/null || true
	chroot "$TREE" update-initramfs -c -k "$KREL" 2>&1 | sed 's/^/   /' \
		|| chroot "$TREE" mkinitramfs -o "/boot/initrd.img-$KREL" "$KREL"
	umount -l "$TREE/sys" 2>/dev/null || true
	[ -f "$TREE/boot/initrd.img-$KREL" ] || die "no initrd was produced for $KREL"
	cp -f "$TREE/boot/initrd.img-$KREL" "$VMOUT/initrd.img"
	record_artifact "$VMOUT/initrd.img"
	umount -l "$TREE/proc" 2>/dev/null || true
	info "initrd: $(human "$(stat -c%s "$VMOUT/initrd.img")")"
}
build_initrd

say "packing the VM image (${SIZE_MB} MB, then shrunk)"
IMG=$VMOUT/rootfs.img
# stable per chroot and kernel, without sharing one UUID across all releases
seed=$(sha256_of "$OUT_DIR/chroot64-debian.tar.gz")
seed=$(printf '%s:%s' "$seed" "$KREL" | sha256sum)
uuid=${seed:0:8}-${seed:8:4}-${seed:12:4}-${seed:16:4}-${seed:20:12}
mkdir --parents "$TREE"/{dev,proc,sys,tmp,host,sdcard/Stryker}
chmod 1777 "$TREE/tmp"
[ -c "$TREE/dev/console" ] || mknod "$TREE/dev/console" c 5 1
[ -c "$TREE/dev/null" ] || mknod --mode=666 "$TREE/dev/null" c 1 3
[ -c "$TREE/dev/tty" ] || mknod --mode=666 "$TREE/dev/tty" c 5 0
pack_ext4 "$TREE" "$IMG" "$SIZE_MB" "$uuid"

say "compressing"
gz < "$IMG" > "$VMOUT/rootfs.imgz"
record_artifact "$VMOUT/rootfs.imgz"

cleanup
trap - EXIT

printf '\n'
printf '%-26s %s\n' "chroot tarball:" "$(human "$(stat -c%s "$OUT_DIR/chroot64-debian.tar.gz")")"
printf '%-26s %s\n' "vm image, unshrunk:" "${SIZE_MB} MiB"
printf '%-26s %s\n' "vm image, shrunk:" "$(human "$(stat -c%s "$IMG")")"
printf '%-26s %s\n' "vm image, compressed:" "$(human "$(stat -c%s "$VMOUT/rootfs.imgz")")"
[ -f "$VMOUT/initrd.img" ] && printf '%-26s %s\n' "initrd:" "$(human "$(stat -c%s "$VMOUT/initrd.img")")"
printf '\n%s\n' "check it before publishing:  sudo images/rootfs/audit.sh $IMG"
