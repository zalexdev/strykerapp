package com.zalexdev.stryker.engine;

import android.content.Context;
import android.content.res.AssetManager;

import com.zalexdev.stryker.ota.QemuDownloader;
import com.zalexdev.stryker.ota.RemoteManifest;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.GZIPInputStream;
import com.stryker.terminal.bridge.StrykerLog;

public final class QemuInstaller {

    private static final String TAG = "QemuInstaller";
    private static final String ASSET_DIR = "rootless";

    public interface Progress {
        void onStage(Stage stage);
        void onBytes(String label, long done);
        void onLog(int level, String message);
    }

    public enum Stage {
        PREPARING("Preparing"),
        EXTRACTING_QEMU("Extracting QEMU"),
        EXTRACTING_KERNEL("Extracting kernel"),
        EXTRACTING_LIBS("Extracting libraries"),
        DECOMPRESSING_ROOTFS("Decompressing rootfs"),
        FINALIZING("Finalizing"),
        DONE("Done");

        public final String title;
        Stage(String title) { this.title = title; }
    }

    private QemuInstaller() {}

    private static String rootfsAssetName(Context c) {
        try {
            String[] files = c.getAssets().list(ASSET_DIR);
            if (files == null) return null;
            String imgz = null, gz = null, raw = null;
            for (String f : files) {
                if (f.equals("rootfs.imgz")) imgz = f;
                else if (f.equals("rootfs.img.gz")) gz = f;
                else if (f.equals("rootfs.img")) raw = f;
            }
            if (imgz != null) return imgz;
            if (gz != null) return gz;
            return raw;
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean isCompressed(String assetName) {
        return assetName != null && (assetName.endsWith(".imgz") || assetName.endsWith(".gz"));
    }

    public static boolean assetsPresent(Context c) {
        try {
            String[] files = c.getAssets().list(ASSET_DIR);
            if (files == null) return false;
            boolean k = false, ird = false;
            for (String f : files) {
                if (f.equals("Image")) k = true;
                else if (f.equals("initrd.img")) ird = true;
            }
            return k && ird && rootfsAssetName(c) != null;
        } catch (IOException e) {
            return false;
        }
    }

    public enum Outcome {
        OK,
        OFFLINE,
        FAILED;

        public boolean ok() { return this == OK; }
    }

    public static Outcome install(Context context, Progress p) {
        return install(context, p, EngineType.active(new com.zalexdev.stryker.utils.Core(context)));
    }

    public static Outcome install(Context context, Progress p, EngineType target) {
        if (!assetsPresent(context)) {
            log(p, 1, "No bundled artifacts — fetching the engine from the release");
            return installFromNetwork(context, p, target);
        }
        return installFromAssets(context, p, target);
    }

    private static Outcome installFromAssets(Context context, Progress p, EngineType target) {
        AssetManager am = context.getAssets();
        File base = RootlessPaths.base(context);
        try {
            stage(p, Stage.PREPARING);
            if (!base.exists() && !base.mkdirs()) {
                log(p, 3, "Cannot create " + base.getAbsolutePath());
                return Outcome.FAILED;
            }

            stage(p, Stage.EXTRACTING_KERNEL);
            copyAsset(am, ASSET_DIR + "/Image", RootlessPaths.kernel(context), p, "kernel");
            copyAsset(am, ASSET_DIR + "/initrd.img", RootlessPaths.initrd(context), p, "initrd");

            stage(p, Stage.DECOMPRESSING_ROOTFS);
            if (RootlessPaths.rootfs(context).isFile()) {
                log(p, 1, "Debian image already present — keeping it");
                stage(p, Stage.FINALIZING);
                ensureMinimumDisk(context, p);
                return verify(context, p, target);
            }
            String rootfsAsset = rootfsAssetName(context);
            if (rootfsAsset == null) {
                log(p, 3, "rootfs asset not found in assets/rootless");
                return Outcome.FAILED;
            }
            if (isCompressed(rootfsAsset)) {
                log(p, 1, "Decompressing " + rootfsAsset + " (this can take a minute)");
                gunzipAsset(am, ASSET_DIR + "/" + rootfsAsset, RootlessPaths.rootfs(context), p);
            } else {
                log(p, 1, "Copying " + rootfsAsset + " (already decompressed by the build)");
                copyAsset(am, ASSET_DIR + "/" + rootfsAsset, RootlessPaths.rootfs(context), p, "rootfs.img");
            }

            stage(p, Stage.FINALIZING);
            ensureMinimumDisk(context, p);
            return verify(context, p, target);
        } catch (Exception e) {
            StrykerLog.e(TAG, "install failed", e);
            log(p, 3, "Install error: " + e.getMessage());
            return Outcome.FAILED;
        }
    }

    private static Outcome verify(Context context, Progress p, EngineType target) {
        GuestEngine engine = Engines.active(context, target);
        if (engine.isInstalled()) {
            stage(p, Stage.DONE);
            log(p, 2, engine.displayName() + " installed");
            return Outcome.OK;
        }
        log(p, 3, "Post-install check failed, missing: "
                + android.text.TextUtils.join(", ", engine.missing()));
        return Outcome.FAILED;
    }

    private static Outcome installFromNetwork(Context context, Progress p, EngineType target) {
        File base = RootlessPaths.base(context);
        try {
            stage(p, Stage.PREPARING);
            if (!base.exists() && !base.mkdirs()) {
                log(p, 3, "Cannot create " + base.getAbsolutePath());
                return Outcome.FAILED;
            }
            boolean needsQemu = target != EngineType.UML;
            RemoteManifest.RootlessAssets b = QemuDownloader.resolve(context, !needsQemu);

            if (needsQemu) {
                stage(p, Stage.EXTRACTING_KERNEL);
                String err = fetch(b.kernel, RootlessPaths.kernel(context), "kernel", p);
                if (err == null) err = fetch(b.initrd, RootlessPaths.initrd(context), "initrd", p);
                if (err != null) return classify(context, err);
            } else {
                log(p, 1, "UML engine: the kernel ships in the app, only the disk image is needed");
            }

            stage(p, Stage.DECOMPRESSING_ROOTFS);
            File rootfs = RootlessPaths.rootfs(context);
            if (rootfs.isFile()) {
                log(p, 1, "Debian image already present — keeping it");
                stage(p, Stage.FINALIZING);
                ensureMinimumDisk(context, p);
                return verify(context, p, target);
            }
            boolean compressed = b.rootfs != null && b.rootfs.url != null
                    && (b.rootfs.url.endsWith(".imgz") || b.rootfs.url.endsWith(".gz"));
            if (!compressed) {
                String err = fetch(b.rootfs, rootfs, "rootfs.img", p);
                if (err != null) return classify(context, err);
            } else {
                File archive = new File(base, "rootfs.download");
                String err = fetch(b.rootfs, archive, "rootfs", p);
                if (err != null) return classify(context, err);
                log(p, 1, "Decompressing rootfs (this can take a minute)");
                if (!gunzipFile(archive, rootfs, p)) {
                    archive.delete();
                    return Outcome.FAILED;
                }
                archive.delete();
            }

            stage(p, Stage.FINALIZING);
            ensureMinimumDisk(context, p);
            return verify(context, p, target);
        } catch (Exception e) {
            StrykerLog.e(TAG, "network install failed", e);
            log(p, 3, "Install error: " + e.getMessage());
            return classify(context, e.getMessage());
        }
    }

    private static Outcome classify(Context context, String error) {
        if (!hasInternet(context)) return Outcome.OFFLINE;
        String e = error == null ? "" : error.toLowerCase(java.util.Locale.ROOT);
        if (e.contains("unable to resolve host") || e.contains("no address associated")
                || e.contains("unknownhost") || e.contains("network is unreachable")
                || e.contains("failed to connect") || e.contains("connection reset")
                || e.contains("timeout") || e.contains("timed out")) {
            return Outcome.OFFLINE;
        }
        return Outcome.FAILED;
    }

    private static boolean hasInternet(Context context) {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            android.net.Network net = cm.getActiveNetwork();
            android.net.NetworkCapabilities caps =
                    net == null ? null : cm.getNetworkCapabilities(net);
            return caps != null && caps.hasCapability(
                    android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable t) {
            return true;
        }
    }

    private static String fetch(RemoteManifest.Asset asset, File dest,
                                String label, Progress p) {
        if (asset == null || !asset.isUsable()) {
            String why = "missing or invalid URL, size or SHA-256 in the manifest";
            log(p, 3, label + ": " + why);
            return why;
        }
        log(p, 1, "GET " + asset.url);
        com.zalexdev.stryker.ota.VerifiedDownloader.Result r =
                com.zalexdev.stryker.ota.VerifiedDownloader.download(
                        asset.url, dest, asset.sha256, asset.size,
                        (done, total) -> { if (p != null) p.onBytes(label, done); });
        if (!r.ok) {
            log(p, 3, label + ": " + r.error);
            return r.error == null ? "download failed" : r.error;
        }
        if (asset.sha256 == null || asset.sha256.isEmpty()) {
            log(p, 3, label + " downloaded but the manifest carries no checksum");
        }
        log(p, 2, label + " ready (" + mb(dest.length()) + ")");
        return null;
    }

    private static boolean gunzipFile(File src, File dest, Progress p) {
        File tmp = new File(dest.getAbsolutePath() + ".tmp");
        long total = 0;
        try (GZIPInputStream in = new GZIPInputStream(new java.io.FileInputStream(src), 1 << 16);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 16];
            int read;
            long lastReport = 0;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
                total += read;
                if (total - lastReport > 16 * 1024 * 1024) {
                    lastReport = total;
                    if (p != null) p.onBytes("rootfs.img", total);
                }
            }
            out.flush();
        } catch (IOException e) {
            log(p, 3, "Decompression failed: " + e.getMessage());
            tmp.delete();
            return false;
        }
        if (!tmp.renameTo(dest)) {
            dest.delete();
            if (!tmp.renameTo(dest)) {
                log(p, 3, "rename failed for " + dest);
                return false;
            }
        }
        log(p, 2, "rootfs.img ready (" + mb(total) + ")");
        return true;
    }

    private static void ensureMinimumDisk(Context context, Progress p) {
        try {
            File img = RootlessPaths.rootfs(context);
            if (!img.exists()) return;
            long target = Math.min((long) VmSpecs.MIN_DISK_GB * VmSpecs.GB,
                    VmSpecs.autoDiskTargetBytes(context));
            if (img.length() >= target) return;
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(img, "rw")) {
                raf.setLength(target);
                raf.getFD().sync();
            }
            if (img.length() < target) {
                log(p, 3, "Could not reserve " + (target / VmSpecs.GB) + " GB for the VM disk");
                return;
            }
            com.zalexdev.stryker.utils.Core core = new com.zalexdev.stryker.utils.Core(context);
            core.putBoolean(VmSpecs.K_RESIZE_PENDING, true);
            log(p, 2, "VM disk starts at " + (target / VmSpecs.GB)
                    + " GB and grows into free storage automatically");
        } catch (Exception e) {
            log(p, 3, "Disk sizing skipped: " + e.getMessage());
        }
    }

    private static void copyAsset(AssetManager am, String assetPath, File dest, Progress p, String label)
            throws IOException {
        File tmp = new File(dest.getAbsolutePath() + ".tmp");
        long total = 0;
        try (InputStream in = am.open(assetPath);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 16];
            int r;
            long lastReport = 0;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
                total += r;
                if (total - lastReport > 4 * 1024 * 1024) {
                    lastReport = total;
                    if (p != null) p.onBytes(label, total);
                }
            }
            out.flush();
        }
        if (!tmp.renameTo(dest)) {
            dest.delete();
            if (!tmp.renameTo(dest)) throw new IOException("rename failed for " + dest);
        }
        if (p != null) p.onBytes(label, total);
        log(p, 2, label + " extracted (" + mb(total) + ")");
    }

    private static void gunzipAsset(AssetManager am, String assetPath, File dest, Progress p)
            throws IOException {
        File tmp = new File(dest.getAbsolutePath() + ".tmp");
        long total = 0;
        try (GZIPInputStream in = new GZIPInputStream(am.open(assetPath), 1 << 16);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 16];
            int r;
            long lastReport = 0;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
                total += r;
                if (total - lastReport > 16 * 1024 * 1024) {
                    lastReport = total;
                    if (p != null) p.onBytes("rootfs.img", total);
                }
            }
            out.flush();
        }
        if (!tmp.renameTo(dest)) {
            dest.delete();
            if (!tmp.renameTo(dest)) throw new IOException("rename failed for " + dest);
        }
        log(p, 2, "rootfs.img ready (" + mb(total) + ")");
    }

    private static String mb(long bytes) {
        return String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0);
    }

    private static void stage(Progress p, Stage s) { if (p != null) p.onStage(s); }
    private static void log(Progress p, int level, String msg) { if (p != null) p.onLog(level, msg); }
}
