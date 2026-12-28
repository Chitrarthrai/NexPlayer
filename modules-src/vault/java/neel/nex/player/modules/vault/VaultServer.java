package neel.nex.player.modules.vault;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;

/** Loopback-only streaming decrypt server for vault playback.
 *  Random 128-bit token in the path, binds 127.0.0.1 on an
 *  ephemeral port, HTTP Range support so libVLC can seek.
 *  One file per server instance; stop() on player exit/lock.
 *  A11 hardening: at most MAX_CLIENTS concurrent connections,
 *  request/header lines byte-capped, exact request-target match
 *  (constant-time), ranges validated — a local app that finds
 *  the port can neither exhaust threads/memory nor guess its
 *  way in with a substring token. */
final class VaultServer {
    private final File blob;
    private final String entryId;
    private final String token;
    private ServerSocket server;
    private Thread thread;
    private volatile boolean running;
    /** Live client sockets, so stop() cuts an in-flight
     *  decrypt stream instead of only closing the listener. */
    private final java.util.Set<Socket> clients =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    static final int MAX_CLIENTS = 8;
    static final int MAX_HEADER_LINES = 64;
    static final int MAX_LINE_BYTES = 8192;
    private final java.util.concurrent.Semaphore slots =
            new java.util.concurrent.Semaphore(MAX_CLIENTS);

    VaultServer(File blob, String entryId) {
        this.blob = blob;
        this.entryId = entryId;
        byte[] t = new byte[16];
        new SecureRandom().nextBytes(t);
        StringBuilder sb = new StringBuilder();
        for (byte b : t) sb.append(String.format(Locale.US, "%02x", b));
        token = sb.toString();
    }

    String start() throws Exception {
        VaultCrypto.Header h = VaultCrypto.readHeader(blob, entryId);
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        running = true;
        thread = new Thread(() -> loop(h), "nex-vault-server");
        thread.setDaemon(true);
        thread.start();
        return "http://127.0.0.1:" + server.getLocalPort() + "/" + token;
    }

    void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        for (Socket s : clients) {
            try { s.close(); } catch (Exception ignored) {}
        }
        clients.clear();
    }

    private void loop(VaultCrypto.Header h) {
        while (running) {
            try {
                Socket s = server.accept();
                if (!slots.tryAcquire()) {
                    // Cap reached: refuse fast, spawn nothing.
                    try { reply(s, 503, "Service Unavailable"); s.close(); }
                    catch (Exception ignored) {}
                    continue;
                }
                try {
                    Thread t = new Thread(() -> {
                        try { handle(s, h); }
                        finally { slots.release(); }
                    }, "nex-vault-conn");
                    t.setDaemon(true); t.start();
                } catch (Throwable startFailed) {
                    slots.release();
                    try { s.close(); } catch (Exception ignored) {}
                }
            } catch (Exception e) {
                if (!running) return;
            }
        }
    }

    /** Exact request-line check: "GET /<token> HTTP/1.x" and
     *  nothing else. Constant-time token compare. Package-private
     *  for guard tests. */
    static boolean requestLineOk(String line, String token) {
        if (line == null || token == null) return false;
        String[] parts = line.split(" ");
        if (parts.length != 3) return false;
        if (!"GET".equals(parts[0]) && !"HEAD".equals(parts[0])) return false;
        if (!parts[2].startsWith("HTTP/1.")) return false;
        byte[] want = ("/" + token).getBytes(StandardCharsets.US_ASCII);
        byte[] got = parts[1].getBytes(StandardCharsets.US_ASCII);
        return java.security.MessageDigest.isEqual(want, got);
    }

    /** One header line, byte-capped. Null on EOF or over-cap —
     *  never an unbounded readLine allocation. */
    static String readLineCapped(InputStream in, int maxBytes) throws Exception {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                byte[] b = buf.toByteArray();
                int len = b.length;
                if (len > 0 && b[len - 1] == '\r') len--;
                return new String(b, 0, len, StandardCharsets.US_ASCII);
            }
            if (buf.size() >= maxBytes) return null;
            buf.write(c);
        }
        return buf.size() == 0 ? null
                : new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private void handle(Socket s, VaultCrypto.Header h) {
        clients.add(s);
        try (Socket sock = s) {
            // stop() raced this accept: serve nothing.
            if (!running) return;
            // Short deadline for the header phase; the decrypt
            // stream itself gets the longer one below.
            sock.setSoTimeout(10000);
            // Absolute header deadline (setSoTimeout is only
            // per-read idle): a trickling client cannot hold
            // a slot forever.
            final java.util.concurrent.atomic.AtomicBoolean
                    headerDone =
                    new java.util.concurrent.atomic.AtomicBoolean();
            Thread watchdog = new Thread(() -> {
                try { Thread.sleep(10000); }
                catch (InterruptedException ignored) { return; }
                if (!headerDone.get()) {
                    try { sock.close(); } catch (Exception ignored) {}
                }
            }, "nex-vault-deadline");
            watchdog.setDaemon(true); watchdog.start();
            InputStream in = sock.getInputStream();
            String line = readLineCapped(in, MAX_LINE_BYTES);
            if (!requestLineOk(line, token)) {
                headerDone.set(true); watchdog.interrupt();
                reply(sock, 403, "Forbidden"); return;
            }
            boolean headOnly = line.startsWith("HEAD ");
            long start = 0, end = h.plainSize - 1;
            boolean range = false;
            String hdr;
            int headerLines = 0;
            while (true) {
                hdr = readLineCapped(in, MAX_LINE_BYTES);
                if (hdr == null) {
                    // EOF/over-cap mid-headers is not a clean
                    // end: refuse, never serve ignoring rest.
                    headerDone.set(true); watchdog.interrupt();
                    reply(sock, 431, "Headers Too Large"); return;
                }
                if (hdr.isEmpty()) break;
                if (++headerLines > MAX_HEADER_LINES) {
                    headerDone.set(true); watchdog.interrupt();
                    reply(sock, 431, "Headers Too Large"); return;
                }
                if (hdr.toLowerCase(Locale.US).startsWith("range:")) {
                    range = true;
                    String v = hdr.substring(6).trim();
                    if (v.startsWith("bytes=")) v = v.substring(6);
                    int dash = v.indexOf('-');
                    if (dash >= 0) {
                        String a = v.substring(0, dash).trim(), b = v.substring(dash + 1).trim();
                        try {
                            if (!a.isEmpty()) start = Long.parseLong(a);
                            if (!b.isEmpty()) end = Long.parseLong(b);
                            if (a.isEmpty() && !b.isEmpty()) { // suffix range
                                long n = Long.parseLong(b);
                                if (n <= 0) { reply(sock, 416, "Range Not Satisfiable"); return; }
                                start = Math.max(0, h.plainSize - n); end = h.plainSize - 1;
                            }
                        } catch (NumberFormatException bad) {
                            reply(sock, 416, "Range Not Satisfiable"); return;
                        }
                    }
                }
            }
            headerDone.set(true); watchdog.interrupt();
            if (h.plainSize == 0) { reply(sock, 200, "OK"); return; }
            end = Math.min(end, h.plainSize - 1);
            if (start < 0 || start >= h.plainSize || end < start) {
                reply(sock, 416, "Range Not Satisfiable"); return;
            }
            long len = end - start + 1;
            sock.setSoTimeout(30000);
            OutputStream out = sock.getOutputStream();
            String head = "HTTP/1.1 " + (range ? "206 Partial Content" : "200 OK") + "\r\n"
                    + "Content-Type: application/octet-stream\r\n"
                    + "Accept-Ranges: bytes\r\n"
                    + "Content-Length: " + len + "\r\n"
                    + (range ? "Content-Range: bytes " + start + "-" + end + "/" + h.plainSize + "\r\n" : "")
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.US_ASCII));
            if (!headOnly)
                VaultCrypto.decryptRange(blob, h, start, len, out);
            out.flush();
        } catch (Exception ignored) {
            // Client seek/close mid-stream is normal for libVLC.
        } finally {
            clients.remove(s);
        }
    }

    private void reply(Socket s, int code, String msg) {
        try {
            OutputStream out = s.getOutputStream();
            out.write(("HTTP/1.1 " + code + " " + msg + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (Exception ignored) {}
    }
}
