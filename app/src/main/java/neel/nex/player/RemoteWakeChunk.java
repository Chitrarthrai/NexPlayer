package neel.nex.player;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * Wake-on-LAN for a paired TV that left the network in standby
 * (many TVs drop off Wi-Fi ~10 s after standby, so no remote
 * key can reach them — the exact-source behaviour of
 * SerpentSoftware-TVRemote: power then sends a magic packet
 * instead, MAC entered by hand from the router's device list,
 * TV network-standby/WoL setting must be on).
 *
 * The MAC cannot be learned automatically on modern Android:
 * /proc/net/arp and `ip neigh` are blocked for apps targeting
 * Android 10/11+, there is no neighbour API, and the
 * _androidtvremote2._tcp TXT `bt` value is the TV's Bluetooth
 * address, NOT its network MAC — using it would wake nothing.
 * Auto-learned on ready from Cast eureka_info when the TV
 * offers it (manual long-press entry remains the fallback),
 * stored sealed with the TV record, wiped with it.
 *
 * Magic packet: 6x 0xFF + the 6-byte MAC repeated 16 times
 * (102 bytes), UDP broadcast port 9 — sent to the limited
 * broadcast, the saved host's /24 subnet broadcast (directed
 * broadcast is what some TVs/routers require), and the saved
 * host itself, 3 rounds. Pure parts are JVM-tested; send()
 * blocks briefly, call off the UI thread.
 */
final class RemoteWakeChunk {

    static final int WOL_PORT = 9;
    private static final int ROUNDS = 3;
    private static final long ROUND_GAP_MS = 120L;

    private RemoteWakeChunk() {}

    /**
     * Parses a MAC in colon, dash, dot or bare-hex form
     * ("AA:BB:CC:DD:EE:FF", "aa-bb-…", "aabb.ccdd.eeff",
     * "aabbccddeeff"). Returns 6 bytes, or null for anything
     * else — including the broadcast address, all-zero, and
     * multicast addresses (low bit of first octet set), none
     * of which can be a TV's unicast NIC address.
     */
    static byte[] parseMac(String text) {
        // Length cap first: a pasted blob is not a MAC.
        if (text != null && text.length() > 32) return null;
        if (text == null) return null;
        String hex = text.trim().replace(":", "").replace("-", "")
                .replace(".", "").replace(" ", "");
        if (hex.length() != 12) return null;
        byte[] mac = new byte[6];
        for (int i = 0; i < 6; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            mac[i] = (byte) ((hi << 4) | lo);
        }
        if ((mac[0] & 1) != 0) return null; // multicast/broadcast
        boolean allZero = true;
        for (byte b : mac) if (b != 0) allZero = false;
        return allZero ? null : mac;
    }

    /** Canonical "AA:BB:CC:DD:EE:FF", or "" if unparseable. */
    static String formatMac(String text) {
        byte[] mac = parseMac(text);
        if (mac == null) return "";
        StringBuilder sb = new StringBuilder(17);
        for (int i = 0; i < 6; i++) {
            if (i > 0) sb.append(':');
            sb.append(String.format("%02X", mac[i] & 0xFF));
        }
        return sb.toString();
    }

    /** 102-byte magic packet for a parsed MAC. */
    static byte[] magicPacket(byte[] mac) {
        if (mac == null || mac.length != 6) {
            throw new IllegalArgumentException("MAC must be 6 bytes");
        }
        byte[] packet = new byte[6 + 16 * 6];
        for (int i = 0; i < 6; i++) packet[i] = (byte) 0xFF;
        for (int r = 0; r < 16; r++) {
            System.arraycopy(mac, 0, packet, 6 + r * 6, 6);
        }
        return packet;
    }

    /**
     * /24 subnet broadcast for a private host ("192.168.1.50"
     * -> "192.168.1.255"), or null if the host is not a
     * private IPv4 literal. Home LANs are /24 in practice;
     * the limited broadcast is always sent too, so a wider
     * subnet still gets a packet.
     */
    static String subnetBroadcast(String host) {
        if (!RemoteIdentityChunk.isPrivateHost(host)) return null;
        int dot = host.lastIndexOf('.');
        return host.substring(0, dot + 1) + "255";
    }

    /**
     * Sends the magic packet for {@code macText} toward the
     * TV at {@code host}. @return true if at least one packet
     * was sent. Blocks up to ~0.4 s (3 rounds); off-UI only.
     * Sending is not waking: the TV still needs its network
     * standby/WoL setting on, and the reconnect loop is what
     * proves it came back.
     */
    static boolean send(String macText, String host) {
        return send(macText, host, null);
    }

    /** Context form (A29 remainder): binds the socket to the
     *  Wi-Fi Network whose subnet contains the TV (so a VPN
     *  default route cannot steal the packet) and holds a
     *  multicast lock for the send. Falls back to the
     *  interface-address bind, then unbound. */
    static boolean send(String macText, String host, Context ctx) {
        byte[] mac = parseMac(macText);
        if (mac == null) return false;
        byte[] packet = magicPacket(mac);
        java.util.LinkedHashSet<String> targetSet =
                new java.util.LinkedHashSet<>();
        targetSet.add("255.255.255.255");
        String directed = directedBroadcast(host);
        if (directed != null) targetSet.add(directed);
        String b24 = subnetBroadcast(host);
        if (b24 != null) targetSet.add(b24);
        if (RemoteIdentityChunk.isPrivateHost(host)) {
            targetSet.add(host);
        }
        String[] targets = targetSet.toArray(new String[0]);
        boolean sent = false;
        DatagramSocket socket = null;
        WifiManager.MulticastLock lock = null;
        try {
            if (ctx != null) {
                try {
                    WifiManager wifi = (WifiManager) ctx
                            .getApplicationContext()
                            .getSystemService(Context.WIFI_SERVICE);
                    if (wifi != null) {
                        lock = wifi.createMulticastLock(
                                "nexplayer-wol");
                        lock.setReferenceCounted(false);
                        lock.acquire();
                    }
                } catch (RuntimeException ignored) {
                    lock = null;
                }
            }
            socket = boundSocket(host, ctx);
            socket.setBroadcast(true);
            for (int round = 0; round < ROUNDS; round++) {
                for (String target : targets) {
                    if (target == null) continue;
                    for (int port : new int[]{WOL_PORT, 7}) {
                      try {
                        socket.send(new DatagramPacket(packet,
                                packet.length,
                                InetAddress.getByName(target), port));
                        sent = true;
                    } catch (IOException | RuntimeException ignored) {
                        // One target failing (e.g. no route to the
                        // limited broadcast) must not stop the rest.
                    }
                    }
                }
                if (round + 1 < ROUNDS) {
                    try {
                        Thread.sleep(ROUND_GAP_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            return sent;
        } finally {
            if (socket != null) socket.close();
            if (lock != null && lock.isHeld()) {
                try { lock.release(); }
                catch (RuntimeException ignored) {}
            }
        }
        return sent;
    }

    /** Directed broadcast of the local interface subnet that
     *  contains {@code host}, using its real prefix length
     *  (a /16 or /23 LAN gets its true broadcast, not just
     *  the /24 guess). Null when no interface contains it. */
    static String directedBroadcast(String host) {
        if (!RemoteIdentityChunk.isPrivateHost(host)) return null;
        try {
            Enumeration<NetworkInterface> ifaces =
                    NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) continue;
                for (java.net.InterfaceAddress ia
                        : iface.getInterfaceAddresses()) {
                    InetAddress addr = ia.getAddress();
                    if (!(addr instanceof Inet4Address)) continue;
                    String b = broadcastFor(addr.getHostAddress(),
                            ia.getNetworkPrefixLength(), host);
                    if (b != null) return b;
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return null;
    }

    /** Broadcast address if {@code host} is in
     *  {@code local/prefix}, else null. Pure. */
    static String broadcastFor(String local, int prefix,
                               String host) {
        long l = ipv4(local), h = ipv4(host);
        if (l < 0 || h < 0 || prefix < 0 || prefix > 32) {
            return null;
        }
        long mask = prefix == 0 ? 0L
                : (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
        if ((l & mask) != (h & mask)) return null;
        long b = (l & mask) | (~mask & 0xFFFFFFFFL);
        return ((b >>> 24) & 0xFF) + "." + ((b >>> 16) & 0xFF)
                + "." + ((b >>> 8) & 0xFF) + "." + (b & 0xFF);
    }

    private static long ipv4(String s) {
        if (s == null) return -1L;
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return -1L;
        long v = 0L;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return -1L;
            int n = 0;
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (c < '0' || c > '9') return -1L;
                n = n * 10 + (c - '0');
            }
            if (n > 255) return -1L;
            v = (v << 8) | n;
        }
        return v;
    }

    /**
     * Socket bound to the local interface that shares the
     * TV's subnet when one exists (A29), so the packet leaves
     * on Wi-Fi even when a VPN or another network is the
     * default route. Falls back to an unbound socket (the
     * old behaviour) when no such interface is found or the
     * bind fails; broadcasts are still sent either way.
     * Binding to the Wi-Fi Network object itself would need a
     * Context form above does the Network bind.
     */
    private static DatagramSocket boundSocket(String host,
                                               Context ctx)
            throws IOException {
        if (ctx != null) {
            DatagramSocket viaNetwork = networkBoundSocket(ctx, host);
            if (viaNetwork != null) return viaNetwork;
        }
        InetAddress bind = pickBindAddress(localAddresses(), host);
        if (bind != null) {
            DatagramSocket socket = new DatagramSocket(null);
            try {
                socket.setBroadcast(true);
                socket.bind(new InetSocketAddress(bind, 0));
                return socket;
            } catch (IOException | RuntimeException e) {
                socket.close();
            }
        }
        return new DatagramSocket();
    }

    /** Socket bound to the Wi-Fi Network carrying the TV's
     *  subnet, or null to fall back. Network.bindSocket is
     *  the only route that beats a VPN default route for
     *  broadcast egress. */
    private static DatagramSocket networkBoundSocket(
            Context ctx, String host) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx
                    .getApplicationContext().getSystemService(
                            Context.CONNECTIVITY_SERVICE);
            if (cm == null) return null;
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps =
                        cm.getNetworkCapabilities(network);
                if (caps == null || !caps.hasTransport(
                        NetworkCapabilities.TRANSPORT_WIFI)) {
                    continue;
                }
                LinkProperties props =
                        cm.getLinkProperties(network);
                if (props == null) continue;
                boolean carries = false;
                for (LinkAddress la : props.getLinkAddresses()) {
                    InetAddress addr = la.getAddress();
                    if (addr instanceof Inet4Address
                            && broadcastFor(addr.getHostAddress(),
                                    la.getPrefixLength(),
                                    host) != null) {
                        carries = true;
                        break;
                    }
                }
                if (!carries) continue;
                DatagramSocket socket;
                try { socket = new DatagramSocket(null); }
                catch (IOException e) { return null; }
                try {
                    socket.setBroadcast(true);
                    network.bindSocket(socket);
                    return socket;
                } catch (IOException | RuntimeException e) {
                    socket.close();
                    return null;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static List<InetAddress> localAddresses() {
        List<InetAddress> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces =
                    NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) continue;
                Enumeration<InetAddress> addrs =
                        iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address) out.add(addr);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // No interface list: unbound fallback in caller.
        }
        return out;
    }

    /** Local address in the host's /24, or null (unbound).
     *  Binding to an unrelated private interface (VPN /
     *  cellular) would force the packet out the wrong egress,
     *  so no same-subnet address means no bind. Pure. */
    static InetAddress pickBindAddress(
            List<InetAddress> candidates, String host) {
        if (candidates == null
                || !RemoteIdentityChunk.isPrivateHost(host)) {
            return null;
        }
        String hostPrefix =
                host.substring(0, host.lastIndexOf('.') + 1);
        for (InetAddress addr : candidates) {
            if (addr == null) continue;
            String ip = addr.getHostAddress();
            if (ip != null && ip.startsWith(hostPrefix)) {
                return addr;
            }
        }
        return null;
    }

    /** mDNS PTR query packet for a service type. Pure. */
    static byte[] mdnsQuery(String service) {
        java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream();
        out.write(0); out.write(0);   // id 0 (mDNS)
        out.write(0); out.write(0);   // flags: query
        out.write(0); out.write(1);   // qdcount
        out.write(0); out.write(0);
        out.write(0); out.write(0);
        out.write(0); out.write(0);
        for (String label : service.split("\\.")) {
            if (label.isEmpty()) continue;
            out.write(label.length());
            for (int i = 0; i < label.length(); i++) {
                out.write((byte) label.charAt(i));
            }
        }
        out.write(0);
        out.write(0); out.write(12);  // PTR
        out.write(0); out.write(1);   // IN
        return out.toByteArray();
    }

    /**
     * Wake-on-demand burst (29 Dec, Google-remote instant
     * wake): a network-standby TV's firmware wakes its
     * network stack on matching traffic — mDNS queries for
     * its services and unicast packets to its address —
     * even with no WoL MAC known. Fires mDNS PTR queries
     * (_androidtvremote2 + _googlecast, multicast and
     * unicast to the TV) plus tiny UDP probes to the
     * remote/Cast ports, 3 rounds. Harmless to an awake TV
     * (queries/probes only, nothing that powers a screen
     * by itself); the queued KEY_POWER on ready is what
     * turns the screen on. Off-UI only.
     * @return true if at least one packet was sent. */
    static boolean wakeBurst(String host, Context ctx) {
        if (!RemoteIdentityChunk.isPrivateHost(host)) {
            return false;
        }
        byte[][] queries = {
                mdnsQuery("_androidtvremote2._tcp.local"),
                mdnsQuery("_googlecast._tcp.local")};
        boolean sent = false;
        DatagramSocket socket = null;
        WifiManager.MulticastLock lock = null;
        try {
            if (ctx != null) {
                try {
                    WifiManager wifi = (WifiManager) ctx
                            .getApplicationContext()
                            .getSystemService(Context.WIFI_SERVICE);
                    if (wifi != null) {
                        lock = wifi.createMulticastLock(
                                "nexplayer-wake-burst");
                        lock.setReferenceCounted(false);
                        lock.acquire();
                    }
                } catch (RuntimeException ignored) {
                    lock = null;
                }
            }
            socket = boundSocket(host, ctx);
            socket.setBroadcast(true);
            InetAddress tv = InetAddress.getByName(host);
            InetAddress mdns = InetAddress.getByName(
                    "224.0.0.251");
            byte[] probe = new byte[]{0};
            for (int round = 0; round < ROUNDS; round++) {
                for (byte[] q : queries) {
                    sent |= trySend(socket, q, mdns, 5353);
                    sent |= trySend(socket, q, tv, 5353);
                }
                sent |= trySend(socket, probe, tv, 6466);
                if (round + 1 < ROUNDS) {
                    try {
                        Thread.sleep(ROUND_GAP_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            return sent;
        } finally {
            if (socket != null) socket.close();
            if (lock != null && lock.isHeld()) {
                try { lock.release(); }
                catch (RuntimeException ignored) {}
            }
        }
        return sent;
    }


    /** Cast CONNECT frame (length-prefixed CastMessage
     *  protobuf): protocol_version=0, source
     *  sender-nexwake (never the controlling Cast
     *  sender's id: a second virtual connection under
     *  that id can be read by the receiver as that
     *  sender hanging up), destination receiver-0,
     *  connection namespace, payload {"type":"CONNECT"}.
     *  Remote wake and Cast keep separate identities.
     *  Pure. */
    static byte[] castConnectFrame() {
        return castFrame(
                "urn:x-cast:com.google.cast.tp.connection",
                "{\"type\":\"CONNECT\"}", null);
    }

    /** Cast frame; payloadUtf8 field6 or payloadBinary
     *  field7 (device-auth). Pure. */
    static byte[] castFrame(String namespace,
                            String payloadUtf8,
                            byte[] payloadBinary) {
        java.io.ByteArrayOutputStream body =
                new java.io.ByteArrayOutputStream();
        body.write(0x08); body.write(0);          // field1 varint
        writeCastString(body, 2, "sender-nexwake");
        writeCastString(body, 3, "receiver-0");
        writeCastString(body, 4, namespace);
        body.write(0x28);
        body.write(payloadBinary != null ? 1 : 0); // field5 type
        if (payloadBinary != null) {
            body.write((7 << 3) | 2);
            body.write(payloadBinary.length);
            body.write(payloadBinary, 0, payloadBinary.length);
        } else {
            writeCastString(body, 6, payloadUtf8);
        }
        byte[] b = body.toByteArray();
        byte[] frame = new byte[4 + b.length];
        frame[0] = (byte) (b.length >>> 24);
        frame[1] = (byte) (b.length >>> 16);
        frame[2] = (byte) (b.length >>> 8);
        frame[3] = (byte) b.length;
        System.arraycopy(b, 0, frame, 4, b.length);
        return frame;
    }

    private static void writeCastString(
            java.io.ByteArrayOutputStream out, int field,
            String value) {
        byte[] v = value.getBytes(
                java.nio.charset.StandardCharsets.UTF_8);
        out.write((field << 3) | 2);
        int n = v.length;
        while (true) {
            if ((n & ~0x7F) == 0) { out.write(n); break; }
            out.write((n & 0x7F) | 0x80); n >>>= 7;
        }
        out.write(v, 0, v.length);
    }

    /** Google-route wake: TLS to Cast port 8009 + CONNECT
     *  frame. Network-standby firmware wakes on this even
     *  when the remote port is dead. Private host only;
     *  the TV's self-signed Cast cert is accepted because
     *  nothing sensitive is sent (one CONNECT frame, no
     *  credentials, no media) and identity is still proven
     *  by the pinned remote handshake afterwards.
     *  Off-UI only. @return true if frame was written. */
    static boolean castConnectWake(String host) {
        if (!RemoteIdentityChunk.isPrivateHost(host)) {
            return false;
        }
        javax.net.ssl.SSLSocket socket = null;
        try {
            javax.net.ssl.TrustManager[] trust =
                    new javax.net.ssl.TrustManager[]{
                    new javax.net.ssl.X509TrustManager() {
                        public void checkClientTrusted(
                                java.security.cert.X509Certificate[] c,
                                String a) {}
                        public void checkServerTrusted(
                                java.security.cert.X509Certificate[] c,
                                String a) {}
                        public java.security.cert.X509Certificate[]
                                getAcceptedIssuers() {
                            return new java.security.cert
                                    .X509Certificate[0];
                        }
                    }};
            javax.net.ssl.SSLContext ssl =
                    javax.net.ssl.SSLContext.getInstance("TLS");
            ssl.init(null, trust, null);
            socket = (javax.net.ssl.SSLSocket) ssl
                    .getSocketFactory().createSocket();
            socket.connect(new InetSocketAddress(host, 8009),
                    3000);
            socket.setSoTimeout(3000);
            socket.startHandshake();
            java.io.OutputStream out = socket.getOutputStream();
            // CONNECT only, under our own sender id. No
            // empty device-auth challenge (optional for
            // third-party senders; a receiver closing on
            // it made the CONNECT a false-positive write)
            // and no CLOSE frame: a wake stimulus must
            // never send a virtual-connection CLOSE. The
            // TLS socket close in finally ends only our
            // own connection.
            out.write(castConnectFrame());
            out.flush();
            drainCast(socket);
            return true;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (IOException ignored) {}
            }
        }
    }

    private static void drainCast(
            javax.net.ssl.SSLSocket socket) {
        try {
            socket.setSoTimeout(800);
            byte[] buf = new byte[4096];
            socket.getInputStream().read(buf);
        } catch (IOException ignored) {
            // No/slow reply is fine; stimulus was the write.
        }
    }

    /** Extract mac_address from eureka_info JSON. Pure. */
    static String macFromEureka(String json) {
        if (json == null || json.length() > 65536) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"mac_address\"\\s*:\\s*\"([^\"]+)\"")
                .matcher(json);
        return m.find() ? formatMac(m.group(1)) : "";
    }

    /** Auto-learn TV MAC from Cast eureka_info (awake TV
     *  only). Private host only, short timeouts, capped
     *  body. Off-UI. @return canonical MAC or "". */
    static String learnMac(String host) {
        if (!RemoteIdentityChunk.isPrivateHost(host)) return "";
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(
                    "http://" + host
                            + ":8008/setup/eureka_info")
                    .openConnection();
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(2500);
            conn.setInstanceFollowRedirects(false);
            if (conn.getResponseCode() != 200) return "";
            java.io.InputStream in = conn.getInputStream();
            byte[] buf = new byte[8192];
            java.io.ByteArrayOutputStream body =
                    new java.io.ByteArrayOutputStream();
            int n;
            while ((n = in.read(buf)) > 0) {
                body.write(buf, 0, n);
                if (body.size() > 65536) return "";
            }
            return macFromEureka(new String(body.toByteArray(),
                    java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean trySend(DatagramSocket socket,
                                   byte[] data,
                                   InetAddress addr, int port) {
        try {
            socket.send(new DatagramPacket(data, data.length,
                    addr, port));
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }
}
