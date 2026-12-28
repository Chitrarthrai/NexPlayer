package neel.nex.player;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** The backup file: "NXBK", version, then gzipped JSON, either plain or
 *  AES-256-GCM encrypted with a key made from the password. The header is
 *  authenticated too. Pure Java. */
final class BackupFile {
    static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int MAX_JSON = 32 * 1024 * 1024;
    static final int MIN_PASSWORD = 8;
    private static final byte[] MAGIC = {'N', 'X', 'B', 'K', 1};
    private static final byte PLAIN = 0, LOCKED = 1;
    private static final int ITERATIONS = 150_000, MAX_ITERATIONS = 1_000_000;
    private static final int SALT = 16, IV = 12;
    /** magic + kind; when locked also salt, iterations, iv. */
    private static final int HEAD = 6, LOCKED_HEAD = HEAD + SALT + 4 + IV;

    /** The message is a sentence for the user. */
    static final class Problem extends Exception {
        Problem(String message) { super(message); }
    }

    private BackupFile() {}

    static byte[] write(String json, char[] password) throws Problem {
        try {
            ByteArrayOutputStream packed = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(packed)) {
                gz.write(json.getBytes(StandardCharsets.UTF_8));
            }
            byte[] body = packed.toByteArray();
            byte[] out;
            if (password == null || password.length == 0) {
                out = ByteBuffer.allocate(HEAD + body.length).put(MAGIC).put(PLAIN).put(body).array();
            } else {
                byte[] salt = new byte[SALT], iv = new byte[IV];
                SecureRandom r = new SecureRandom();
                r.nextBytes(salt);
                r.nextBytes(iv);
                byte[] head = ByteBuffer.allocate(LOCKED_HEAD).put(MAGIC).put(LOCKED)
                        .put(salt).putInt(ITERATIONS).put(iv).array();
                byte[] sealed = cipher(Cipher.ENCRYPT_MODE, head, password).doFinal(body);
                out = ByteBuffer.allocate(head.length + sealed.length).put(head).put(sealed).array();
            }
            if (out.length > MAX_BYTES) throw new Problem("The backup is too large.");
            return out;
        } catch (IOException | GeneralSecurityException e) {
            throw new Problem("The backup couldn't be made.");
        }
    }

    static boolean isBackup(byte[] d) {
        return d != null && d.length > HEAD && Arrays.equals(Arrays.copyOf(d, MAGIC.length), MAGIC)
                && (d[5] == PLAIN || d[5] == LOCKED && d.length > LOCKED_HEAD);
    }

    static boolean locked(byte[] d) { return isBackup(d) && d[5] == LOCKED; }

    static String read(byte[] d, char[] password) throws Problem {
        if (d != null && d.length > MAX_BYTES) throw new Problem("That file is too large to be a backup.");
        if (!isBackup(d)) throw new Problem("That isn't a NexPlayer backup, or it needs a newer NexPlayer.");
        byte[] body;
        if (d[5] == PLAIN) {
            body = Arrays.copyOfRange(d, HEAD, d.length);
        } else {
            if (password == null || password.length == 0) throw new Problem("This backup needs its password.");
            try {
                body = cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(d, LOCKED_HEAD), password)
                        .doFinal(d, LOCKED_HEAD, d.length - LOCKED_HEAD);
            } catch (GeneralSecurityException e) {
                throw new Problem("That password isn't right, or the file is damaged.");
            }
        }
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) {
                if (out.size() + n > MAX_JSON) throw new Problem("That backup is damaged.");
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new Problem("That backup is damaged.");
        }
    }

    private static Cipher cipher(int mode, byte[] head, char[] password)
            throws GeneralSecurityException {
        ByteBuffer b = ByteBuffer.wrap(head, HEAD, head.length - HEAD);
        byte[] salt = new byte[SALT], iv = new byte[IV];
        b.get(salt);
        int iterations = b.getInt();
        b.get(iv);
        // From the file: a huge number would hang the phone.
        if (iterations < 10_000 || iterations > MAX_ITERATIONS)
            throw new GeneralSecurityException("iterations");
        byte[] key = PassKey.derive(password, salt, iterations, 32);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            c.updateAAD(head);
            return c;
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }
}
