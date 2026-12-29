# The kernels and root filesystems Stryker runs

[issue #79](https://github.com/zalexdev/strykerapp/issues/79) covers the image scripts.
they do not build every file in the APK.
QEMU and libslirp remain prebuilt inputs.
UML needs an external source tree and an Android NDK.

## what CI does with this

[Chroot](../.github/workflows/chroot.yml) runs `images/build-all.sh` on two independent runners.
each runner builds the Debian archive, VM kernel, initrd and disk in a privileged container.
CI pins the builder, binfmt, kernel archive and Debian snapshot.
it skips UML and optional drivers.
the guest uses live Debian repositories after installation.

`BUILDINFO.txt` records the build inputs, `packages.tsv` lists guest packages and `artifacts.tsv` records sizes and SHA-256 values.
only a successful audit makes the build available to `images/publish.sh`.
`compare` checks the SHA-256 values of all nine release files, not the GitHub ZIP archives.
a difference stops publication. the publish job checks the downloaded files against the second build again.

the archive omits the `ldconfig` cache of device and inode numbers but keeps `/etc/ld.so.cache`.
`mkfs.ext4 -d` copies the tree without a writable mount. use e2fsprogs 1.47.2 as in CI.
the disk uses a fixed clock, a UUID and a directory hash seed derived from the archive and kernel release.

only a manual run on `main` with `publish` enabled creates a release.
tags use `<prefix>-<run-id>`, with `chroot` as the default prefix.
retries keep the tag so a failed job can use files from the same run.
the release keeps the previous URLs intact while you review the new manifest.
allow GitHub Actions to create pull requests under Settings → Actions → General → Workflow permissions.

for a local build, create the output directory as your user before you run the privileged steps.
use Python 3.11 or later to stage the files:

```sh
mkdir --parents images/out/
sudo SNAPSHOT=20261201T000000Z SKIP_UML=1 SKIP_DRIVERS=1 images/build-all.sh
CHROOT_TAG='<tag>' ROOTLESS_TAG='<tag>' images/publish.sh 'https://github.com/<owner>/<repo>/releases/download'
```

`images/publish.sh` stages files under `images/out/publish/` without uploading them.
set `APPLY=1` to update the local manifest too.
`CHROOT_ONLY=1` on `images/build-all.sh` skips the kernels and disk, even if an earlier run left VM files.
`CHROOT_VERSION` changes the compatibility marker only when existing installations need a new tree.
older clients still read `core.chroot64` and `core.chroot32` directly.

run the offline tests without root or network access:

```sh
python3 -I -B -m unittest discover --start-directory images/tests --verbose
```

## What it makes

| file | engine | what it is |
|---|---|---|
| `Image` | rootless VM | arm64 kernel for `qemu-system-aarch64 -M virt` |
| `initrd.img` | rootless VM | initramfs for that kernel |
| `rootfs.imgz` | rootless VM | Debian arm64, ext4, gzipped |
| `linux-uml`, `stub_exe` | UML | the same kernel as an Android executable |
| `umusb` | UML | the USB/IP server, shipped in the APK as `libumusb.so` |
| `chroot64-debian.tar.gz` | chroot | the same Debian, as a tarball |
| `stryker-driver-*.deb` | either | out-of-tree WiFi drivers, installed on demand |

a local build can use one arm64 UML checkout for both kernels.
`ARCH=um SUBARCH=arm64` selects UML, and `ARCH=arm64` selects the VM kernel.
this keeps both kernels on the same driver and mac80211 revisions.
CI builds only the VM kernel and keeps the existing UML entries.

The port's changes outside `arch/um` are two added `#include` lines, in
`arch/arm64/kernel/module-plts.c` and `arch/arm64/lib/insn.c`, both so the UML
build can see declarations it otherwise misses. An `ARCH=arm64` build from that
tree is therefore the upstream kernel of whatever it is based on.

set `KVER_FORCED=1` to skip automatic detection of a local kernel tree.
without `TREE`, the VM build checks Linux 6.18.49 against the pinned kernel.org checksum.
for a different archive, supply both `KVER` and `KERNEL_SHA256`.

## requirements

use the Debian packages in the [CI build step](../.github/workflows/chroot.yml).
local builds also need arm64 binfmt registration and root access for mounts and device nodes.
`dpkg-dev` supplies the package index tool for optional local drivers.
`build-uml.sh` reports where it looked for the Android NDK if it cannot find one.

## The three things this changed, and why

### Drivers are in the kernel, not in a module tree

Four issues in the tracker are one arrangement failing four ways. The shipped
`Image` was Debian's own package and the drivers were modules in
`/lib/modules`, so a working adapter depended on that tree being present, on
it matching the running kernel, and on `depmod` having been run — three things
that can each fail independently on a phone, silently, after the dongle is
already plugged in. The app grew code to unpack modules out of the initrd at
runtime to cope with it.

`kernel/config/wireless.config` builds every USB adapter's driver in, `=y`. A
built-in driver cannot be missing. It costs about 6 MB of `Image`, once.

That fixes the driver half. The firmware half was a separate gap: in trixie the
ath9k_htc and MediaTek firmware moved into packages of their own, so an image
built without naming them has a working `ath9k_htc` driver and no firmware for
it — the AR9271 enumerates and then reports "Target is unresponsive". Both are
in `rootfs/packages.list` now, along with `wireless-regdb`, whose absence
leaves the kernel on the most restrictive regulatory domain and silently
removes channels 12–14 and all of 5 GHz.

| issue | adapter | what was actually wrong |
|---|---|---|
| #73 | RTL8192EU (TL-WN821N v5/v6) | no injection-capable driver; now built in, and `rtl8192eu` is a package |
| #82 | RTL8812AU (ALFA) | `rtw88_8812au` was not in Debian's module set, though its firmware was |
| #83 | AR9271 | driver present, `firmware-ath9k-htc` absent |
| #86 | MT7610U | driver present, `firmware-mediatek` absent |

Rarer chips, and the forks that inject where the in-tree driver only
associates, are `.deb` packages built by `drivers/add-driver.sh` — installed
with `apt install stryker-driver-rtl8812au`, not carried by everyone.

### SSH is the transport

Both engines used to be reached the same way:

```
socat TCP-LISTEN:1050,fork EXEC:/bin/sh
```

the old loopback port gave other apps root access to the guest without authentication.
every copy also had the same root password hash in `/etc/shadow` and `PasswordAuthentication yes`.

now the root password stays locked and `sshd` accepts only keys.
the app generates a key pair on the phone and puts the public key in the share.
`stryker-guest-init` installs it before `sshd` starts.
the guest generates unique host keys at first boot and sends the fingerprint through the share.
this lets the app pin the host key instead of trusting the first response.

`rootfs/audit.sh` fails a build that reintroduces any of this.

### Nothing from the build machine

`rootfs/audit.sh` checks the tree after `rootfs/scrub.sh` and checks the final VM disk separately.
`lib/common.sh` sets `KBUILD_BUILD_USER`, `KBUILD_BUILD_HOST` and `KBUILD_BUILD_TIMESTAMP` so `/proc/version` does not expose the builder's identity.

The audit cannot prove an image is clean. It checks the places where things of
this kind have actually turned up, and it is written to be read and added to.

## Layout

```
images/
  build-all.sh          everything, in dependency order (CHROOT_ONLY=1 for just the chroot)
  publish.sh            checksums + the stryker_manifest.json block (APPLY=1 writes it)
  lib/common.sh         identity pinning, deterministic tar/gzip
  lib/update-manifest.py  writes a built artifact into stryker_manifest.json
  kernel/
    build-vm.sh         arm64 Image for qemu -M virt
    build-uml.sh        ARCH=um SUBARCH=arm64, against bionic, static
    config/
      vm.config         what -M virt needs, and what to leave out
      uml.config        what a kernel with no hardware needs
      vm-trim.config    optional VM kernel exclusions
      wireless.config   every USB adapter -- shared by both kernels
  tools/
    build-umusb.sh      the USB/IP server, bionic + static, for the app
  rootfs/
    build.sh            debootstrap -> tarball + ext4 + initrd
    packages.list       what goes in, with the reason for each addition
    guest/              the guest's own init, sshd config, systemd unit
    scrub.sh / audit.sh
  drivers/
    add-driver.sh       out-of-tree driver -> .deb
    drivers.list        the ones it knows about
```

### USB passthrough is two halves, and only one of them differs

A device plugged into the phone reaches either guest, and the app asks for it
the same way in both: an app may not open `/dev/bus/usb`, so it asks the user
and is handed a descriptor that is already open. What happens to that descriptor
afterwards is where the engines part.

The VM hands it straight to QEMU, which builds a `usb-host` device on its
emulated xHCI controller. UML has no emulated hardware and so no controller to
attach anything to; its only USB transport is USB/IP, where `vhci-hcd` is a root
hub whose wire is a socket. `umusb` is the server on the other end of that
socket, driving the real device through `USBDEVFS_*` ioctls on the descriptor
the app was given. The guest dials *out* to reach it — 10.0.2.2, which passt
maps onto the phone's loopback — because `attach_store()` looks the socket up in
the file table of whoever writes to sysfs, so it has to be a socket the guest
itself owns. An inherited descriptor is simpler and cannot work.

both `vm.config` and `uml.config` set `CONFIG_USBIP_VHCI_HCD`.
the class drivers can differ, so enumeration alone does not prove that both engines support the device.

A device that binds no driver is still not a failure: both guests give it a
`/dev/bus/usb` node, which is what libusb opens and what `docker run --device`
takes.

## build order

`build-all.sh` builds the VM kernel before the rootfs.
without its modules, the initrd build stops instead of shipping an incomplete disk (#82).
optional driver packages need the kernel build tree, not only headers with the same version.
