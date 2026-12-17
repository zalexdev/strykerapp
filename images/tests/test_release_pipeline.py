"""Offline regression checks for image and app releases."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import unittest


REPO = Path(__file__).resolve().parents[2]


class ReleasePipelineTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.work = Path(self.temp.name)
        self.manifest = self.work / "stryker_manifest.json"
        shutil.copy2(REPO / "stryker_manifest.json", self.manifest)
        self.before = json.loads(self.manifest.read_text())
        (self.work / "app").mkdir()
        (self.work / "app/build.gradle").write_text('versionCode 651\n')

    def run_command(self, args, env=None, success=True):
        clean = dict(os.environ)
        for key in ("OUT_DIR", "REPO", "MANIFEST", "CHROOT_VERSION", "VERSION_CODE",
                    "APPLY", "DRY_RUN", "CHROOT_TAG", "ROOTLESS_TAG"):
            clean.pop(key, None)
        clean.update(env or {})
        result = subprocess.run(args, cwd=self.work, env=clean, text=True,
                                capture_output=True)
        if success:
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        else:
            self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        return result

    def make_archive(self, merged=True, root="release"):
        tree = self.work / "tree"
        (tree / "usr/bin").mkdir(parents=True)
        if merged:
            (tree / "bin").symlink_to("usr/bin")
        else:
            (tree / "bin").mkdir()
        for name in ("bash", "dash"):
            file = tree / "bin" / name
            file.write_text("#!/bin/sh\nexit 0\n")
            file.chmod(0o755)
        (tree / "bin/sh").symlink_to("dash")
        archive = self.work / "chroot.tar.gz"
        self.pack_archive(tree, archive, root)
        return tree, archive

    def pack_archive(self, tree, archive, root="release"):
        with tarfile.open(archive, "w:gz", dereference=False) as tar:
            tar.add(tree, arcname=root)

    def check_archive(self, archive, success=True):
        self.run_command(["python3", "-I", str(REPO / "images/lib/check-chroot.py"),
                          str(archive)], success=success)

    def test_merged_usr_archive(self):
        _, archive = self.make_archive()
        self.check_archive(archive)

    def test_packed_tree_is_stable_and_keeps_relative_symlinks(self):
        tree, archive = self.make_archive()
        (tree / "bin/sh").unlink()
        (tree / "bin/sh").symlink_to("./dash")
        command = ["bash", "-e", "-o", "pipefail", "-c", '. "$1"; pack_chroot "$2" "$3"',
                   "test", str(REPO / "images/lib/common.sh"), str(archive), str(tree)]
        self.run_command(command)
        self.check_archive(archive)
        first = archive.read_bytes()
        os.utime(tree / "bin/bash", (12345, 12345))
        self.run_command(command)
        self.assertEqual(archive.read_bytes(), first)

    def test_scrub_drops_only_the_builders_ldconfig_cache(self):
        tree = self.work / "tree"
        for path in ("etc/apt", "usr/share/locale", "var/cache/ldconfig", "var/log"):
            (tree / path).mkdir(parents=True)
        (tree / "etc/apt/sources.list").touch()
        cache = tree / "var/cache/ldconfig/aux-cache"
        loader = tree / "etc/ld.so.cache"
        cache.write_bytes(b"host inodes")
        loader.write_bytes(b"runtime")
        self.run_command(["bash", str(REPO / "images/rootfs/scrub.sh"), str(tree)])
        self.assertFalse(cache.exists())
        self.assertEqual(loader.read_bytes(), b"runtime")

    def test_separate_bin_archive(self):
        _, archive = self.make_archive(merged=False)
        self.check_archive(archive)

    def test_absolute_guest_symlink(self):
        tree, archive = self.make_archive()
        (tree / "usr/bin/sh").unlink()
        (tree / "usr/bin/sh").symlink_to("/usr/bin/dash")
        self.pack_archive(tree, archive)
        self.check_archive(archive)

    def test_wrong_archive_root(self):
        _, archive = self.make_archive(root="wrong")
        self.check_archive(archive, success=False)

    def test_broken_shell_link(self):
        tree, archive = self.make_archive()
        (tree / "usr/bin/dash").unlink()
        self.pack_archive(tree, archive)
        self.check_archive(archive, success=False)

    def test_shell_link_loop(self):
        tree, archive = self.make_archive()
        (tree / "usr/bin/sh").unlink()
        (tree / "usr/bin/sh").symlink_to("sh")
        self.pack_archive(tree, archive)
        self.check_archive(archive, success=False)

    def test_non_executable_shell(self):
        tree, archive = self.make_archive()
        (tree / "usr/bin/bash").chmod(0o644)
        self.pack_archive(tree, archive)
        self.check_archive(archive, success=False)

    def make_build(self, vm=False):
        out = self.work / "out"
        out.mkdir()
        (out / "packages.tsv").write_text("package\t1\n")
        (out / "BUILDINFO.txt").write_text("fixture build\n")
        files = ["chroot64-debian.tar.gz"]
        if vm:
            (out / "vm").mkdir()
            (out / "vm/Image.config").write_text("CONFIG_FIXTURE=y\n")
            (out / "vm/kernel.release").write_text("fixture-kernel\n")
            files += ["vm/Image", "vm/initrd.img", "vm/rootfs.imgz"]
        records = []
        for name in files:
            path = out / name
            data = (name + " fixture").encode()
            path.write_bytes(data)
            records.append(f"{path.name}\t{hashlib.sha256(data).hexdigest()}\t{len(data)}\n")
        (out / "artifacts.tsv").write_text("".join(records))
        return out

    def publish(self, out, extra=None, success=True):
        env = {"OUT_DIR": str(out), "REPO": str(self.work), "APPLY": "1",
               "CHROOT_TAG": "chroot-651-12345-2", "ROOTLESS_TAG": "chroot-651-12345-2"}
        env.update(extra or {})
        return self.run_command(["bash", str(REPO / "images/publish.sh"),
                                 "https://example.test/releases/download"], env, success)

    def test_complete_vm_and_downloaded_fragment(self):
        out = self.make_build(vm=True)
        self.publish(out)
        manifest = json.loads(self.manifest.read_text())
        core = manifest["core"]["debian_v2"]
        self.assertEqual(core["min_version_code"], 650)
        self.assertEqual(core["version"], self.before["core"]["debian_v2"]["version"])
        assets = {"chroot64": out / "chroot64-debian.tar.gz",
                  "kernel": out / "vm/Image", "initrd": out / "vm/initrd.img",
                  "rootfs": out / "vm/rootfs.imgz"}
        for field, path in assets.items():
            item = core[field] if field == "chroot64" else manifest["rootless_v2"][field]
            self.assertEqual(item, {
                "url": f"https://example.test/releases/download/chroot-651-12345-2/{path.name}",
                "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                "size": path.stat().st_size,
            })
            self.assertEqual((out / "publish/chroot-651-12345-2" / path.name).read_bytes(),
                             path.read_bytes())
        self.assertEqual(manifest["rootless_v2"]["kernel_release"], "fixture-kernel")
        for field in ("qemu", "libslirp", "uml_kernel", "uml_stub", "note", "min_version_code"):
            self.assertEqual(manifest["rootless_v2"][field], self.before["rootless_v2"][field])
        for field in ("chroot64", "chroot32", "debian", "version", "note"):
            self.assertEqual(manifest["core"][field], self.before["core"][field])
        for field in ("app", "news", "notifications", "rootless"):
            self.assertEqual(manifest[field], self.before[field])
        for name in ("BUILDINFO.txt", "packages.tsv", "artifacts.tsv"):
            self.assertEqual((out / "publish" / name).read_bytes(), (out / name).read_bytes())
        self.assertEqual((out / "publish/chroot-651-12345-2/Image.config").read_bytes(),
                         (out / "vm/Image.config").read_bytes())

        dist = self.work / "downloaded"
        shutil.copytree(out / "publish", dist)
        shutil.copy2(REPO / "stryker_manifest.json", self.manifest)
        args = ["python3", "-I", str(REPO / "images/lib/update-manifest.py"),
                str(self.manifest), "--fragment", str(dist / "manifest-fragment.json"),
                "--base-url", "https://example.test/releases/download/chroot-651-12345-2"]
        self.run_command(args)
        self.assertEqual(json.loads(self.manifest.read_text()), manifest)
        shutil.copy2(REPO / "stryker_manifest.json", self.manifest)
        self.run_command(args[:-1] + ["https://example.test/releases/download/wrong-tag"], success=False)
        (dist / "chroot-651-12345-2/rootfs.imgz").write_bytes(b"corrupt")
        self.run_command(args, success=False)
        self.assertEqual(json.loads(self.manifest.read_text()), self.before)

    def test_chroot_only_ignores_stale_vm_and_version_override(self):
        out = self.make_build()
        (out / "vm").mkdir()
        for name in ("Image", "initrd.img", "rootfs.imgz"):
            (out / "vm" / name).write_bytes(b"stale")
        self.publish(out, {"CHROOT_VERSION": "custom-tree"})
        manifest = json.loads(self.manifest.read_text())
        self.assertEqual(manifest["core"]["debian_v2"]["version"], "custom-tree")
        self.assertEqual(manifest["rootless_v2"], self.before["rootless_v2"])
        self.assertEqual(set(p.name for p in (out / "publish/chroot-651-12345-2").iterdir()),
                         {"chroot64-debian.tar.gz"})

    def test_distinct_release_tags_produce_distinct_urls(self):
        out = self.make_build()
        urls = []
        for tag in ("chroot-651-123-1", "chroot-651-123-2", "chroot-651-124-1"):
            self.publish(out, {"CHROOT_TAG": tag, "ROOTLESS_TAG": tag})
            fragment = json.loads((out / "publish/manifest-fragment.json").read_text())
            urls.append(fragment["core"]["debian_v2"]["chroot64"]["url"])
            self.assertEqual(urls[-1], f"https://example.test/releases/download/{tag}/chroot64-debian.tar.gz")
        self.assertEqual(len(urls), len(set(urls)))

    def test_legacy_compatibility(self):
        out = self.make_build(vm=True)
        self.publish(out, {"VERSION_CODE": "600"})
        manifest = json.loads(self.manifest.read_text())
        self.assertEqual(manifest["core"]["debian"]["min_version_code"], 600)
        self.assertNotEqual(manifest["core"]["debian"]["chroot64"], self.before["core"]["debian"]["chroot64"])
        self.assertEqual(manifest["core"]["debian_v2"], self.before["core"]["debian_v2"])
        self.assertNotEqual(manifest["rootless"]["kernel"], self.before["rootless"]["kernel"])
        self.assertEqual(manifest["rootless_v2"], self.before["rootless_v2"])

    def test_invalid_builds_do_not_write(self):
        out = self.make_build(vm=True)
        original = self.manifest.read_bytes()
        records = (out / "artifacts.tsv").read_text()
        for case in ("missing audit", "incomplete vm", "incomplete uml", "tampered", "invalid record", "malicious tag"):
            with self.subTest(case=case):
                (out / "artifacts.tsv").write_text(records)
                (out / "vm/Image").write_bytes(b"vm/Image fixture")
                extra = {}
                if case == "missing audit":
                    (out / "artifacts.tsv").unlink()
                elif case == "incomplete vm":
                    (out / "artifacts.tsv").write_text("".join(line for line in records.splitlines(True)
                                                               if not line.startswith("initrd.img\t")))
                elif case == "incomplete uml":
                    with (out / "artifacts.tsv").open("a") as stream:
                        stream.write("linux-uml\t" + "0" * 64 + "\t1\n")
                elif case == "tampered":
                    (out / "vm/Image").write_bytes(b"tampered")
                elif case == "invalid record":
                    (out / "artifacts.tsv").write_text(records + "../escape\t" + "0" * 64 + "\t1\n")
                else:
                    extra["CHROOT_TAG"] = "../escape"
                self.publish(out, extra, success=False)
                self.assertEqual(self.manifest.read_bytes(), original)

    def app_args(self):
        apk = self.work / "Stryker.6.6.apk"
        apk.write_bytes(b"APK fixture")
        return ["python3", "-I", str(REPO / "images/lib/update-manifest.py"), str(self.manifest),
                "--app", str(apk), "--app-url", "https://example.test/Stryker.6.6.apk"]

    def test_apk_metadata_and_checksum(self):
        args = self.app_args() + ["--app-version-code", "660", "--app-version-name", "6.6.0"]
        self.run_command(args)
        manifest = json.loads(self.manifest.read_text())
        app = manifest["app"]
        apk = self.work / "Stryker.6.6.apk"
        self.assertEqual((app["versionCode"], app["versionName"]), (660, "6.6.0"))
        self.assertEqual(app["sha256"], hashlib.sha256(apk.read_bytes()).hexdigest())
        self.assertEqual(app["size"], apk.stat().st_size)
        self.assertEqual(manifest["core"], self.before["core"])
        self.assertEqual(app["changelog"], "")
        app["changelog"] = "notes from the manifest review"
        self.manifest.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
        result = self.run_command(args)
        self.assertIn("already up to date", result.stdout)

    def test_missing_apk_version_does_not_write(self):
        original = self.manifest.read_bytes()
        self.run_command(self.app_args(), success=False)
        self.assertEqual(self.manifest.read_bytes(), original)

    def test_invalid_apk_versions_do_not_write(self):
        original = self.manifest.read_bytes()
        for code, name in (("0", "6.6.0"), ("-1", "6.6.0"), ("660", " ")):
            with self.subTest(code=code, name=name):
                self.run_command(self.app_args() + ["--app-version-code", code,
                                 "--app-version-name", name], success=False)
                self.assertEqual(self.manifest.read_bytes(), original)

    def test_dry_run_does_not_write(self):
        original = self.manifest.read_bytes()
        self.run_command(self.app_args() + ["--app-version-code", "660",
                         "--app-version-name", "6.6.0", "--dry-run"])
        self.assertEqual(self.manifest.read_bytes(), original)

    def test_app_downgrade_does_not_write(self):
        original = self.manifest.read_bytes()
        self.run_command(self.app_args() + ["--app-version-code", "600",
                         "--app-version-name", "6.0.0"], success=False)
        self.assertEqual(self.manifest.read_bytes(), original)

    def test_prunes_real_firmware_fixture_without_kernel(self):
        tree = self.work / "tree"
        firmware = tree / "usr/lib/firmware"
        (firmware / "rtlwifi").mkdir(parents=True)
        for index in range(25):
            (firmware / "rtlwifi" / (str(index) + ".bin")).write_bytes(b"keep")
        (firmware / "unneeded.bin").write_bytes(b"remove")
        self.run_command(["bash", str(REPO / "images/rootfs/prune-firmware.sh"), str(tree), ""])
        self.assertFalse((firmware / "unneeded.bin").exists())
        self.assertEqual(len(list((firmware / "rtlwifi").iterdir())), 25)


if __name__ == "__main__":
    unittest.main()
