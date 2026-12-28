package com.zalexdev.stryker.engine;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;

/**
 * Staging files that a guest later executes or unpacks, often inside the
 * shared /sdcard/Stryker directory where other apps (and the guest itself)
 * can write. A predictable name opened with a plain FileOutputStream follows
 * a pre-planted symlink and writes through it; these helpers refuse that:
 * any existing entry is unlinked first and the replacement is created with
 * O_EXCL, so a symlink swapped in between makes the open fail instead of
 * redirecting the write. Random names additionally stop an attacker from
 * knowing the path before it exists.
 */
public final class SafeStaging {

    private SafeStaging() {
    }

    public static boolean isSymlink(File file) {
        try {
            return OsConstants.S_ISLNK(Os.lstat(file.getAbsolutePath()).st_mode);
        } catch (ErrnoException e) {
            return false;
        }
    }

    /** Creates dir if needed, replacing a planted symlink with a real directory. */
    public static void ensureRealDir(File dir) throws IOException {
        if (isSymlink(dir)) {
            if (!dir.delete()) throw new IOException("cannot remove symlink " + dir);
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cannot create directory " + dir);
        }
        if (isSymlink(dir) || !dir.isDirectory()) {
            throw new IOException("staging path is not a real directory: " + dir);
        }
    }

    /**
     * Opens dest for writing as a brand-new regular file (mode 0600),
     * unlinking whatever was there before. Never follows a symlink.
     */
    public static OutputStream createNew(File dest) throws IOException {
        try {
            Os.lstat(dest.getAbsolutePath());
            // Something is already there (file, symlink, ...): unlink it so
            // the O_EXCL create below cannot be redirected through it.
            if (!dest.delete()) {
                throw new IOException("cannot replace existing staging file " + dest);
            }
        } catch (ErrnoException ignored) {
            // Does not exist yet: the normal case for a random name.
        }
        try {
            FileDescriptor fd = Os.open(dest.getAbsolutePath(),
                    OsConstants.O_WRONLY | OsConstants.O_CREAT | OsConstants.O_EXCL, 0600);
            return new FdOutputStream(fd);
        } catch (ErrnoException e) {
            throw new IOException("cannot create staging file " + dest + ": " + e.getMessage(), e);
        }
    }

    /**
     * FileOutputStream over a raw descriptor. On Android the stream does
     * not own the descriptor, so close() must release it explicitly or
     * every staged file leaks one fd for the life of the process.
     */
    private static final class FdOutputStream extends FileOutputStream {
        private final FileDescriptor fd;
        private boolean closed;

        FdOutputStream(FileDescriptor fd) {
            super(fd);
            this.fd = fd;
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            try {
                super.close();
            } finally {
                try {
                    Os.close(fd);
                } catch (ErrnoException ignored) {
                    // Already closed by the stream on some runtimes.
                }
            }
        }
    }

    public static String randomName(String prefix, String suffix) {
        return prefix + UUID.randomUUID().toString().replace("-", "") + suffix;
    }
}
