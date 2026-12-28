package neel.nex.player;

import static org.junit.Assert.*;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

public class PassKeyTest {
    @Test public void sameAsJavas() throws Exception {
        byte[] salt = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        for (int[] c : new int[][]{{1, 32}, {2, 20}, {1000, 32}, {77, 70}}) {
            byte[] want = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(new PBEKeySpec("pass word 9".toCharArray(), salt, c[0], c[1] * 8))
                    .getEncoded();
            assertArrayEquals(want, PassKey.derive("pass word 9".toCharArray(), salt, c[0], c[1]));
        }
    }

    @Test(expected = java.security.GeneralSecurityException.class)
    public void emptyPasswordRefused() throws Exception {
        PassKey.derive(new char[0], new byte[16], 10, 32);
    }
}
