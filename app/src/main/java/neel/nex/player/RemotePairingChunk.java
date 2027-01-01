package neel.nex.player;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.SSLSocket;

/**
 * CQ: fresh pick from Pocket Remote (Ad-free-TV-remote) by
 * Shivu, https://github.com/xway98/Ad-free-TV-remote — MIT.
 * Pairing on port 6467 exactly as upstream Pairing.java:
 * start() makes the TV show a 6-character code, finish(code)
 * proves the code was read from its screen and returns the
 * SHA-256 pin of the TV certificate. The only NexPlayer
 * difference is the identity presented: a fresh cert named
 * "NexPlayer <device> <random code>" every attempt (CN).
 * No deadlines, probe, grace or strike handling here.
 *
 * upstream commit 64c004ecfeca86fabc8f06015a94417c446a5ab7
 * MIT License: Copyright (c) 2026 Shivu
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or
 * sell copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following
 * conditions:
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 */
final class RemotePairingChunk implements Closeable {
    static final int PORT = 6467;
    private static final int STATUS_OK = 200;

    private final RemoteIdentityChunk identity;
    private final String host;
    private final String clientName;
    private SSLSocket socket;
    private InputStream in;
    private OutputStream out;

    RemotePairingChunk(RemoteIdentityChunk identity, String host) {
        RemoteIdentityChunk.requirePrivateHost(host);
        if (identity == null || !identity.isUniqueIdentity()) {
            throw new IllegalArgumentException(
                    "pairing requires a unique identity");
        }
        this.identity = identity;
        this.host = host;
        this.clientName = identity.clientName();
    }

    RemoteIdentityChunk identity() { return identity; }
    String clientName() { return clientName; }

    /** Connects and runs the handshake up to the point where
     *  the TV displays its code. Pocket exact. */
    void start() throws IOException {
        socket = identity.connectPairing(host, PORT, 8000);
        in = socket.getInputStream();
        out = socket.getOutputStream();

        send(new RemotePbChunk.Writer().varint(1, 2).varint(2, STATUS_OK)
                .message(10, new RemotePbChunk.Writer()
                        .string(1, "atvremote").string(2, clientName)));
        expect(11, "pairing request");

        RemotePbChunk.Writer encoding = new RemotePbChunk.Writer()
                .varint(1, 3).varint(2, 6);
        send(new RemotePbChunk.Writer().varint(1, 2).varint(2, STATUS_OK)
                .message(20, new RemotePbChunk.Writer()
                        .message(1, encoding).varint(3, 1)));
        expect(20, "options");

        send(new RemotePbChunk.Writer().varint(1, 2).varint(2, STATUS_OK)
                .message(30, new RemotePbChunk.Writer()
                        .message(1, new RemotePbChunk.Writer()
                                .varint(1, 3).varint(2, 6)).varint(2, 1)));
        expect(31, "configuration");
    }

    /**
     * @return SHA-256 of the TV certificate, to be remembered
     * and checked on every later connection
     * @throws SecurityException if the code is wrong
     */
    byte[] finish(String code) throws IOException {
        if (code == null || !code.matches("[0-9a-fA-F]{6}")) {
            throw new SecurityException(
                    "The code is 6 characters, 0-9 and A-F");
        }
        try {
            Certificate[] chain =
                    socket.getSession().getPeerCertificates();
            RSAPublicKey server =
                    (RSAPublicKey) chain[0].getPublicKey();
            RSAPublicKey client =
                    (RSAPublicKey) identity.cert().getPublicKey();

            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(unsigned(client.getModulus()));
            sha.update(unsigned(client.getPublicExponent()));
            sha.update(unsigned(server.getModulus()));
            sha.update(unsigned(server.getPublicExponent()));
            sha.update(hex(code.substring(2)));
            byte[] digest = sha.digest();
            if ((digest[0] & 0xFF)
                    != Integer.parseInt(code.substring(0, 2), 16)) {
                throw new SecurityException(
                        "That code doesn't match. Check the TV and try again");
            }

            send(new RemotePbChunk.Writer().varint(1, 2)
                    .varint(2, STATUS_OK)
                    .message(40, new RemotePbChunk.Writer()
                            .bytes(1, digest)));
            expect(41, "secret");
            return RemoteIdentityChunk.sha256(chain[0].getEncoded());
        } catch (java.security.GeneralSecurityException
                | ClassCastException e) {
            throw new IOException("Pairing failed: " + e.getMessage(), e);
        }
    }

    /** Pocket close() is synchronous (pairing thread). */
    void closeSync() {
        SSLSocket s = socket;
        try {
            if (s != null) s.close();
        } catch (IOException ignored) {
        }
    }

    /** Main-thread-safe cancel: async close funnel. */
    @Override public void close() {
        SSLSocket s = socket;
        if (s != null) RemoteIdentityChunk.closeAsync(s);
    }

    private void send(RemotePbChunk.Writer msg) throws IOException {
        RemotePbChunk.writeFrame(out, msg.toBytes());
    }

    private void expect(int field, String what) throws IOException {
        List<RemotePbChunk.Field> msg =
                RemotePbChunk.parse(RemotePbChunk.readFrame(in));
        RemotePbChunk.Field status = RemotePbChunk.find(msg, 2);
        if (status != null && status.num != STATUS_OK) {
            throw new IOException(
                    "The TV refused pairing (" + status.num + ")");
        }
        if (RemotePbChunk.find(msg, field) == null) {
            throw new IOException("Unexpected reply from the TV while waiting for " + what);
        }
    }

    private static byte[] unsigned(BigInteger v) {
        byte[] b = v.toByteArray();
        return (b.length > 1 && b[0] == 0)
                ? Arrays.copyOfRange(b, 1, b.length) : b;
    }

    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(
                    s.substring(i * 2, i * 2 + 2), 16);
        }
        return b;
    }
}
