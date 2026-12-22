package com.zalexdev.stryker.ota;

import android.content.Context;

public final class CoreDownloader {

    private CoreDownloader() {
    }

    public static RemoteManifest.Asset resolve(Context context) {
        RemoteManifest manifest = ManifestService.fetch(context);
        if (manifest != null && manifest.chroot64 != null && manifest.chroot64.isUsable()) {
            return manifest.chroot64;
        }
        // Pinned hash/size for the fallback URL, so a manifest outage does
        // not downgrade the chroot download to unverified.
        return new RemoteManifest.Asset(StrykerEndpoints.FALLBACK_CHROOT_64,
                "bb27ba9f063dc8000eef947db36df1c0b96f1ec56edb36519a24b7f0ec9b030c",
                237502035L);
    }
}
