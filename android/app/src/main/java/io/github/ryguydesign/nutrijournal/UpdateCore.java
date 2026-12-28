package io.github.ryguydesign.nutrijournal;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The security-critical parts of app updates, with no Android dependencies so
 * they can be unit-tested on any JVM (app/src/test).
 *
 * An update is only used when:
 *   1. manifest.json carries a valid ECDSA P-256 / SHA-256 signature from the
 *      update key (private half only in the GitHub secret RELEASE_KEYS),
 *   2. its version is newer than what is installed (no downgrades),
 *   3. the downloaded zip matches the SHA-256 in the signed manifest, and
 *   4. every file in the zip unpacks inside the target folder (no "zip slip"),
 *      within size and file-count limits.
 */
public final class UpdateCore {
    private UpdateCore() {}

    /** Public half of the update-signing key (X.509 SubjectPublicKeyInfo, base64). */
    public static final String UPDATE_PUBLIC_KEY =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAER3wSUsnfZUYMyZgb/HRQq4Rq26h868SuFJEPFVU9eP9Ztpc/mWKQYT/d9FZkDkxJdfWtVKaFTQ0sXm7pjQ+M8A==";

    public static final long MAX_ZIP_BYTES = 40L * 1024 * 1024;
    public static final long MAX_UNPACKED_BYTES = 80L * 1024 * 1024;
    public static final int MAX_FILES = 2000;

    public static PublicKey publicKey(String base64Der) throws GeneralSecurityException {
        byte[] der = Base64.getDecoder().decode(base64Der);
        return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
    }

    /** True when signatureB64 (DER ECDSA, base64, whitespace allowed) signs data. */
    public static boolean verify(byte[] data, String signatureB64, PublicKey key) {
        try {
            byte[] sig = Base64.getDecoder().decode(signatureB64.replaceAll("\\s", ""));
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(key);
            s.update(data);
            return s.verify(sig);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Compare two version strings made of digits (the web app uses
     * YYYYMMDDHHMMSS). Anything that isn't plain digits counts as the oldest
     * possible version, so a malformed value can never win.
     */
    public static int compareVersions(String a, String b) {
        BigInteger x = parse(a), y = parse(b);
        return x.compareTo(y);
    }

    private static BigInteger parse(String v) {
        if (v == null || !v.matches("\\d{1,30}")) return BigInteger.valueOf(-1);
        return new BigInteger(v);
    }

    public static String sha256Hex(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    /**
     * Unpack a zip into dest (which must be empty or not exist). Throws when
     * an entry would land outside dest, or the limits are exceeded.
     */
    public static void unzip(InputStream raw, File dest) throws IOException {
        if (!dest.exists() && !dest.mkdirs()) throw new IOException("cannot create " + dest);
        String root = dest.getCanonicalPath() + File.separator;
        long total = 0;
        int files = 0;
        byte[] buf = new byte[64 * 1024];
        try (ZipInputStream zin = new ZipInputStream(raw)) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName();
                if (name.isEmpty() || name.startsWith("/") || name.startsWith("\\") || name.contains("\\") || name.contains("\0"))
                    throw new IOException("bad entry name: " + name);
                File out = new File(dest, name);
                String path = out.getCanonicalPath();
                if (!path.startsWith(root)) throw new IOException("entry outside target: " + name);
                if (e.isDirectory()) {
                    if (!out.isDirectory() && !out.mkdirs()) throw new IOException("cannot create " + name);
                    continue;
                }
                if (++files > MAX_FILES) throw new IOException("too many files");
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zin.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_UNPACKED_BYTES) throw new IOException("update too large");
                        os.write(buf, 0, n);
                    }
                }
            }
        }
    }

    /** Delete a file or folder tree (best effort). */
    public static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
