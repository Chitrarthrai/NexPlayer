package neel.nex.player.modules.vault;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Random;

import javax.crypto.spec.SecretKeySpec;

/** Vault guards: traversal-safe paths, conflict-safe restore,
 *  chunk math, OLD 1 MiB blob decrypt (5.0.7 format), new 4 MiB
 *  pipelined roundtrip, subtitle module gone, biometric-only,
 *  and the module boundary (vault code imports no main-player
 *  classes except host R + modules.host contract). */
public class VaultGuardTest {
    private static final String TEST_ID = "123e4567-e89b-12d3-a456-426614174000";
    private static final String OTHER_ID = "123e4567-e89b-12d3-a456-426614174001";
    @Test public void sanitizeRelBlocksTraversal() {
        assertEquals("Movies/a.mkv", VaultStore.sanitizeRel("/Movies/../a.mkv"));
        assertEquals("a/b.mkv", VaultStore.sanitizeRel("a\\..\\b.mkv"));
        assertEquals("file", VaultStore.sanitizeRel("../.."));
        assertEquals("x.mkv", VaultStore.safeName("../../x.mkv"));
    }
    @Test public void uniqueFileAvoidsOverwrite() throws Exception {
        File dir = Files.createTempDirectory("vault-test").toFile();
        File dest = new File(dir, "movie.mkv");
        assertTrue(dest.createNewFile());
        assertEquals("movie (1).mkv", VaultStore.uniqueFile(dest).getName());
        assertTrue(new File(dir, "movie (1).mkv").createNewFile());
        assertEquals("movie (2).mkv", VaultStore.uniqueFile(dest).getName());
    }
    @Test public void chunkMath() {
        assertEquals(0, VaultCrypto.chunkCount(0, VaultCrypto.CHUNK));
        assertEquals(1, VaultCrypto.chunkCount(1, VaultCrypto.CHUNK));
        assertEquals(2, VaultCrypto.chunkCount(VaultCrypto.CHUNK + 1L, VaultCrypto.CHUNK));
        assertEquals(100 + 2L * (VaultCrypto.CHUNK + 16),
                VaultCrypto.cipherOffset(100, 2, VaultCrypto.CHUNK));
        assertEquals(4 * 1024 * 1024, VaultCrypto.CHUNK);
        assertEquals(1024 * 1024, VaultCrypto.LEGACY_CHUNK);
    }

    /** Build a blob exactly like 5.0.7 (1 MiB chunks) and prove
     *  the new code decrypts it whole and by range. */
    @Test public void oldFormatBlobStillDecrypts() throws Exception {
        byte[] plain = new byte[VaultCrypto.LEGACY_CHUNK + 12345];
        new Random(42).nextBytes(plain);
        File blob = writeBlob(plain, VaultCrypto.LEGACY_CHUNK);
        VaultCrypto.Header h;
        try (DataInputStream in = new DataInputStream(new FileInputStream(blob))) {
            h = VaultCrypto.parseHeader(in, testKey(), "any-id");
        }
        assertEquals(1, h.version);
        assertEquals(VaultCrypto.LEGACY_CHUNK, h.chunkSize);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        VaultPipeline.decryptAll(blob, h, out, null);
        assertArrayEquals(plain, out.toByteArray());
        ByteArrayOutputStream range = new ByteArrayOutputStream();
        VaultCrypto.decryptRange(blob, h, VaultCrypto.LEGACY_CHUNK - 10, 100, range);
        byte[] expect = new byte[100];
        System.arraycopy(plain, VaultCrypto.LEGACY_CHUNK - 10, expect, 0, 100);
        assertArrayEquals(expect, range.toByteArray());
    }

    /** New 4 MiB pipelined encrypt (>8 MiB = parallel path)
     *  roundtrips byte-exact and reports progress to 100%. */
    @Test public void pipelinedRoundtrip() throws Exception {
        byte[] plain = new byte[10 * 1024 * 1024 + 777];
        new Random(7).nextBytes(plain);
        final long[] lastDone = {0};
        File blob = Files.createTempFile("vault-new", ".bin").toFile();
        try (FileOutputStream out = new FileOutputStream(blob)) {
            VaultCrypto.encryptWithKey(new ByteArrayInputStream(plain), out,
                    plain.length, testKey(), new byte[60], new byte[8],
                    VaultCrypto.CHUNK, 2, TEST_ID,
                    (done, total, mbps) -> lastDone[0] = done);
        }
        assertEquals(plain.length, lastDone[0]);
        VaultCrypto.Header h;
        try (DataInputStream in = new DataInputStream(new FileInputStream(blob))) {
            h = VaultCrypto.parseHeader(in, testKey(), TEST_ID);
        }
        assertEquals(2, h.version);
        assertEquals(VaultCrypto.CHUNK, h.chunkSize);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        VaultPipeline.decryptAll(blob, h, out, null);
        assertArrayEquals(plain, out.toByteArray());
    }

    private static SecretKeySpec testKey() {
        byte[] k = new byte[32];
        new Random(1).nextBytes(k);
        return new SecretKeySpec(k, "AES");
    }
    private static File writeBlob(byte[] plain, int chunkSize) throws Exception {
        File blob = Files.createTempFile("vault-old", ".bin").toFile();
        try (FileOutputStream out = new FileOutputStream(blob)) {
            VaultCrypto.encryptWithKey(new ByteArrayInputStream(plain), out,
                    plain.length, testKey(), new byte[60], new byte[8],
                    chunkSize, 1, null, null);
        }
        return blob;
    }

    /** B-08: NXV2 chunk AAD binds entry id + header. A blob swapped
     *  under another entry, or with an edited plainSize header,
     *  must fail the GCM tag instead of decrypting wrong. */
    @Test public void nxv2BindsIdAndHeader() throws Exception {
        byte[] plain = new byte[5000];
        new Random(3).nextBytes(plain);
        File blob = Files.createTempFile("vault-v2", ".bin").toFile();
        try (FileOutputStream out = new FileOutputStream(blob)) {
            VaultCrypto.encryptWithKey(new ByteArrayInputStream(plain), out,
                    plain.length, testKey(), new byte[60], new byte[8],
                    VaultCrypto.CHUNK, 2, TEST_ID, null);
        }
        // Right id decrypts.
        VaultCrypto.Header h;
        try (DataInputStream in = new DataInputStream(new FileInputStream(blob))) {
            h = VaultCrypto.parseHeader(in, testKey(), TEST_ID);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        VaultPipeline.decryptAll(blob, h, out, null);
        assertArrayEquals(plain, out.toByteArray());
        // Wrong entry id (blob swap) refuses.
        try (DataInputStream in = new DataInputStream(new FileInputStream(blob))) {
            VaultCrypto.Header wrong = VaultCrypto.parseHeader(in, testKey(), OTHER_ID);
            try {
                VaultPipeline.decryptAll(blob, wrong, new ByteArrayOutputStream(), null);
                fail("swapped blob decrypted under another entry");
            } catch (Exception expected) {}
        }
        // Edited header (plainSize last byte) refuses.
        byte[] raw = Files.readAllBytes(blob.toPath());
        int headerLen = 4 + 4 + 60 + 8 + 4 + 8;
        raw[headerLen - 1] ^= 1;
        File tampered = Files.createTempFile("vault-v2-t", ".bin").toFile();
        Files.write(tampered.toPath(), raw);
        try (DataInputStream in = new DataInputStream(new FileInputStream(tampered))) {
            VaultCrypto.Header th = VaultCrypto.parseHeader(in, testKey(), TEST_ID);
            try {
                VaultPipeline.decryptAll(tampered, th, new ByteArrayOutputStream(), null);
                fail("header-tampered blob decrypted");
            } catch (Exception expected) {}
        }
    }

    @Test public void entryIdMustBeUuidShape() {
        assertTrue(VaultStore.validId(TEST_ID));
        assertFalse(VaultStore.validId("../../etc/passwd"));
        assertFalse(VaultStore.validId("a/b"));
        assertFalse(VaultStore.validId(""));
        assertFalse(VaultStore.validId(null));
        assertFalse(VaultStore.validId(TEST_ID + ".bin"));
    }

    @Test public void restoreDestConfinedToSharedRoots() throws Exception {
        // Needs / paths, as on Android.
        org.junit.Assume.assumeTrue(java.io.File.separatorChar == '/');
        File root = Files.createTempDirectory("vault-root").toFile();
        File outside = Files.createTempDirectory("vault-out").toFile();
        File fallback = new File(root, "Downloads/NexPlayer Vault Restored");
        java.util.List<File> roots = java.util.Collections.singletonList(root);
        File inside = new File(root, "Movies/a.mkv");
        assertEquals(inside.getCanonicalFile(), VaultStore.confinedRestoreDest(
                inside.getPath(), "a.mkv", fallback, roots, "neel.nex.player"));
        // Outside every root -> fallback, safe name only.
        File got = VaultStore.confinedRestoreDest(
                new File(outside, "a.mkv").getPath(), "../a.mkv",
                fallback, roots, "neel.nex.player");
        assertEquals(new File(fallback, "a.mkv"), got);
        // Traversal out of the root -> fallback.
        got = VaultStore.confinedRestoreDest(
                root.getPath() + "/../" + outside.getName() + "/a.mkv", "a.mkv",
                fallback, roots, "neel.nex.player");
        assertEquals(new File(fallback, "a.mkv"), got);
        // Another app's Android/data inside the root -> fallback;
        // our own is allowed.
        File other = new File(root, "Android/data/com.other.app/a.mkv");
        assertEquals(new File(fallback, "a.mkv"), VaultStore.confinedRestoreDest(
                other.getPath(), "a.mkv", fallback, roots, "neel.nex.player"));
        File own = new File(root, "Android/data/neel.nex.player/a.mkv");
        assertEquals(own.getCanonicalFile(), VaultStore.confinedRestoreDest(
                own.getPath(), "a.mkv", fallback, roots, "neel.nex.player"));
    }

    /** A11: exact request target only — substring/extra-path/
     *  wrong-method lines refuse; header lines are byte-capped. */
    @Test public void loopbackRequestLineExact() throws Exception {
        String tok = "0123456789abcdef0123456789abcdef";
        assertTrue(VaultServer.requestLineOk("GET /" + tok + " HTTP/1.1", tok));
        assertTrue(VaultServer.requestLineOk("HEAD /" + tok + " HTTP/1.0", tok));
        assertFalse(VaultServer.requestLineOk("GET /x" + tok + " HTTP/1.1", tok));
        assertFalse(VaultServer.requestLineOk("GET /" + tok + "/extra HTTP/1.1", tok));
        assertFalse(VaultServer.requestLineOk("GET /" + tok + "?a=b HTTP/1.1", tok));
        assertFalse(VaultServer.requestLineOk("POST /" + tok + " HTTP/1.1", tok));
        assertFalse(VaultServer.requestLineOk("GET /" + tok, tok));
        assertFalse(VaultServer.requestLineOk(null, tok));
        // Over-cap line -> null, not a giant allocation.
        byte[] big = new byte[VaultServer.MAX_LINE_BYTES + 100];
        java.util.Arrays.fill(big, (byte) 'a');
        assertEquals(null, VaultServer.readLineCapped(
                new ByteArrayInputStream(big), VaultServer.MAX_LINE_BYTES));
        assertEquals("Range: bytes=0-9", VaultServer.readLineCapped(
                new ByteArrayInputStream("Range: bytes=0-9\r\n".getBytes(
                        StandardCharsets.US_ASCII)), VaultServer.MAX_LINE_BYTES));
    }

    /** B-02 fixable half: restore-all asks biometric; copy no
     *  longer claims the fingerprint is the encryption. */
    @Test public void restoreAllAuthGateAndHonestCopy() throws Exception {
        String entry = read("../modules-src/vault/java/neel/nex/player/"
                + "modules/vault/VaultModule.java");
        assertTrue(entry.contains("confirmBiometric"));
        assertTrue(entry.contains("authenticateBiometric"));
        String screen = read("../modules-src/vault/java/neel/nex/player/"
                + "modules/vault/VaultScreen.java");
        assertFalse(screen.contains("Biometric protected"));
        assertTrue(screen.contains("fingerprint unlocks this screen"));
        String pack = read("../tools/pack-vault-nx.sh");
        assertFalse(pack.contains("behind your fingerprint"));
        assertTrue(pack.contains("encrypted at rest"));
    }

    @Test public void vaultNotInApkAndBiometricOnly() throws Exception {
        String main = "src/main/java/neel/nex/player/";
        assertFalse(new File(main + "modules/vault").exists());
        String vault = read("../modules-src/vault/java/neel/nex/player/"
                + "modules/vault/VaultScreen.java");
        assertTrue(vault.contains("authenticateBiometric"));
        assertFalse(vault.contains("DEVICE_CREDENTIAL"));
        assertTrue(vault.contains("FLAG_SECURE"));
        String bridge = read(main + "HostBridge.java");
        assertTrue(bridge.contains("BIOMETRIC_WEAK"));
        assertFalse(bridge.contains("DEVICE_CREDENTIAL"));
        String settings = read(main + "SettingsActivity.java");
        assertFalse(settings.contains("VaultStore"));
        assertFalse(settings.contains("restoreAllVault"));
    }

    /** Boundary: vault module imports only the modules.host
     *  contract — no main-player classes, no host R. Host reaches
     *  modules only via ModuleRegistry/NexModule. */
    @Test public void moduleBoundaryImports() throws Exception {
        File dir = new File("../modules-src/vault/java/neel/nex/player/modules/vault");
        File[] files = dir.listFiles((d, n) -> n.endsWith(".java"));
        assertTrue(files != null && files.length >= 6);
        for (File f : files) {
            for (String line : read(f.getPath()).split("\n")) {
                String s = line.trim();
                if (!s.startsWith("import neel.nex.player.")) continue;
                assertTrue(f.getName() + ": " + s,
                        s.startsWith("import neel.nex.player.modules.host."));
            }
        }
        String itemMenu = read("src/main/java/neel/nex/player/ItemMenu.java");
        assertTrue(itemMenu.contains("ModuleRegistry.itemMenuModule"));
        assertFalse(itemMenu.contains("VaultStore"));
        String entry = read("../modules-src/vault/java/neel/nex/player/"
                + "modules/vault/VaultModule.java");
        assertTrue(entry.contains("implements NexModule"));
        assertTrue(entry.contains("removalPrompt"));
        assertTrue(entry.contains("onRemove"));
    }

    /** Index poison: one malformed element must not lose the
     *  valid entries, must be preserved verbatim across a save,
     *  and a malformed top level must throw (never be saved
     *  over). Missing-blob entries drop; duplicates preserve. */
    @Test public void indexPoisonPreservedNotFatal() throws Exception {
        String good = "{\"id\":\"" + TEST_ID + "\",\"name\":\"a.mkv\","
                + "\"rel\":\"a.mkv\",\"orig\":\"/sdcard/a.mkv\","
                + "\"size\":10,\"added\":1}";
        String dup = "{\"id\":\"" + TEST_ID + "\",\"name\":\"b.mkv\"}";
        String badId = "{\"id\":\"../../etc/passwd\",\"name\":\"x\"}";
        String noName = "{\"id\":\"" + OTHER_ID + "\"}";
        String json = "[" + good + "," + dup + "," + badId + ","
                + noName + ",42]";
        VaultStore.ParsedIndex parsed =
                VaultStore.parseIndex(json, id -> true);
        assertEquals(1, parsed.entries.size());
        assertEquals("a.mkv", parsed.entries.get(0).name);
        assertEquals(4, parsed.preserved.size());
        // Save round-trips the preserved raw elements.
        String saved = VaultStore.serializeIndex(
                parsed.entries, parsed.preserved);
        VaultStore.ParsedIndex again =
                VaultStore.parseIndex(saved, id -> true);
        assertEquals(1, again.entries.size());
        assertEquals(4, again.preserved.size());
        // Blob genuinely gone: entry drops, nothing preserved.
        VaultStore.ParsedIndex gone =
                VaultStore.parseIndex("[" + good + "]", id -> false);
        assertEquals(0, gone.entries.size());
        assertEquals(0, gone.preserved.size());
        // Malformed top level throws instead of yielding empty.
        try {
            VaultStore.parseIndex("{not json", id -> true);
            fail("corrupt index parsed as empty");
        } catch (Exception expected) {}
        try {
            VaultStore.parseIndex("{\"a\":1}", id -> true);
            fail("non-array index parsed");
        } catch (Exception expected) {}
    }

    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(new File(path).toPath()),
                StandardCharsets.UTF_8);
    }
}
