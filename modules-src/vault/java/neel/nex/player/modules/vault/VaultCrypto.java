package neel.nex.player.modules.vault;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import neel.nex.player.modules.host.ModuleHost;

/** Vault encryption: per-file random AES-256 DEK wrapped by a
 *  Keystore KEK, data in AES-GCM chunks so playback can decrypt
 *  any byte range (seek) without decrypting the file. New blobs
 *  use 4 MiB chunks (fewer syscalls, better pipeline); old 1 MiB
 *  blobs stay readable — chunk size is stored in the header.
 *  Chunk IV = random 8-byte base nonce + chunk counter. NXV2
 *  (new blobs) chunk AAD binds entry id + SHA-256 of the whole
 *  header + chunk index, so a blob cannot be swapped under
 *  another entry, its header (wrapped DEK/nonce/chunk size/plain
 *  size) cannot be edited, and chunks cannot be reordered or
 *  spliced. NXV1 blobs stay readable with their index-only AAD.
 *  Bulk encrypt/decrypt runs through VaultPipeline. */
final class VaultCrypto {
    static final int CHUNK = 4 * 1024 * 1024;        // new blobs
    static final int LEGACY_CHUNK = 1024 * 1024;      // 5.0.7 blobs
    private static final byte[] MAGIC_V1 = {'N','X','V','1'};
    private static final byte[] MAGIC = {'N','X','V','2'};
    /** AAD context labels: an index seal can never be replayed as
     *  a wrapped DEK or vice versa. */
    static final String AAD_INDEX = "nexvault-index-v1";
    static final String AAD_DEK = "nexvault-dek-v1";
    private static final String ALIAS = "nexplayer_vault_kek";
    private VaultCrypto() {}

    static final class Header {
        long plainSize; int headerLen; int chunkSize; int version;
        byte[] baseNonce; SecretKey dek;
        /** NXV2 only: entry id this blob is bound to + header hash. */
        String entryId; String headerHash;
    }

    // D7: atomic get-then-generate across threads.
    private static synchronized SecretKey kek() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        KeyStore.Entry e = ks.getEntry(ALIAS, null);
        if (e instanceof KeyStore.SecretKeyEntry) return ((KeyStore.SecretKeyEntry) e).getSecretKey();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return g.generateKey();
    }

    static byte[] sealBytes(byte[] plain, String aadLabel) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, kek());
        if (aadLabel != null) c.updateAAD(aadLabel.getBytes(StandardCharsets.UTF_8));
        byte[] iv = c.getIV(), ct = c.doFinal(plain);
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return out;
    }
    /** Open an AAD-labelled seal; falls back to the pre-AAD format
     *  so existing indexes / NXV1 wrapped DEKs stay readable. The
     *  fallback is safe here: both live in app-private storage and
     *  the GCM tag still has to verify under the Keystore KEK. */
    static byte[] openBytes(byte[] sealed, String aadLabel) throws Exception {
        if (sealed.length <= 12) throw new IOException("sealed blob too short");
        try {
            return openWithAad(sealed, aadLabel);
        } catch (Exception e) {
            if (aadLabel == null) throw e;
            return openWithAad(sealed, null); // legacy unlabelled seal
        }
    }
    private static byte[] openWithAad(byte[] sealed, String aadLabel) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, kek(), new GCMParameterSpec(128, sealed, 0, 12));
        if (aadLabel != null) c.updateAAD(aadLabel.getBytes(StandardCharsets.UTF_8));
        return c.doFinal(sealed, 12, sealed.length - 12);
    }

    static long encrypt(InputStream in, OutputStream rawOut, long plainSize,
                        String entryId, ModuleHost.Progress progress) throws Exception {
        SecureRandom rnd = new SecureRandom();
        byte[] dekBytes = new byte[32]; rnd.nextBytes(dekBytes);
        byte[] baseNonce = new byte[8]; rnd.nextBytes(baseNonce);
        SecretKey dek = new SecretKeySpec(dekBytes, "AES");
        byte[] wrapped = sealBytes(dekBytes, AAD_DEK);
        Arrays.fill(dekBytes, (byte) 0);
        return encryptWithKey(in, rawOut, plainSize, dek, wrapped, baseNonce,
                CHUNK, 2, entryId, progress);
    }

    /** Header + pipelined chunks. Package-private with explicit
     *  key/chunk/version so unit tests can build old-format NXV1
     *  (1 MiB) blobs without Android Keystore and prove they still
     *  decrypt, and NXV2 blobs to prove tamper/swap refusal. */
    static long encryptWithKey(InputStream in, OutputStream rawOut, long plainSize,
                               SecretKey dek, byte[] wrapped, byte[] baseNonce,
                               int chunkSize, int version, String entryId,
                               ModuleHost.Progress progress)
            throws Exception {
        byte[] magic = version == 1 ? MAGIC_V1 : MAGIC;
        DataOutputStream out = new DataOutputStream(rawOut);
        out.write(magic); out.writeInt(wrapped.length); out.write(wrapped);
        out.write(baseNonce); out.writeInt(chunkSize); out.writeLong(plainSize);
        out.flush();
        Header h = new Header();
        h.version = version; h.entryId = entryId;
        h.headerHash = headerHash(magic, wrapped, baseNonce, chunkSize, plainSize);
        VaultPipeline.encryptChunks(in, rawOut, dek, baseNonce, chunkSize,
                plainSize, h, progress);
        return plainSize;
    }

    /** SHA-256 over the exact header bytes as written (big-endian
     *  fields), hex. Reconstructed identically on parse. */
    static String headerHash(byte[] magic, byte[] wrapped, byte[] baseNonce,
                             int chunkSize, long plainSize) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bos);
        d.write(magic); d.writeInt(wrapped.length); d.write(wrapped);
        d.write(baseNonce); d.writeInt(chunkSize); d.writeLong(plainSize);
        d.flush();
        byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(bos.toByteArray());
        StringBuilder sb = new StringBuilder();
        for (byte x : hash) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** expectedId binds an NXV2 blob to its index entry: a swapped
     *  blob decrypts under no other entry. NXV1 predates binding. */
    static Header readHeader(File blob, String expectedId) throws Exception {
        try (DataInputStream in = new DataInputStream(new FileInputStream(blob))) {
            return parseHeader(in, null, expectedId);
        }
    }

    /** Parse header; dekOverride skips Keystore unwrap (tests). */
    static Header parseHeader(DataInputStream in, SecretKey dekOverride,
                              String expectedId) throws Exception {
        byte[] magic = new byte[4]; in.readFully(magic);
        int version = Arrays.equals(magic, MAGIC) ? 2
                : Arrays.equals(magic, MAGIC_V1) ? 1 : 0;
        if (version == 0) throw new IOException("not a vault blob");
        int wl = in.readInt();
        if (wl <= 12 || wl > 4096) throw new IOException("bad wrapped key");
        byte[] wrapped = new byte[wl]; in.readFully(wrapped);
        byte[] baseNonce = new byte[8]; in.readFully(baseNonce);
        int chunk = in.readInt();
        if (chunk < 64 * 1024 || chunk > 16 * 1024 * 1024
                || (chunk & (chunk - 1)) != 0)
            throw new IOException("unsupported chunk size");
        Header h = new Header();
        h.plainSize = in.readLong();
        if (h.plainSize < 0) throw new IOException("bad size");
        h.version = version;
        h.entryId = expectedId;
        h.headerHash = headerHash(magic, wrapped, baseNonce, chunk, h.plainSize);
        h.baseNonce = baseNonce;
        h.chunkSize = chunk;
        h.headerLen = 4 + 4 + wl + 8 + 4 + 8;
        h.dek = dekOverride != null ? dekOverride
                : new SecretKeySpec(openBytes(wrapped, AAD_DEK), "AES");
        return h;
    }

    static long chunkCount(long plainSize, int chunkSize) {
        return plainSize == 0 ? 0 : (plainSize + chunkSize - 1) / chunkSize;
    }
    static long cipherOffset(int headerLen, long chunkIdx, int chunkSize) {
        return headerLen + chunkIdx * (chunkSize + 16L);
    }
    /** Exact blob size, for preallocation before writing. */
    static long blobSize(long plainSize) {
        // wrapped DEK: 12 IV + 32 key + 16 tag = 60 bytes
        return 4 + 4 + 60 + 8 + 4 + 8 + plainSize
                + chunkCount(plainSize, CHUNK) * 16L;
    }

    /** Decrypt plain bytes [start, start+len) into out (playback
     *  range path; buffers reused across chunks). */
    static void decryptRange(File blob, Header h, long start, long len, OutputStream out)
            throws Exception {
        if (start < 0 || len < 0 || start + len > h.plainSize)
            throw new IOException("range outside vault file");
        int cs = h.chunkSize;
        byte[] ct = new byte[cs + 16], pt = new byte[cs];
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        try (RandomAccessFile raf = new RandomAccessFile(blob, "r")) {
            long pos = start, remaining = len;
            while (remaining > 0) {
                long idx = pos / cs;
                int within = (int) (pos % cs);
                int plainChunk = (int) Math.min(cs, h.plainSize - idx * cs);
                raf.seek(cipherOffset(h.headerLen, idx, cs));
                raf.readFully(ct, 0, plainChunk + 16);
                c.init(Cipher.DECRYPT_MODE, h.dek,
                        new GCMParameterSpec(128, iv(h.baseNonce, (int) idx)));
                c.updateAAD(aad(h, (int) idx));
                c.doFinal(ct, 0, plainChunk + 16, pt, 0);
                int n = (int) Math.min(remaining, plainChunk - within);
                out.write(pt, within, n);
                pos += n; remaining -= n;
            }
        }
        Arrays.fill(pt, (byte) 0);
        out.flush();
    }

    static void decryptAll(File blob, String expectedId, OutputStream out,
                           ModuleHost.Progress progress) throws Exception {
        VaultPipeline.decryptAll(blob, readHeader(blob, expectedId), out, progress);
    }

    static byte[] iv(byte[] baseNonce, int idx) {
        byte[] iv = new byte[12];
        System.arraycopy(baseNonce, 0, iv, 0, 8);
        iv[8] = (byte) (idx >>> 24); iv[9] = (byte) (idx >>> 16);
        iv[10] = (byte) (idx >>> 8); iv[11] = (byte) idx;
        return iv;
    }
    /** Chunk AAD. NXV1: index only (legacy). NXV2: entry id +
     *  header hash + index — header edits and blob swaps fail the
     *  GCM tag on the first chunk touched. */
    static byte[] aad(Header h, int idx) {
        String s = h.version == 1 ? "NXV1:" + idx
                : "NXV2:" + h.entryId + ":" + h.headerHash + ":" + idx;
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
