package com.zalexdev.stryker.ota;

import android.content.Context;

public final class QemuDownloader {

    private QemuDownloader() {}

    public static RemoteManifest.RootlessAssets resolve(Context context, boolean umlOnly) {
        RemoteManifest manifest = ManifestService.fetch(context);
        if (!usable(manifest, umlOnly)) manifest = RemoteManifest.fallback();
        if (!usable(manifest, umlOnly)) {
            throw new IllegalStateException("invalid fallback rootless assets");
        }
        return manifest.rootless;
    }

    private static boolean usable(RemoteManifest manifest, boolean umlOnly) {
        return manifest != null && manifest.rootless != null
                && (umlOnly ? manifest.rootless.isCompleteForUml() : manifest.rootless.isComplete());
    }
}
