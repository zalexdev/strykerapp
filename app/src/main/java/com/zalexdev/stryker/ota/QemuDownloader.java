package com.zalexdev.stryker.ota;

import android.content.Context;

import com.zalexdev.stryker.engine.EngineType;

public final class QemuDownloader {

    private QemuDownloader() {}

    public static final class Bundle {
        public final RemoteManifest.Asset qemu;
        public final RemoteManifest.Asset kernel;
        public final RemoteManifest.Asset initrd;
        public final RemoteManifest.Asset libslirp;
        public final RemoteManifest.Asset rootfs;

        Bundle(RemoteManifest.Asset qemu, RemoteManifest.Asset kernel, RemoteManifest.Asset initrd,
               RemoteManifest.Asset libslirp, RemoteManifest.Asset rootfs) {
            this.qemu = qemu;
            this.kernel = kernel;
            this.initrd = initrd;
            this.libslirp = libslirp;
            this.rootfs = rootfs;
        }
    }

    public static Bundle resolve(Context context) {
        RemoteManifest manifest = ManifestService.fetch(context);
        boolean umlOnly = EngineType.isUml(new com.zalexdev.stryker.utils.Core(context));
        boolean usable = manifest != null && manifest.rootless != null
                && (umlOnly ? manifest.rootless.isCompleteForUml() : manifest.rootless.isComplete());
        if (usable) {
            RemoteManifest.RootlessAssets r = manifest.rootless;
            return new Bundle(r.qemu, r.kernel, r.initrd, r.libslirp, r.rootfs);
        }
        // Pinned hashes/sizes for the fallback URLs, so a manifest outage
        // does not downgrade kernel/rootfs downloads to unverified.
        return new Bundle(
                new RemoteManifest.Asset(StrykerEndpoints.FALLBACK_ROOTLESS_QEMU,
                        "2a87f531371b3f8d45141d48632e0dbe2c3d968fbcb385ba105d671479fb8c99",
                        43800304L),
                new RemoteManifest.Asset(StrykerEndpoints.FALLBACK_ROOTLESS_KERNEL,
                        "cbe59a02e7ea979a150661032440c94e2c4db0b735af2416e11ae5cac15a58e4",
                        37605312L),
                new RemoteManifest.Asset(StrykerEndpoints.FALLBACK_ROOTLESS_INITRD,
                        "655f3ef013e7818e9ee874cf3b44a4c0bdc8a586c986cf237cb74c41862dfd02",
                        38301815L),
                new RemoteManifest.Asset(StrykerEndpoints.FALLBACK_ROOTLESS_LIBSLIRP,
                        "226372426fda32c9fccd8e831d0901a86bfff3c3e6f7a60336d6dde149f756c4",
                        1145496L),
                new RemoteManifest.Asset(StrykerEndpoints.FALLBACK_ROOTLESS_ROOTFS,
                        "f80c2b1e2433c3036aa745da2a5935cf5dd61b65b17bbeabae87b49bd68a12ef",
                        427974567L));
    }
}
