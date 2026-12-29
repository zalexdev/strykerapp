package com.zalexdev.stryker.ota;

import android.content.Context;

import com.zalexdev.stryker.BuildConfig;

public final class CoreDownloader {

    private CoreDownloader() {
    }

    public static RemoteManifest.Asset resolve(Context context) {
        RemoteManifest manifest = ManifestService.fetch(context);
        // the installer writes the marker for this APK's tree
        if (manifest != null && BuildConfig.CHROOT_ID.equals(manifest.coreVersion)
                && manifest.chroot64 != null && manifest.chroot64.isUsable()) {
            return manifest.chroot64;
        }
        RemoteManifest.Asset fallback = RemoteManifest.fallback().chroot64;
        if (fallback == null || !fallback.isUsable()) {
            throw new IllegalStateException("invalid fallback chroot asset");
        }
        return fallback;
    }
}
