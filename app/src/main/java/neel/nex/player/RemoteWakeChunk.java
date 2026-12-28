package neel.nex.player;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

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
 * So the MAC is manual-only (long-press a saved TV), stored
 * sealed with the TV record, wiped with it.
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
        byte[] mac = parseMac(macText);
        if (mac == null) return false;
        byte[] packet = magicPacket(mac);
        String[] targets = {"255.255.255.255",
                subnetBroadcast(host),
                RemoteIdentityChunk.isPrivateHost(host) ? host : null};
        boolean sent = false;
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setBroadcast(true);
            for (int round = 0; round < ROUNDS; round++) {
                for (String target : targets) {
                    if (target == null) continue;
                    try {
                        socket.send(new DatagramPacket(packet,
                                packet.length,
                                InetAddress.getByName(target), WOL_PORT));
                        sent = true;
                    } catch (IOException | RuntimeException ignored) {
                        // One target failing (e.g. no route to the
                        // limited broadcast) must not stop the rest.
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
        }
        return sent;
    }
}
