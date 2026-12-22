package com.zalexdev.stryker.engine;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The bundled guest-core package. The embedded secret below is obfuscation
 * only: it ships in the APK, so anyone can extract it, decrypt the package
 * and re-encrypt a tampered one that still passes the GCM tag. Integrity
 * therefore comes from PINNED_SHA256, the SHA-256 of the bundled .enc
 * asset, verified before decryption; update it whenever the asset is
 * regenerated. (A real fix would verify an Ed25519 signature from a key
 * that never ships in the app.)
 */
public final class GuestCorePackage {

    public static final String ASSET = "rootless/stryker-guest-core.tar.enc";

    private static final String PINNED_SHA256 =
            "ddbef53cf81ea313cb24ef5869be4d6f924d34bfa99d5a15dcde70f5c78637c0";

    private static final byte[] MAGIC = {'S', 'T', 'R', 'K', 'C', 'O', 'R', 'E'};
    private static final int VERSION = 1;
    private static final int SALT_LEN = 16;
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;
    private static final int KDF_ROUNDS = 50000;
    private static final char[] SECRET = {'s', 't', 'r', 'y', 'k', 'e', 'r', 't', 'o', 'p'};

    private GuestCorePackage() {
    }

    public static void extractTo(Context ctx, File dest) throws IOException {
        byte[] container;
        InputStream in = ctx.getAssets().open(ASSET);
        try {
            container = readAll(in);
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }

        String actualSha = sha256Hex(container);
        if (!PINNED_SHA256.equalsIgnoreCase(actualSha)) {
            throw new IOException("guest core package failed its integrity check");
        }

        int header = MAGIC.length + 1 + SALT_LEN + IV_LEN;
        if (container.length <= header) {
            throw new IOException("guest core package is truncated");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (container[i] != MAGIC[i]) {
                throw new IOException("guest core package header is not recognised");
            }
        }
        int version = container[MAGIC.length] & 0xFF;
        if (version != VERSION) {
            throw new IOException("guest core package version " + version + " is not supported");
        }

        byte[] salt = new byte[SALT_LEN];
        System.arraycopy(container, MAGIC.length + 1, salt, 0, SALT_LEN);
        byte[] iv = new byte[IV_LEN];
        System.arraycopy(container, MAGIC.length + 1 + SALT_LEN, iv, 0, IV_LEN);

        byte[] plain;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(derive(salt), "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            plain = cipher.doFinal(container, header, container.length - header);
        } catch (Exception e) {
            throw new IOException("guest core package could not be opened: " + e, e);
        }

        // dest often sits in the shared directory the guest reads from;
        // create it O_EXCL so a planted symlink cannot redirect the write.
        java.io.OutputStream out = SafeStaging.createNew(dest);
        try {
            out.write(plain);
            out.flush();
            if (out instanceof FileOutputStream) {
                ((FileOutputStream) out).getFD().sync();
            }
        } finally {
            try { out.close(); } catch (IOException ignored) { }
        }
    }

    private static String sha256Hex(byte[] data) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    private static byte[] derive(byte[] salt) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(salt);
        md.update(new String(SECRET).getBytes("UTF-8"));
        byte[] key = md.digest();
        for (int i = 1; i < KDF_ROUNDS; i++) {
            md.reset();
            md.update(key);
            md.update(salt);
            key = md.digest();
        }
        return key;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream sink = new ByteArrayOutputStream(1 << 19);
        byte[] buf = new byte[1 << 16];
        int r;
        while ((r = in.read(buf)) != -1) sink.write(buf, 0, r);
        return sink.toByteArray();
    }
}
