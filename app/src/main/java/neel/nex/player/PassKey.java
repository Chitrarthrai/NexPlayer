package neel.nex.player;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** PBKDF2 with HMAC-SHA256. Written out because Android 7 has no
 *  "PBKDF2WithHmacSHA256" factory, and a backup made on one phone must
 *  open on any other. Checked against Java's own in PassKeyTest. */
final class PassKey {
    private PassKey() {}

    static byte[] derive(char[] pass, byte[] salt, int iterations, int bytes)
            throws GeneralSecurityException {
        if (pass == null || pass.length == 0 || iterations < 1)
            throw new GeneralSecurityException("empty password");
        ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(pass));
        byte[] key = new byte[encoded.remaining()];
        encoded.get(key);
        Arrays.fill(encoded.array(), (byte) 0);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] out = new byte[bytes];
            for (int block = 1, at = 0; at < bytes; block++) {
                mac.update(salt);
                byte[] u = mac.doFinal(new byte[]{(byte) (block >>> 24), (byte) (block >>> 16),
                        (byte) (block >>> 8), (byte) block});
                byte[] t = u.clone();
                for (int i = 1; i < iterations; i++) {
                    u = mac.doFinal(u);
                    for (int j = 0; j < t.length; j++) t[j] ^= u[j];
                }
                int n = Math.min(t.length, bytes - at);
                System.arraycopy(t, 0, out, at, n);
                at += n;
            }
            return out;
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }
}
