package io.github.ryguydesign.nutrijournal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

public class UpdateCoreTest {

    private static byte[] zip(String... nameThenContent) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bos)) {
            for (int i = 0; i < nameThenContent.length; i += 2) {
                z.putNextEntry(new ZipEntry(nameThenContent[i]));
                z.write(nameThenContent[i + 1].getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    @Test
    public void signatureMustMatchKeyAndData() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] data = "{\"web\":{\"version\":\"20261228000000\"}}".getBytes(StandardCharsets.UTF_8);
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(kp.getPrivate());
        s.update(data);
        String sig = Base64.getEncoder().encodeToString(s.sign());
        String pub = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());

        assertTrue(UpdateCore.verify(data, sig, UpdateCore.publicKey(pub)));
        byte[] tampered = data.clone();
        tampered[5] ^= 1;
        assertFalse(UpdateCore.verify(tampered, sig, UpdateCore.publicKey(pub)));
        // the app's real key did not make this signature
        assertFalse(UpdateCore.verify(data, sig, UpdateCore.publicKey(UpdateCore.UPDATE_PUBLIC_KEY)));
        assertFalse(UpdateCore.verify(data, "not base64!", UpdateCore.publicKey(pub)));
    }

    @Test
    public void versionsCompareAsNumbersAndRejectJunk() {
        assertTrue(UpdateCore.compareVersions("20261228000001", "20261228000000") > 0);
        assertTrue(UpdateCore.compareVersions("20261228000000", "20261228000000") == 0);
        assertTrue(UpdateCore.compareVersions("9", "10") < 0);
        assertTrue(UpdateCore.compareVersions("2026-12-28", "1") < 0);
        assertTrue(UpdateCore.compareVersions(null, "1") < 0);
    }

    @Test
    public void unzipWritesFilesInsideTarget() throws Exception {
        File dir = Files.createTempDirectory("nj").toFile();
        File dest = new File(dir, "out");
        UpdateCore.unzip(new ByteArrayInputStream(zip("index.html", "<!doctype html>", "js/app.js", "x")), dest);
        assertEquals("x", new String(Files.readAllBytes(new File(dest, "js/app.js").toPath()), StandardCharsets.UTF_8));
        UpdateCore.deleteTree(dir);
        assertFalse(dir.exists());
    }

    @Test
    public void unzipRefusesZipSlip() throws Exception {
        for (String bad : new String[] {"../evil.txt", "js/../../evil.txt", "/abs.txt", "a\\b.txt"}) {
            File dir = Files.createTempDirectory("nj").toFile();
            try {
                UpdateCore.unzip(new ByteArrayInputStream(zip(bad, "x")), new File(dir, "out"));
                fail("accepted " + bad);
            } catch (IOException expected) {
                // ok
            }
            assertFalse(new File(dir, "evil.txt").exists());
            UpdateCore.deleteTree(dir);
        }
    }
}
