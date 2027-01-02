package neel.nex.player;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * TV Remote saved TVs: the paired-TV list (name / host / pin) the
 * Remote page shows first. Stored as one sealed string under a
 * "remote_" key in the existing backup-excluded "nexplayer" prefs
 * file — the same file and prefix RemoteIdentityChunk uses, so
 * its toggle-off sweep and this store's wipeAll() can never leave
 * half a reset behind. The pin inside each record is the hex
 * SHA-256 captured at pairing; the whole list is SecretStore
 * sealed (AES-GCM, Keystore key, no plaintext fallback): if
 * sealing fails the save is REFUSED, never stored in the clear.
 * A stored value that is not sealed is treated as absent.
 *
 * Record format (pure, unit-tested): one TV per line,
 * esc(name) TAB esc(host) TAB esc(pinHex) TAB esc(mac), where
 * mac is the optional manually-entered Wake-on-LAN MAC (""
 * when unset; older 3-field records decode with mac "") and
 * esc() escapes
 * backslash, tab and newline. Host is the identity of a TV:
 * saving a host that already exists replaces its record (a
 * re-pair refreshes name + pin instead of duplicating the row).
 * Every record is gated on the way in AND on the way out: the
 * host must pass RemoteIdentityChunk.isPrivateHost (private
 * LAN IPv4 only) and the pin must be exactly 32 bytes (64 hex
 * chars) — a tampered or stale record that fails either gate
 * is dropped, never connected to.
 */
final class RemoteStoreChunk {

    static final String KEY_TVS = "remote_tvs_v1";
    static final String KEY_MODE = "remote_control_mode";
    static final int MODE_DPAD = 0, MODE_SWIPE = 1;

    /** Most paired TVs kept; discovery floods cannot grow the
     *  sealed list without bound (VAPT M4). */
    static final int MAX_TVS = 32;

    /** Longest TV name kept/displayed. */
    static final int MAX_NAME_CHARS = 64;

    /**
     * TV-name sanitisation (VAPT L7): names arrive from mDNS,
     * i.e. from any LAN device. Control characters, bidi
     * overrides/isolates, zero-width and BOM characters are
     * stripped, whitespace collapses to single spaces, and the
     * result is capped — a name can never spoof UI structure
     * or push layout around. Pure, guard-tested.
     */
    static String sanitizeName(String name) {
        if (name == null) return "";
        StringBuilder sb = new StringBuilder();
        boolean pendingSpace = false;
        for (int i = 0; i < name.length()
                && sb.length() < MAX_NAME_CHARS; i++) {
            char c = name.charAt(i);
            if (Character.isWhitespace(c)) {
                // \n/\t are word separators, not deletions:
                // "Room\nTV" must not fuse into "RoomTV".
                pendingSpace = sb.length() > 0;
                continue;
            }
            if (c <= 0x1F || c == 0x7F
                    || (c >= 0x202A && c <= 0x202E)
                    || (c >= 0x2066 && c <= 0x2069)
                    || c == 0x200B || c == 0x200E || c == 0x200F
                    || c == 0xFEFF) {
                continue;
            }
            if (Character.isWhitespace(c)) {
                pendingSpace = sb.length() > 0;
                continue;
            }
            if (pendingSpace) {
                sb.append(' ');
                pendingSpace = false;
                if (sb.length() >= MAX_NAME_CHARS) break;
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    /** One paired TV. pin is lowercase hex SHA-256, may be "".
     *  mac is the optional Wake-on-LAN MAC in canonical form,
     *  "" when unset (manual entry only — see RemoteWakeChunk
     *  for why it cannot be learned automatically). */
    static final class Tv {
        final String name, host, pin, mac;
        Tv(String name, String host, String pin) {
            this(name, host, pin, "");
        }
        Tv(String name, String host, String pin, String mac) {
            // Raw here: encode/decode round-trip stays exact.
            // Sanitisation happens at every ingress that can
            // carry an attacker name (discovery, pairing,
            // save) and at display (label/displayName).
            this.name = name == null ? "" : name;
            this.host = host == null ? "" : host;
            this.pin = pin == null ? "" : pin;
            this.mac = RemoteWakeChunk.formatMac(mac);
        }
        /** Display name. Never the host: addresses are not shown
         *  in the UI, and a legacy record saved with the address
         *  as its name reads as a generic TV instead. */
        String label() {
            String clean = sanitizeName(name);
            if (clean.isEmpty() || clean.equals(host)
                    || LanMedia.isPrivateV4(clean)) {
                return "Android TV";
            }
            return clean;
        }
    }

    /** Post-wipe write block (A26): set by wipeAll under
     *  SECRET_LOCK, cleared on re-enable. In-process only —
     *  no in-flight work survives process death either. */
    private static volatile boolean writesBlocked;

    static void noteEnabled() { writesBlocked = false; }

    private RemoteStoreChunk() {}

    private static SharedPreferences prefs(Context ctx) {
        // Same file as Prefs (PrefsKeysChunk.NAME): excluded from
        // backup/device transfer in backup_rules.xml.
        return ctx.getApplicationContext()
                .getSharedPreferences(PrefsKeysChunk.NAME, Context.MODE_PRIVATE);
    }

    /** Every paired TV, in the order they were paired. */
    static List<Tv> list(Context ctx) {
        String stored = prefs(ctx).getString(KEY_TVS, null);
        if (stored == null || !SecretStore.isSealed(stored)) {
            return new ArrayList<>();
        }
        return decode(SecretStore.reveal(stored));
    }

    /**
     * Adds or replaces (by host) one paired TV.
     * @return false if the list could not be stored sealed —
     *         the caller must say so, never fall back to plain.
     */
    static boolean save(Context ctx, Tv tv) {
        return save(ctx, tv, RemoteIdentityChunk.generation());
    }

    /**
     * Generation-checked save (VAPT M1): a pairing/promotion
     * that started before a wipe cannot resurrect a saved TV
     * after it. Check and write hold the identity secret lock,
     * atomic against the wipe.
     */
    static boolean save(Context ctx, Tv tv, long gen) {
        if (tv == null || !validRecord(tv.host, tv.pin)) return false;
        synchronized (RemoteIdentityChunk.SECRET_LOCK) {
            if (writesBlocked
                    || gen != RemoteIdentityChunk.generation()) {
                return false;
            }
            return saveLocked(ctx, tv);
        }
    }

    private static boolean saveLocked(Context ctx, Tv tv) {
        // Never persist an unsanitised (mDNS-supplied) name.
        String clean = sanitizeName(tv.name);
        if (!clean.equals(tv.name)) {
            tv = new Tv(clean, tv.host, tv.pin, tv.mac);
        }
        List<Tv> all = list(ctx);
        // Identity is host OR pin (A30): the same TV at a new
        // address replaces its old row (keeping position),
        // and a different TV taking a saved address replaces
        // that row — never two rows for one TV, never a
        // duplicate host.
        int at = -1;
        String inheritedMac = "";
        for (int i = all.size() - 1; i >= 0; i--) {
            Tv old = all.get(i);
            boolean sameHost = old.host.equals(tv.host);
            boolean samePin = !tv.pin.isEmpty()
                    && old.pin.equalsIgnoreCase(tv.pin);
            if (sameHost || samePin) {
                // CX: MAC kept for same pin OR same host
                // re-pair (user-initiated save at the same
                // address); CQ fresh identity changed the
                // pin and dropped the learned MAC, killing
                // WoL. Learned MAC re-verifies on ready.
                if ((samePin || sameHost)
                        && inheritedMac.isEmpty()) {
                    inheritedMac = old.mac;
                }
                at = i;
                all.remove(i);
            }
        }
        Tv keep = tv.mac.isEmpty() && !inheritedMac.isEmpty()
                ? new Tv(tv.name, tv.host, tv.pin, inheritedMac)
                : tv;
        if (at >= 0) {
            all.add(Math.min(at, all.size()), keep);
        } else {
            if (all.size() >= MAX_TVS) return false;
            all.add(keep);
        }
        return write(ctx, all);
    }

    /**
     * Sets (or clears, with "") the Wake-on-LAN MAC for a saved
     * TV, preserving name + pin. @return false if the TV is not
     * saved, the MAC does not parse, or the sealed write fails.
     */
    static boolean setMac(Context ctx, String host, String mac) {
        if (host == null) return false;
        String canonical = mac == null || mac.trim().isEmpty()
                ? "" : RemoteWakeChunk.formatMac(mac);
        if (mac != null && !mac.trim().isEmpty() && canonical.isEmpty()) {
            return false;
        }
        synchronized (RemoteIdentityChunk.SECRET_LOCK) {
            if (writesBlocked) return false;
            List<Tv> all = list(ctx);
            for (int i = 0; i < all.size(); i++) {
                Tv tv = all.get(i);
                if (tv.host.equals(host)) {
                    all.set(i, new Tv(tv.name, tv.host, tv.pin, canonical));
                    return write(ctx, all);
                }
            }
            return false;
        }
    }

    /**
     * Removes one TV by host. Also forgets its identity pin.
     * @return true if the record is gone from disk (or was
     * never there); false if the write failed, so promotion
     * (VAPT L12) and forget can tell instead of assuming.
     */
    static boolean remove(Context ctx, String host) {
        if (host == null) return false;
        boolean ok = true;
        synchronized (RemoteIdentityChunk.SECRET_LOCK) {
            if (writesBlocked) return false;
            List<Tv> all = list(ctx);
            boolean changed = false;
            for (int i = all.size() - 1; i >= 0; i--) {
                if (all.get(i).host.equals(host)) {
                    all.remove(i);
                    changed = true;
                }
            }
            if (changed) {
                ok = write(ctx, all) || write(ctx, all);
            }
        }
        // Pin forgotten only once the record write landed
        // (A30): a failed remove keeps a working pairing.
        if (ok) RemoteIdentityChunk.forgetPin(ctx, host);
        return ok;
    }

    private static boolean write(Context ctx, List<Tv> all) {
        if (all.isEmpty()) {
            return prefs(ctx).edit().remove(KEY_TVS).commit();
        }
        String sealed = SecretStore.seal(encode(all));
        if (!SecretStore.isSealed(sealed)) return false;
        return prefs(ctx).edit().putString(KEY_TVS, sealed).commit();
    }

    /** Control style last picked in the device menu. */
    static int mode(Context ctx) {
        try {
            int m = prefs(ctx).getInt(KEY_MODE, MODE_DPAD);
            return m == MODE_SWIPE ? MODE_SWIPE : MODE_DPAD;
        } catch (Exception e) {
            return MODE_DPAD;
        }
    }

    static void setMode(Context ctx, int mode) {
        synchronized (RemoteIdentityChunk.SECRET_LOCK) {
            // A mode write racing toggle-off must not
            // resurrect a remote_ key after the wipe (A26).
            if (writesBlocked) return;
            prefs(ctx).edit().putInt(KEY_MODE,
                    mode == MODE_SWIPE ? MODE_SWIPE : MODE_DPAD)
                    .apply();
        }
    }

    /**
     * Toggle-off reset (Neel's rule): paired TVs, pins, identity
     * and control mode all go, in committed writes that survive
     * an immediate process kill. RemoteIdentityChunk.wipeAll()
     * sweeps every "remote_" key (identity, pins, this list,
     * mode); the explicit remove first keeps the reset correct
     * even if that sweep ever narrows. The caller closes any
     * live session and stops discovery first
     * (RemoteUiChunk.shutdownActive()).
     */
    /** @return true if every committed wipe reached disk. The
     *  generation bump inside the identity wipe blocks stale
     *  writers either way (VAPT L10). */
    static boolean wipeAll(Context ctx) {
        synchronized (RemoteIdentityChunk.SECRET_LOCK) {
            // Block first (A26): every store write either
            // landed before this or refuses after it.
            writesBlocked = true;
        }
        boolean first = prefs(ctx).edit()
                .remove(KEY_TVS).remove(KEY_MODE).commit()
                || prefs(ctx).edit()
                        .remove(KEY_TVS).remove(KEY_MODE).commit();
        boolean swept = RemoteIdentityChunk.wipeAll(ctx);
        return first && swept;
    }

    // ---- record format (pure, JVM-tested) ----------------------

    static String encode(List<Tv> tvs) {
        StringBuilder sb = new StringBuilder();
        for (Tv tv : tvs) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(esc(tv.name)).append('\t')
                    .append(esc(tv.host)).append('\t')
                    .append(esc(tv.pin)).append('\t')
                    .append(esc(tv.mac));
        }
        return sb.toString();
    }

    static List<Tv> decode(String raw) {
        List<Tv> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n", -1)) {
            if (line.isEmpty()) continue;
            String[] p = line.split("\t", -1);
            if (p.length < 2) continue;
            String host = unesc(p[1]);
            String pin = p.length > 2 ? unesc(p[2]) : "";
            // 4th field (MAC) is optional: pre-WoL records have
            // 3 fields. An unparseable MAC decodes as "" (the Tv
            // constructor canonicalises), never as a wake target.
            String mac = p.length > 3 ? unesc(p[3]) : "";
            if (!validRecord(host, pin)) continue;
            // Duplicate host/pin rows (tampered/legacy store):
            // first wins (A30).
            boolean dup = false;
            for (Tv kept : out) {
                if (kept.host.equals(host)
                        || kept.pin.equalsIgnoreCase(pin)) {
                    dup = true;
                    break;
                }
            }
            if (dup) continue;
            if (out.size() >= MAX_TVS) break;
            out.add(new Tv(sanitizeName(unesc(p[0])), host, pin, mac));
        }
        return out;
    }

    /** The record gate: private-LAN host + 32-byte pin. Pure
     *  apart from the host check, which is itself pure. */
    static boolean validRecord(String host, String pinHex) {
        if (!RemoteIdentityChunk.isPrivateHost(host)) return false;
        byte[] pin = RemoteIdentityChunk.fromHex(
                pinHex == null ? "" : pinHex);
        return pin != null && pin.length == 32;
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\")
                .replace("\t", "\\t")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }

    private static String unesc(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                sb.append(n == 't' ? '\t' : n == 'n' ? '\n'
                        : n == 'r' ? '\r' : n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
