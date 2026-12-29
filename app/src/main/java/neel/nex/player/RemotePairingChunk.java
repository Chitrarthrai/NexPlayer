package neel.nex.player;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSocket;

/**
 * TV Remote protocol logic (Android TV Remote v2), chunk 3 of 5:
 * pairing on TLS 6467. start() runs the handshake until the TV
 * shows its 6-character code; finish(code) proves the code was
 * read from the TV screen and returns the SHA-256 pin of the
 * TV's certificate for every later connection. One-shot: create
 * a new instance per attempt, close() when done either way.
 * All calls block — run off the UI thread.
 *
 * Adapted from Pocket Remote (Ad-free-TV-remote) by Shivu,
 * https://github.com/xway98/Ad-free-TV-remote, upstream commit
 * 64c004ecfeca86fabc8f06015a94417c446a5ab7 — MIT License:
 *
 * Copyright (c) 2026 Shivu
 *
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or
 * sell copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following
 * conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 *
 * NexPlayer hardening vs the source: the host must pass the
 * private-LAN gate before any socket opens, and the code-entry
 * wait gets a longer read timeout than the handshake so typing
 * the code is not raced by the 8s handshake timeout.
 *
 * VAPT M1: the connect handle exists before the socket does, so
 * close() aborts an in-flight connect/handshake/message wait;
 * the handshake messages and the finish() exchange each run
 * under one overall deadline (watchdog-closed socket), so a
 * trickling peer cannot wedge the shared background thread.
 */
final class RemotePairingChunk implements Closeable {
    static final int PORT = 6467;
    private static final int STATUS_OK = 200;
    private static final int HANDSHAKE_TIMEOUT_MS = 8_000;
    private static final int CODE_ENTRY_TIMEOUT_MS = 120_000;

    private final RemoteIdentityChunk identity;
    private final String host;
    private final String clientName;
    private final RemoteIdentityChunk.ConnectHandle handle =
            new RemoteIdentityChunk.ConnectHandle();
    private volatile SSLSocket socket;
    private volatile InputStream in;
    private volatile OutputStream out;
    private boolean started;   // guarded by this
    private boolean finishing; // guarded by this
    private boolean finished;  // guarded by this
    private volatile boolean closed;
    private final AtomicBoolean closeStarted =
            new AtomicBoolean(false);

    /**
     * The client name shown to the TV is derived from the
     * identity itself — it is the certificate CN, unique per
     * phone (E) — never a caller-supplied string, so pairing
     * name and cert name cannot diverge or fall back to the
     * legacy generic name that made a second phone evict the
     * first from the TV's pairing store.
     */
    RemotePairingChunk(RemoteIdentityChunk identity, String host) {
        RemoteIdentityChunk.requirePrivateHost(host);
        if (identity == null) throw new IllegalArgumentException("identity required");
        if (!identity.isUniqueIdentity()) {
            throw new IllegalArgumentException(
                    "pairing requires a unique per-phone identity");
        }
        this.identity = identity;
        this.host = host;
        this.clientName = identity.clientName();
    }

    /** Client name presented to the TV (== cert CN). */
    String clientName() { return clientName; }

    /** Connects and handshakes up to the TV displaying its code.
     *  On any failure the socket is closed before rethrowing —
     *  a failed attempt never leaks a connection. */
    void start() throws IOException {
        synchronized (this) {
            if (started) throw new IllegalStateException("pairing already started");
            if (closed) throw new IllegalStateException("pairing closed");
            started = true;
        }
        ScheduledFuture<?> deadline = null;
        try {
            // No pin yet — this handshake is what establishes it; the
            // code proof below binds both certificates together.
            SSLSocket s = identity.connectPairing(
                    host, PORT, HANDSHAKE_TIMEOUT_MS, handle);
            socket = s;
            if (closed) throw new IOException("pairing closed while connecting");
            in = s.getInputStream();
            out = s.getOutputStream();
            // One overall deadline for the three handshake
            // exchanges: per-read SoTimeout alone lets a peer
            // trickle a byte at a time forever (VAPT M1).
            long deadlineAt = System.nanoTime() + TimeUnit.MILLISECONDS
                    .toNanos(HANDSHAKE_TIMEOUT_MS * 2L);
            deadline = RemoteIdentityChunk.closeAtDeadline(
                    handle, HANDSHAKE_TIMEOUT_MS * 2L);
            s.setSoTimeout(remainingMs(deadlineAt));

            send(new RemotePbChunk.Writer().varint(1, 2).varint(2, STATUS_OK)
                    .message(10, new RemotePbChunk.Writer()
                            .string(1, "atvremote").string(2, clientName)));
            expect(11, "pairing request");

            RemotePbChunk.Writer encoding = new RemotePbChunk.Writer()
                    .varint(1, 3).varint(2, 6); // hex encoding, 6 chars
            send(new RemotePbChunk.Writer().varint(1, 2).varint(2, STATUS_OK)
                    .message(20, new RemotePbChunk.Writer()
                            .message(1, encoding).varint(3, 1)));
            expect(20, "options");

            send(new RemotePbChunk.Writer().varint(1, 2).varint(2, STATUS_OK)
                    .message(30, new RemotePbChunk.Writer()
                            .message(1, new RemotePbChunk.Writer()
                                    .varint(1, 3).varint(2, 6))
                            .varint(2, 1)));
            expect(31, "configuration");

            // The TV is showing the code now; give the user time to type.
            if (deadline != null) deadline.cancel(false);
            handle.disarmDeadline();
            if (closed) throw new IOException("pairing closed");
            s.setSoTimeout(CODE_ENTRY_TIMEOUT_MS);
        } catch (IOException | RuntimeException e) {
            if (deadline != null) deadline.cancel(false);
            handle.disarmDeadline();
            close();
            throw e;
        }
    }

    private static int remainingMs(long deadlineAtNanos) throws IOException {
        long left = TimeUnit.NANOSECONDS.toMillis(
                deadlineAtNanos - System.nanoTime());
        if (left <= 0) throw new IOException("pairing timed out");
        return (int) Math.min(left, Integer.MAX_VALUE);
    }

    /**
     * Sends the code proof. On success the TV trusts this identity.
     *
     * @return SHA-256 of the TV's certificate — store it with
     *         RemoteIdentityChunk.savePin and pass it to every
     *         RemoteSessionChunk for this host.
     * @throws SecurityException if the code is malformed or does
     *         not match the TV (nothing is sent in that case, so a
     *         typo never reaches the TV as a failed attempt).
     */
    byte[] finish(String code) throws IOException {
        final SSLSocket s;
        synchronized (this) {
            if (!started || socket == null || closed) {
                throw new IllegalStateException("pairing not started");
            }
            if (finished) {
                throw new IllegalStateException("pairing already finished");
            }
            s = socket;
        }
        String normalized = normalizeCode(code);
        if (normalized == null) {
            throw new SecurityException("The code is 6 characters, 0-9 and A-F");
        }
        ScheduledFuture<?> deadline = null;
        try {
            Certificate[] chain = s.getSession().getPeerCertificates();
            if (chain == null || chain.length == 0) {
                throw new IOException("The TV sent no certificate");
            }
            // A31: never blind-cast — an EC TV cert is a
            // distinct, unfixable-by-retry failure.
            if (!(chain[0].getPublicKey() instanceof RSAPublicKey)) {
                throw new IOException(
                        "The TV's certificate is not RSA",
                        new RemoteIdentityChunk.NonRsaCertException(
                                "non-RSA TV certificate"));
            }
            if (!(identity.cert().getPublicKey()
                    instanceof RSAPublicKey)) {
                throw new IOException(
                        "The phone identity is not RSA");
            }
            RSAPublicKey server = (RSAPublicKey) chain[0].getPublicKey();
            RSAPublicKey client = (RSAPublicKey) identity.cert().getPublicKey();
            byte[] digest = secretDigest(client, server, normalized);
            if (!codeMatchesDigest(digest, normalized)) {
                throw new SecurityException(
                        "That code doesn't match. Check the TV and try again");
            }
            // Claim the one finish attempt before sending, so a
            // double submit can never send two proofs.
            synchronized (this) {
                if (closed) throw new IOException("pairing closed");
                if (finishing || finished) {
                    throw new IllegalStateException(
                            "pairing already finishing");
                }
                finishing = true;
            }
            // The secret exchange gets the same overall-deadline
            // treatment as the handshake (VAPT M1).
            long deadlineAt = System.nanoTime() + TimeUnit.MILLISECONDS
                    .toNanos(HANDSHAKE_TIMEOUT_MS * 2L);
            deadline = RemoteIdentityChunk.closeAtDeadline(
                    handle, HANDSHAKE_TIMEOUT_MS * 2L);
            s.setSoTimeout(remainingMs(deadlineAt));
            send(new RemotePbChunk.Writer().varint(1, 2).varint(2, STATUS_OK)
                    .message(40, new RemotePbChunk.Writer().bytes(1, digest)));
            expect(41, "secret");
            if (deadline != null) deadline.cancel(false);
            handle.disarmDeadline();
            if (closed) throw new IOException("pairing closed");
            synchronized (this) {
                finished = true;
            }
            return RemoteIdentityChunk.sha256(chain[0].getEncoded());
        } catch (SecurityException e) {
            // Wrong/malformed code: nothing was sent, the socket
            // stays open so the user can retype and call again.
            throw e;
        } catch (IOException e) {
            if (deadline != null) deadline.cancel(false);
            handle.disarmDeadline();
            close();
            throw e;
        } catch (GeneralSecurityException | ClassCastException e) {
            if (deadline != null) deadline.cancel(false);
            handle.disarmDeadline();
            close();
            throw new IOException("Pairing failed: " + e.getMessage(), e);
        }
    }

    /** The exact identity this pairing presented to the TV.
     *  The post-pair probe must reuse THIS object, never a
     *  fresh loadOrCreate (7.5.3 probe-identity guard). */
    RemoteIdentityChunk identity() { return identity; }

    /** Synchronous close for the pairing background thread
     *  only (7.5.3): after finish() ack, the TLS close_notify
     *  must actually leave before the probe session opens —
     *  the async close could still be queued on the shared
     *  deadline thread while the TV is deciding whether the
     *  pairing committed. Never call on the main thread
     *  (close_notify write = NetworkOnMainThreadException).
     *  Idempotent with close(). */
    void closeSync() {
        if (!closeStarted.compareAndSet(false, true)) return;
        closed = true;
        SSLSocket s = socket;
        socket = null;
        in = null;
        out = null;
        if (s != null) {
            try { s.setSoTimeout(2_000); } catch (Exception ignored) {}
        }
        // Synchronous handle cancel closes the socket
        // synchronously on this (background) thread.
        handle.cancel();
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** Idempotent; safe from any thread, including while start()
     *  or finish() is blocked on the socket. */
    @Override
    public void close() {
        if (!closeStarted.compareAndSet(false, true)) return;
        closed = true;
        // Aborts an in-flight connect/handshake/message wait
        // even before start() has a socket to close (VAPT
        // M1/L2) — asynchronously: cancelPairing() runs on the
        // main thread (dialog dismiss, toggle-off wipe) and a
        // synchronous SSLSocket.close() there writes the TLS
        // close_notify on main and crashes, same as the
        // session onStop crash. The cancelled flag still flips
        // synchronously, so no secret write can resurrect.
        handle.cancelAsync();
        SSLSocket s = socket;
        socket = null;
        in = null;
        out = null;
        RemoteIdentityChunk.closeAsync(s);
    }

    // ---- code proof (pure, JVM-tested) ---------------------------

    /** Trimmed upper-case 6-hex code, or null if malformed. */
    static String normalizeCode(String code) {
        if (code == null) return null;
        String c = code.trim().toUpperCase(Locale.ROOT);
        if (c.length() != 6) return null;
        for (int i = 0; i < c.length(); i++) {
            if (Character.digit(c.charAt(i), 16) < 0) return null;
        }
        return c;
    }

    /**
     * The pairing secret: SHA-256 over client modulus, client
     * exponent, server modulus, server exponent (each unsigned
     * big-endian, no sign byte), then the last 4 hex chars of the
     * code as 2 bytes. The first 2 hex chars of the code are the
     * expected first digest byte — that is what binds the code
     * shown on the TV to both certificates.
     */
    static byte[] secretDigest(RSAPublicKey client, RSAPublicKey server, String code)
            throws GeneralSecurityException {
        String normalized = normalizeCode(code);
        if (client == null || server == null || normalized == null) {
            throw new IllegalArgumentException("bad pairing inputs");
        }
        byte[] suffix = RemoteIdentityChunk.fromHex(normalized.substring(2));
        if (suffix == null) throw new IllegalArgumentException("bad code");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        sha.update(unsigned(client.getModulus()));
        sha.update(unsigned(client.getPublicExponent()));
        sha.update(unsigned(server.getModulus()));
        sha.update(unsigned(server.getPublicExponent()));
        sha.update(suffix);
        return sha.digest();
    }

    static boolean codeMatchesDigest(byte[] digest, String code) {
        if (digest == null || digest.length == 0 || code == null || code.length() != 6) {
            return false;
        }
        int expected = Integer.parseInt(code.substring(0, 2), 16);
        return (digest[0] & 0xFF) == expected;
    }

    /** Big-endian bytes without a sign byte, the hashed form. */
    static byte[] unsigned(BigInteger v) {
        if (v == null) throw new IllegalArgumentException("null value");
        byte[] b = v.toByteArray();
        return (b.length > 1 && b[0] == 0) ? Arrays.copyOfRange(b, 1, b.length) : b;
    }

    // ---- wire ----------------------------------------------------

    private void send(RemotePbChunk.Writer msg) throws IOException {
        OutputStream o = out;
        if (o == null) throw new IOException("pairing closed");
        RemotePbChunk.writeFrame(o, msg.toBytes());
    }

    private void expect(int field, String what) throws IOException {
        List<RemotePbChunk.Field> msg;
        InputStream input = in;
        if (input == null) throw new IOException("pairing closed");
        try {
            msg = RemotePbChunk.parse(RemotePbChunk.readFrame(input));
        } catch (IllegalArgumentException e) {
            throw new IOException("Malformed reply from the TV while waiting for "
                    + what, e);
        }
        RemotePbChunk.Field status = RemotePbChunk.find(msg, 2);
        if (status != null && status.num != STATUS_OK) {
            throw new IOException("The TV refused pairing (" + status.num + ")");
        }
        if (RemotePbChunk.find(msg, field) == null) {
            throw new IOException("Unexpected reply from the TV while waiting for " + what);
        }
    }
}
