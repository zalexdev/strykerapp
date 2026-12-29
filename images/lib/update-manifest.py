#!/usr/bin/env python3
"""stage audited images or update the reviewed metadata for a release"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys


VM = {"kernel": "Image", "initrd": "initrd.img", "rootfs": "rootfs.imgz"}
UML = {"uml_kernel": "linux-uml", "uml_stub": "stub_exe"}
CHROOT = "chroot64-debian.tar.gz"


def asset(path, url):
    if not url.startswith("https://") or not path.stat().st_size:
        sys.exit(f"invalid release asset: {url}")
    with path.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    return {"url": url, "sha256": digest, "size": path.stat().st_size}


def compatible(parent, key, version):
    for name in (key + "_v2", key):
        if name in parent and version >= parent[name].get("min_version_code", 0):
            return name
    sys.exit(f"no compatible {key} block for versionCode {version}")


def stage(args, manifest):
    out = args.images
    pub = out / "publish"
    core = compatible(manifest["core"], "debian", args.version_code)
    chroot = os.getenv("CHROOT_TAG", "chroot-main")
    rootless = os.getenv("ROOTLESS_TAG", "rootless-main")
    for tag in (chroot, rootless):
        if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9._-]*", tag):
            sys.exit(f"invalid release tag: {tag}")

    # ignore leftovers from older builds, including an old VM after CHROOT_ONLY
    records = {}
    for line in (out / "artifacts.tsv").read_text().splitlines():
        name, digest, size = line.split("\t")
        if name in records or Path(name).name != name:
            sys.exit(f"invalid artifact record: {name}")
        records[name] = (digest, int(size))
    for group in (VM, UML):
        names = set(group.values())
        if names.intersection(records) and not names.issubset(records):
            sys.exit(f"incomplete build: missing {sorted(names.difference(records))}")
    if CHROOT not in records:
        sys.exit("missing chroot tarball")

    if pub.exists():
        shutil.rmtree(pub)
    pub.mkdir()

    def place(directory, name, tag):
        dest = pub / tag / name
        dest.parent.mkdir(exist_ok=True)
        shutil.copyfile(out / directory / name, dest)
        item = asset(dest, f"{args.base_url}/{tag}/{name}")
        if (item["sha256"], item["size"]) != records[name]:
            sys.exit(f"artifact changed after the build: {name}")
        return item

    block = dict(manifest["core"][core], chroot64=place("", CHROOT, chroot))
    if "CHROOT_VERSION" in os.environ:
        block["version"] = os.environ["CHROOT_VERSION"]
    if not re.fullmatch(r"[A-Za-z0-9_-]+", block["version"]):
        sys.exit("invalid chroot marker")
    fragment = {"core": {core: block}}
    if "Image" in records:
        key = compatible(manifest, "rootless", args.version_code)
        release = (out / "vm/kernel.release").read_text().strip()
        if not release:
            sys.exit("missing kernel release")
        vm = {"version": rootless, "kernel_release": release}
        for directory, files in (("vm", VM), ("uml", UML)):
            for field, name in files.items():
                if name in records:
                    vm[field] = place(directory, name, rootless)
        fragment[key] = vm
        shutil.copyfile(out / "vm/Image.config", pub / rootless / "Image.config")
        for name in ("qemu-system-aarch64", "libslirp.so"):
            if (out / "prebuilt" / name).is_file():
                shutil.copyfile(out / "prebuilt" / name, pub / rootless / name)
        for name in records:
            if name.endswith(".deb"):
                place("drivers", name, "drivers")
        if (pub / "drivers").is_dir() and (out / "drivers/Packages.gz").is_file():
            shutil.copyfile(out / "drivers/Packages.gz", pub / "drivers/Packages.gz")
    (pub / "manifest-fragment.json").write_text(json.dumps(fragment, indent=2) + "\n")
    for name in ("BUILDINFO.txt", "packages.tsv", "artifacts.tsv"):
        shutil.copyfile(out / name, pub / name)
    return fragment


def apply_images(manifest, fragment, args):
    # verify the files the publish job received, not just the build job's JSON
    def checked(item, name):
        if not args.fragment:
            return item
        url = item["url"]
        base, tag, filename = url.rsplit("/", 2)
        if (not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9._-]*", tag) or filename != name
                or (args.base_url and f"{base}/{tag}" != args.base_url)
                or asset(args.fragment.parent / tag / name, url) != item):
            sys.exit(f"release asset mismatch: {name}")
        return item

    # never redirect core.chroot64 or core.chroot32: old clients read them directly
    (key, block), = fragment["core"].items()
    if key not in ("debian_v2", "debian") or not re.fullmatch(r"[A-Za-z0-9_-]+", block["version"]):
        sys.exit(f"invalid core block: {key}")
    current = manifest["core"][key]
    if block.get("min_version_code") != current.get("min_version_code"):
        sys.exit(f"compatibility changed for {key}")
    current.update(chroot64=checked(block["chroot64"], CHROOT), version=block["version"])
    for key in ("rootless_v2", "rootless"):
        if key not in fragment:
            continue
        vm = fragment[key]
        if not VM.keys() <= vm.keys() or not vm.get("kernel_release"):
            sys.exit("incomplete VM release")
        manifest[key].update(version=vm["version"], kernel_release=vm["kernel_release"])
        for field, name in (VM | UML).items():
            if field in vm:
                manifest[key][field] = checked(vm[field], name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--images", type=Path)
    mode.add_argument("--fragment", type=Path)
    mode.add_argument("--app", type=Path)
    parser.add_argument("--base-url")
    parser.add_argument("--version-code", type=int)
    parser.add_argument("--app-url")
    parser.add_argument("--app-version-code", type=int, default=0)
    parser.add_argument("--app-version-name", default="")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    original = args.manifest.read_text(encoding="utf-8")
    manifest = json.loads(original)
    if args.app:
        if not args.app_url or args.app_version_code <= 0 or not args.app_version_name.strip():
            parser.error("supply the APK URL, positive version code and version name")
        app = manifest["app"]
        if args.app_version_code < app["versionCode"]:
            parser.error("refusing to downgrade the app")
        if (args.app_version_code, args.app_version_name) != (app["versionCode"], app["versionName"]):
            app["changelog"] = ""
        app.update(asset(args.app, args.app_url), versionCode=args.app_version_code,
                   versionName=args.app_version_name)
    else:
        if args.images and not (args.base_url and args.version_code):
            parser.error("--images requires --base-url and --version-code")
        fragment = stage(args, manifest) if args.images else json.loads(args.fragment.read_text())
        apply_images(manifest, fragment, args)

    text = json.dumps(manifest, indent=2, ensure_ascii=False) + "\n"
    if text == original:
        print("manifest already up to date")
    elif args.dry_run:
        print("dry run, manifest unchanged")
    else:
        args.manifest.write_text(text, encoding="utf-8")


if __name__ == "__main__":
    main()
