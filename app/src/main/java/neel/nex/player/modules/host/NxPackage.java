package neel.nex.player.modules.host;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.math.BigInteger;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** .nx package format + verification (pure Java, unit-tested).
 *  A .nx is a zip with: manifest.json, classes.dex,
 *  publickey.der (author RSA key, X.509), signature.bin
 *  (SHA256withRSA over manifest+dex+icon+banner bytes), plus
 *  optional icon.png / banner.png module artwork. Packages
 *  without artwork keep the legacy manifest+dex signature so
 *  already-installed modules still verify; artwork present
 *  means the extended signature is required, so the header
 *  image a user sees is exactly what the author signed.
 *  Tampering with manifest or dex breaks the signature; the
 *  author fingerprint (SHA-256 of the public key) is pinned on
 *  first install so updates must come from the same author.
 *
 *  v1 signs the entries joined end to end, without names or
 *  lengths, so on its own it cannot stop bytes moving from one
 *  entry to the next. Every package is therefore also checked
 *  for shape (VAPT, Dec 2026): the manifest is one JSON object,
 *  the dex header's size and Adler-32 checksum match, and each
 *  PNG ends exactly at its IEND chunk (JPEG at EOI), which pins
 *  each entry's boundaries.
 *
 *  v2 (signature-v2.bin) signs a list of every entry's name,
 *  length and SHA-256, so names and boundaries are signed
 *  directly. A package carrying signature-v2.bin must verify
 *  under v2; a manifest declaring "signing": 2 refuses a
 *  package without it, so a v2 module cannot be downgraded by
 *  stripping that entry. */
public final class NxPackage {
    public static final int MAX_BYTES = 64 * 1024 * 1024;
    public static final int MAX_ICON_BYTES = 512 * 1024;
    public static final int MAX_BANNER_BYTES = 2 * 1024 * 1024;
    public static final int MAX_ASSET_BYTES = 4 * 1024 * 1024;
    public static final int MAX_ASSETS_TOTAL = 8 * 1024 * 1024;
    /** Decompressed total across every entry. The compressed file
     *  cap alone does not bound memory: a small zip can inflate
     *  each entry toward MAX_BYTES and OOM the host, so entries
     *  are capped while streaming (see entryCap) and in total. */
    static final int MAX_UNPACKED_BYTES = 32 * 1024 * 1024;
    static final int MAX_DEX_BYTES = 16 * 1024 * 1024;
    static final int MAX_MANIFEST_BYTES = 64 * 1024;
    static final int MAX_PERMISSIONS = 16;
    /** Every permission string this host understands. Unknown
     *  strings are refused, not displayed: a made-up permission
     *  can only mislead the consent screen (H6/B-06). Adding a
     *  contract capability means adding its name here. */
    public static final java.util.Set<String> KNOWN_PERMISSIONS =
            java.util.Collections.unmodifiableSet(new java.util.HashSet<>(
                    java.util.Arrays.asList(
                    "app-backup", "app-update", "biometric", "cast", "file-picker",
                    "folder-picker", "foreground-service", "home-actions",
                    "item-actions", "item-menu", "lan-media", "lan-server",
                    "listing", "media-info", "network-state",
                    "play-for-me", "player-controls", "player-events",
                    "private-storage", "profile-lock", "smb-login", "theme")));
    /** Permissions only an official-fingerprint module may use
     *  through HostBridge (H5): saved credentials and the app
     *  installer are never handed to a community module merely
     *  because it declared the string. Cast enabler is gated
     *  the same way in CastHostState. */
    public static final java.util.Set<String> SENSITIVE_PERMISSIONS =
            java.util.Collections.unmodifiableSet(new java.util.HashSet<>(
                    java.util.Arrays.asList("smb-login", "app-update", "cast",
                            "profile-lock", "app-backup")));
    /** RSA public key (X.509) / signature: kilobytes even at
     *  8192-bit; 16 KiB is generous headroom. */
    static final int MAX_KEY_OR_SIG_BYTES = 16 * 1024;
    /** 7 fixed entries + assets; bounds map overhead from a zip
     *  of many tiny asset entries. */
    static final int MAX_ENTRIES = 128;
    public static final String SIG_V1 = "signature.bin";
    public static final String SIG_V2 = "signature-v2.bin";
    /** First line of the v2 signed text. */
    static final String V2_HEADER = "NXSIG2\n";

    public static final class Manifest {
        public String id = "", name = "", version = "", author = "";
        public String entry = "", description = "";
        /** Optional "#RRGGBB" accent for card/avatar tint. */
        public String accent = "";
        public int versionCode = 0, contract = 0;
        /** Signature the author requires: 0 or 1 = v1 or v2, 2 = v2 only. */
        public int signing = 0;
        /** Oldest NexPlayer versionCode the module needs; 0 = any. */
        public int minHost = 0;
        public final List<String> permissions = new ArrayList<>();
        /** Switchable features, shown by the host as one switch each. */
        public final List<Feature> features = new ArrayList<>();
    }

    /** One entry of the manifest's "features" list. */
    public static final class Feature {
        public final String id, name;
        public final boolean enabledByDefault;
        public Feature(String id, String name, boolean enabledByDefault) {
            this.id = id; this.name = name; this.enabledByDefault = enabledByDefault;
        }
    }

    /** Refuses a module that declares a newer "minHost" than this app. */
    public static void checkHost(Manifest m, int hostVersionCode) throws IOException {
        if (m.minHost > hostVersionCode)
            throw new IOException("This module needs a newer NexPlayer (version code "
                    + m.minHost + " or later). Update NexPlayer, then install it again.");
    }

    static final int MAX_FEATURES = 16;

    public static final class Parsed {
        public Manifest manifest;
        public byte[] dex;
        public byte[] icon;   // optional PNG, validated
        public byte[] banner; // optional PNG, validated
        /** Optional signed assets/<name> entries (theme wallpaper
         *  etc.), keyed by bare name, sorted for verification. */
        public final Map<String, byte[]> assets = new TreeMap<>();
        public String fingerprint; // author key SHA-256 hex
        public boolean v2; // verified under signature v2
    }

    private NxPackage() {}

    public static Parsed parseAndVerify(byte[] nxBytes) throws Exception {
        if (nxBytes == null || nxBytes.length == 0 || nxBytes.length > MAX_BYTES)
            throw new IOException("Module file is empty or too large");
        byte[] manifestBytes = null, dex = null, pub = null, sig = null, sig2 = null;
        Map<String, byte[]> signedEntries = new TreeMap<>();
        byte[] icon = null, banner = null;
        Map<String, byte[]> assets = new TreeMap<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int assetsTotal = 0;
        int unpackedTotal = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(nxBytes))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String n = e.getName();
                if (seen.size() >= MAX_ENTRIES)
                    throw new IOException("Module has too many entries");
                if (!seen.add(n))
                    throw new IOException("Duplicate entry in module: " + n);
                // Cap decided before decompressing: an unexpected or
                // oversize entry is refused while streaming, never
                // inflated in full first (zip-bomb OOM).
                int cap = entryCap(n, assetsTotal);
                if (cap < 0)
                    throw new IOException("Unexpected entry in module: " + n);
                cap = Math.min(cap, MAX_UNPACKED_BYTES - unpackedTotal);
                byte[] data = readAll(zip, cap, n, e.getSize());
                unpackedTotal += data.length;
                if (!n.equals(SIG_V1) && !n.equals(SIG_V2)) signedEntries.put(n, data);
                if (n.startsWith("assets/")) {
                    String bare = n.substring("assets/".length());
                    if (data.length == 0)
                        throw new IOException("Module asset is too large: " + n);
                    assetsTotal += data.length;
                    assets.put(bare, data);
                    continue;
                }
                switch (n) {
                    case "manifest.json": manifestBytes = data; break;
                    case "classes.dex": dex = data; break;
                    case "publickey.der": pub = data; break;
                    case SIG_V1: sig = data; break;
                    case SIG_V2: sig2 = data; break;
                    case "icon.png": icon = data; break;
                    case "banner.png": banner = data; break;
                    default: throw new IOException("Unexpected entry in module: " + n);
                }
            }
        }
        if (manifestBytes == null) throw new IOException("Module has no manifest.json");
        if (dex == null || dex.length < 112) throw new IOException("Module has no classes.dex");
        if (pub == null) throw new IOException("Module has no author public key");
        if (sig == null && sig2 == null) throw new IOException("Module is not signed");

        checkManifestShape(manifestBytes);
        checkDexShape(dex);
        if (icon != null) validatePng(icon, MAX_ICON_BYTES, 1024, 1024, "icon.png");
        if (banner != null) validatePng(banner, MAX_BANNER_BYTES, 2048, 1024, "banner.png");
        for (Map.Entry<String, byte[]> a : assets.entrySet())
            checkAssetShape(a.getValue(), "assets/" + a.getKey());

        PublicKey key = KeyFactory.getInstance("RSA")
                .generatePublic(new X509EncodedKeySpec(pub));
        checkKeyStrength(key);
        boolean ok = sig2 != null
                ? verifyV2(key, sig2, signedEntries)
                : verify(key, sig, manifestBytes, dex, icon, banner, assets);
        if (!ok)
            throw new IOException("Module signature does not match — file was tampered with");

        Parsed p = new Parsed();
        p.manifest = parseManifest(new String(manifestBytes, StandardCharsets.UTF_8));
        validateManifest(p.manifest);
        if (p.manifest.signing >= 2 && sig2 == null)
            throw new IOException("Module requires signature v2 but has none — file was tampered with");
        p.dex = dex;
        p.icon = icon;
        p.banner = banner;
        p.assets.putAll(assets);
        p.v2 = sig2 != null;
        p.fingerprint = hex(MessageDigest.getInstance("SHA-256").digest(pub));
        return p;
    }

    private static boolean verify(PublicKey key, byte[] sig, byte[] manifest,
            byte[] dex, byte[] icon, byte[] banner,
            Map<String, byte[]> assets) throws Exception {
        Signature v = Signature.getInstance("SHA256withRSA");
        v.initVerify(key);
        v.update(manifest);
        v.update(dex);
        if (icon != null) v.update(icon);
        if (banner != null) v.update(banner);
        // Assets sign in sorted bare-name order (TreeMap), so a
        // theme wallpaper a user sees is author-signed too.
        for (byte[] asset : assets.values()) v.update(asset);
        try { return v.verify(sig); }
        catch (java.security.SignatureException e) { return false; }
    }

    /** v2 signed text: "NXSIG2\n", then one line per entry
     *  (signature files excluded), sorted by full entry name:
     *  "name length sha256hex\n". Entry names are fixed or match
     *  [a-z0-9._-], so they hold no spaces or newlines. */
    public static byte[] v2SignedText(Map<String, byte[]> entries) throws Exception {
        StringBuilder sb = new StringBuilder(V2_HEADER);
        for (Map.Entry<String, byte[]> e : new TreeMap<>(entries).entrySet()) {
            sb.append(e.getKey()).append(' ').append(e.getValue().length).append(' ')
              .append(hex(MessageDigest.getInstance("SHA-256").digest(e.getValue())))
              .append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static boolean verifyV2(PublicKey key, byte[] sig,
            Map<String, byte[]> entries) throws Exception {
        Signature v = Signature.getInstance("SHA256withRSA");
        v.initVerify(key);
        v.update(v2SignedText(entries));
        try { return v.verify(sig); }
        catch (java.security.SignatureException e) { return false; }
    }

    /** M16: a factorable author key voids fingerprint pinning
     *  (anyone can then sign "updates"). Floor: 2048-bit modulus,
     *  public exponent at least 65537 (e=1/3 keys refused). */
    static void checkKeyStrength(PublicKey key) throws IOException {
        if (!(key instanceof RSAPublicKey))
            throw new IOException("Module author key is not RSA");
        RSAPublicKey rsa = (RSAPublicKey) key;
        if (rsa.getModulus().bitLength() < 2048)
            throw new IOException("Module author key is too weak (under 2048-bit RSA)");
        if (rsa.getModulus().bitLength() > 8192
                || rsa.getPublicExponent().bitLength() > 32)
            throw new IOException("Module author key is implausibly large");
        if (rsa.getPublicExponent().compareTo(BigInteger.valueOf(65537)) < 0)
            throw new IOException("Module author key exponent is too small");
    }

    /** Characters that can spoof the consent screen: C0/C1
     *  controls, DEL, bidi overrides/isolates, zero-width and
     *  line/paragraph separators (H6/C1). */
    static boolean spoofChar(char c, boolean allowNewline) {
        if (c == '\n') return !allowNewline;
        return c < 0x20 || (c >= 0x7F && c <= 0x9F)
                || (c >= 0x202A && c <= 0x202E)
                || (c >= 0x2066 && c <= 0x2069)
                || c == 0x200B || c == 0x200C || c == 0x200D
                || c == 0x200E || c == 0x200F || c == 0x061C
                || c == 0xFEFF || c == 0x2028 || c == 0x2029;
    }

    private static void checkText(String field, String v, int max,
            boolean allowNewline) throws IOException {
        if (v.length() > max)
            throw new IOException("Module " + field + " is too long");
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (Character.isHighSurrogate(c)
                    && (i + 1 >= v.length()
                            || !Character.isLowSurrogate(v.charAt(i + 1)))
                    || Character.isLowSurrogate(c)
                            && (i == 0 || !Character.isHighSurrogate(v.charAt(i - 1))))
                throw new IOException("Module " + field + " is malformed text");
            if (spoofChar(c, allowNewline))
                throw new IOException("Module " + field
                        + " contains control or direction characters");
        }
    }

    /** Display-side belt and braces for text that did not come
     *  through validateManifest (e.g. an already-installed
     *  module's name in an update diff): strip spoof chars. */
    public static String sanitizeForDisplay(String v, int max) {
        if (v == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < v.length() && out.length() < max; i++) {
            char c = v.charAt(i);
            out.append(spoofChar(c, false) ? ' ' : c);
        }
        return out.toString().trim();
    }

    /** One JSON object, nothing before or after it. */
    static void checkManifestShape(byte[] manifest) throws IOException {
        String t = new String(manifest, StandardCharsets.UTF_8).trim();
        if (!t.startsWith("{") || !t.endsWith("}"))
            throw new IOException("Module manifest.json is malformed");
    }

    /** Dex header: magic, file_size equal to the entry length, and
     *  the Adler-32 checksum of everything after the checksum. */
    static void checkDexShape(byte[] dex) throws IOException {
        if (dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x' || dex[3] != '\n' || dex[7] != 0)
            throw new IOException("Module classes.dex is not a dex file");
        if (le32(dex, 32) != dex.length)
            throw new IOException("Module classes.dex size does not match its header");
        java.util.zip.Adler32 a = new java.util.zip.Adler32();
        a.update(dex, 12, dex.length - 12);
        if ((int) a.getValue() != le32(dex, 8))
            throw new IOException("Module classes.dex checksum does not match");
    }

    /** D2: generic asset images are decoded by the host for
     *  slot icons; a tiny, highly compressible file with huge
     *  dimensions must not OOM the UI thread on every launch.
     *  Official assets are at most 1024x512. */
    static final int MAX_ASSET_DIM = 2048;
    static final long MAX_ASSET_PIXELS = 4L * 1024 * 1024;

    /** Assets: a PNG must end at IEND, a JPEG at EOI. Other types
     *  have no reliable end marker and rely on the signature.
     *  Recognised images also get a dimension cap. */
    static void checkAssetShape(byte[] b, String name) throws IOException {
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            checkPngChunks(b, name);
        } else if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            if (b.length < 4 || (b[2] & 0xFF) != 0xFF || (b[b.length - 2] & 0xFF) != 0xFF
                    || (b[b.length - 1] & 0xFF) != 0xD9)
                throw new IOException("Module " + name + " is not a complete JPEG");
        }
        int[] dim = imageDimensions(b);
        if (dim != null && (dim[0] <= 0 || dim[1] <= 0
                || dim[0] > MAX_ASSET_DIM || dim[1] > MAX_ASSET_DIM
                || (long) dim[0] * dim[1] > MAX_ASSET_PIXELS))
            throw new IOException("Module " + name + " dimensions "
                    + dim[0] + "x" + dim[1] + " are too large");
    }

    /** Header dimensions for PNG/JPEG/GIF/WebP, or null when the
     *  bytes are not a recognised image (or its header is too
     *  truncated to read — decode then fails safely at use). */
    static int[] imageDimensions(byte[] b) {
        if (b == null) return null;
        // PNG IHDR
        if (b.length >= 24 && (b[0] & 0xFF) == 0x89 && b[1] == 'P'
                && b[12] == 'I' && b[13] == 'H' && b[14] == 'D'
                && b[15] == 'R')
            return new int[]{be32(b, 16), be32(b, 20)};
        // GIF logical screen size
        if (b.length >= 10 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F')
            return new int[]{le16(b, 6), le16(b, 8)};
        // WebP: VP8X canvas, VP8L packed, VP8 frame header
        if (b.length >= 30 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F'
                && b[3] == 'F' && b[8] == 'W' && b[9] == 'E'
                && b[10] == 'B' && b[11] == 'P') {
            if (b[12] == 'V' && b[13] == 'P' && b[14] == '8'
                    && b[15] == 'X')
                return new int[]{le24(b, 24) + 1, le24(b, 27) + 1};
            if (b[12] == 'V' && b[13] == 'P' && b[14] == '8'
                    && b[15] == 'L' && (b[20] & 0xFF) == 0x2F) {
                int bits = le32(b, 21);
                return new int[]{(bits & 0x3FFF) + 1,
                        ((bits >> 14) & 0x3FFF) + 1};
            }
            if (b[12] == 'V' && b[13] == 'P' && b[14] == '8'
                    && b[15] == ' '
                    && (b[23] & 0xFF) == 0x9D && (b[24] & 0xFF) == 0x01
                    && (b[25] & 0xFF) == 0x2A)
                return new int[]{le16(b, 26) & 0x3FFF,
                        le16(b, 28) & 0x3FFF};
            return null;
        }
        // JPEG: walk segments to a Start-Of-Frame
        if (b.length >= 4 && (b[0] & 0xFF) == 0xFF
                && (b[1] & 0xFF) == 0xD8) {
            int p = 2;
            while (p + 4 <= b.length) {
                if ((b[p] & 0xFF) != 0xFF) return null;
                int marker = b[p + 1] & 0xFF;
                if (marker == 0xD9 || marker == 0xDA) return null;
                int len = ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
                if (len < 2 || p + 2 + len > b.length) return null;
                boolean sof = marker >= 0xC0 && marker <= 0xCF
                        && marker != 0xC4 && marker != 0xC8
                        && marker != 0xCC;
                if (sof && len >= 7) {
                    int h = ((b[p + 5] & 0xFF) << 8) | (b[p + 6] & 0xFF);
                    int w = ((b[p + 7] & 0xFF) << 8) | (b[p + 8] & 0xFF);
                    return new int[]{w, h};
                }
                p += 2 + len;
            }
        }
        return null;
    }

    private static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }
    private static int le24(byte[] b, int off) {
        return le16(b, off) | ((b[off + 2] & 0xFF) << 16);
    }

    /** Walks the chunks after the PNG signature; IEND must end
     *  exactly at the last byte, so no data hides after the image
     *  and two images cannot share one entry. */
    static void checkPngChunks(byte[] png, String name) throws IOException {
        long p = 8;
        while (p + 12 <= png.length) {
            long len = be32(png, (int) p) & 0xFFFFFFFFL;
            boolean iend = png[(int) p + 4] == 'I' && png[(int) p + 5] == 'E'
                    && png[(int) p + 6] == 'N' && png[(int) p + 7] == 'D';
            p += 12 + len;
            if (iend) {
                if (p != png.length)
                    throw new IOException("Module " + name + " has data after the image end");
                return;
            }
        }
        throw new IOException("Module " + name + " is truncated (no IEND)");
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    /** PNG artwork guard: magic, IHDR dimensions, byte cap.
     *  Fails closed — a module cannot smuggle a huge or non-PNG
     *  image into the Modules page. */
    static void validatePng(byte[] png, int maxBytes, int maxW, int maxH,
            String name) throws IOException {
        if (png.length > maxBytes)
            throw new IOException("Module " + name + " is too large");
        int[] magic = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        if (png.length < 24) throw new IOException("Module " + name + " is not a PNG");
        for (int i = 0; i < magic.length; i++)
            if ((png[i] & 0xFF) != magic[i])
                throw new IOException("Module " + name + " is not a PNG");
        if (png[12] != 'I' || png[13] != 'H' || png[14] != 'D' || png[15] != 'R')
            throw new IOException("Module " + name + " has no IHDR");
        int w = be32(png, 16), h = be32(png, 20);
        if (w <= 0 || h <= 0 || w > maxW || h > maxH)
            throw new IOException("Module " + name + " dimensions " + w + "x" + h
                    + " exceed " + maxW + "x" + maxH);
        checkPngChunks(png, name);
    }

    private static int be32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    public static void checkContract(Manifest m) throws IOException {
        if (m.contract != ModuleHost.CONTRACT_VERSION)
            throw new IOException("Module needs contract v" + m.contract
                    + ", this NexPlayer speaks v" + ModuleHost.CONTRACT_VERSION);
    }

    static void validateManifest(Manifest m) throws IOException {
        if (!m.id.matches("[a-z0-9][a-z0-9._-]{1,63}"))
            throw new IOException("Module id is invalid: " + m.id);
        if (m.name.trim().isEmpty() || m.version.trim().isEmpty()
                || m.author.trim().isEmpty())
            throw new IOException("Module manifest is incomplete");
        // H6/C1: consent-screen fields are capped and cannot
        // carry newlines/control/bidi text that fakes a verdict.
        checkText("name", m.name, 64, false);
        checkText("author", m.author, 64, false);
        checkText("version", m.version, 32, false);
        checkText("description", m.description, 512, true);
        if (m.entry.length() > 128
                || !m.entry.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
            throw new IOException("Module entry class is invalid: " + m.entry);
        if (!m.accent.isEmpty() && !m.accent.matches("#[0-9A-Fa-f]{6}"))
            throw new IOException("Module accent colour is invalid: " + m.accent);
        if (m.versionCode < 1)
            throw new IOException("Module versionCode must be at least 1");
        if (m.contract < 1 || m.minHost < 0 || m.signing < 0 || m.signing > 2)
            throw new IOException("Module manifest numbers are invalid");
        if (m.permissions.size() > MAX_PERMISSIONS)
            throw new IOException("Module declares too many permissions");
        java.util.Set<String> perms = new java.util.HashSet<>();
        for (String perm : m.permissions) {
            if (!KNOWN_PERMISSIONS.contains(perm))
                throw new IOException("Module declares an unknown permission: "
                        + sanitizeForDisplay(perm, 32));
            if (!perms.add(perm))
                throw new IOException("Module permission is repeated: " + perm);
        }
        if (m.features.size() > MAX_FEATURES)
            throw new IOException("Module declares more than " + MAX_FEATURES + " features");
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Feature f : m.features) {
            if (!f.id.matches("[a-z0-9][a-z0-9_-]{0,31}"))
                throw new IOException("Module feature id is invalid: " + f.id);
            if (f.name.trim().isEmpty())
                throw new IOException("Module feature needs a name: " + f.id);
            checkText("feature name", f.name, 64, false);
            if (!ids.add(f.id))
                throw new IOException("Module feature id is repeated: " + f.id);
        }
    }

    // M15: a real JSON parser for the manifest. The old
    // first-occurrence regex reader disagreed with standard
    // JSON (keys inside strings counted, duplicate keys were
    // first-wins, permissions ended at the first ']'), so a
    // reviewer reading the manifest with normal tooling could
    // see a different module than the host installed. This
    // parser is strict JSON: duplicate keys refused at every
    // level, no raw control chars in strings, no trailing
    // content, nesting and node counts capped. Pure Java so it
    // stays unit-testable without org.json.
    static Manifest parseManifest(String json) throws IOException {
        Object root = new Json(json).parse();
        if (!(root instanceof Map))
            throw new IOException("Module manifest.json is malformed");
        @SuppressWarnings("unchecked")
        Map<String, Object> o = (Map<String, Object>) root;
        Manifest m = new Manifest();
        m.id = strField(o, "id"); m.name = strField(o, "name");
        m.version = strField(o, "version"); m.author = strField(o, "author");
        m.entry = strField(o, "entry");
        m.description = strField(o, "description");
        m.accent = strField(o, "accent");
        m.versionCode = intField(o, "versionCode");
        m.contract = intField(o, "contract");
        m.minHost = intField(o, "minHost");
        m.signing = intField(o, "signing");
        Object perms = o.get("permissions");
        if (perms != null) {
            if (!(perms instanceof List))
                throw new IOException("Module permissions must be a list");
            for (Object v : (List<?>) perms) {
                if (!(v instanceof String))
                    throw new IOException("Module permission is not text");
                m.permissions.add((String) v);
            }
        }
        Object feats = o.get("features");
        if (feats != null) {
            if (!(feats instanceof List))
                throw new IOException("Module features must be a list");
            for (Object v : (List<?>) feats) {
                if (!(v instanceof Map))
                    throw new IOException("Module feature is not an object");
                @SuppressWarnings("unchecked")
                Map<String, Object> f = (Map<String, Object>) v;
                for (String k : f.keySet())
                    if (!k.equals("id") && !k.equals("name")
                            && !k.equals("default"))
                        throw new IOException("Module feature has an unknown field: " + k);
                Object dflt = f.get("default");
                if (dflt != null && !(dflt instanceof Boolean))
                    throw new IOException("Module feature default must be true or false");
                m.features.add(new Feature(strField(f, "id"),
                        strField(f, "name"),
                        dflt == null || (Boolean) dflt));
            }
        }
        return m;
    }

    private static String strField(Map<String, Object> o, String key)
            throws IOException {
        Object v = o.get(key);
        if (v == null) return "";
        if (!(v instanceof String))
            throw new IOException("Module manifest field " + key + " must be text");
        return (String) v;
    }

    private static int intField(Map<String, Object> o, String key)
            throws IOException {
        Object v = o.get(key);
        if (v == null) return 0;
        if (!(v instanceof Long))
            throw new IOException("Module manifest field " + key
                    + " must be a whole number");
        long n = (Long) v;
        if (n < Integer.MIN_VALUE || n > Integer.MAX_VALUE)
            throw new IOException("Module manifest field " + key + " is too large");
        return (int) n;
    }

    /** Strict JSON (RFC 8259) reader: objects keep insertion
     *  order and refuse duplicate keys; numbers without a
     *  fraction/exponent become Long, others Double. */
    private static final class Json {
        private final String s;
        private int i, nodes;
        Json(String s) { this.s = s; }
        Object parse() throws IOException {
            Object v = value(0);
            ws();
            if (i != s.length()) throw bad();
            return v;
        }
        private IOException bad() {
            return new IOException("Module manifest.json is malformed");
        }
        private void ws() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++;
                else break;
            }
        }
        private Object value(int depth) throws IOException {
            if (depth > 16 || ++nodes > 512) throw bad();
            ws();
            if (i >= s.length()) throw bad();
            char c = s.charAt(i);
            if (c == '{') return object(depth);
            if (c == '[') return array(depth);
            if (c == '"') return string();
            if (c == 't') { literal("true"); return Boolean.TRUE; }
            if (c == 'f') { literal("false"); return Boolean.FALSE; }
            if (c == 'n') { literal("null"); return null; }
            return number();
        }
        private void literal(String lit) throws IOException {
            if (!s.startsWith(lit, i)) throw bad();
            i += lit.length();
        }
        private Map<String, Object> object(int depth) throws IOException {
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            i++; ws();
            if (i < s.length() && s.charAt(i) == '}') { i++; return out; }
            while (true) {
                ws();
                if (i >= s.length() || s.charAt(i) != '"') throw bad();
                String key = string();
                if (out.containsKey(key))
                    throw new IOException(
                            "Module manifest repeats a field: " + key);
                ws();
                if (i >= s.length() || s.charAt(i) != ':') throw bad();
                i++;
                out.put(key, value(depth + 1));
                ws();
                if (i >= s.length()) throw bad();
                char c = s.charAt(i++);
                if (c == '}') return out;
                if (c != ',') throw bad();
            }
        }
        private List<Object> array(int depth) throws IOException {
            List<Object> out = new ArrayList<>();
            i++; ws();
            if (i < s.length() && s.charAt(i) == ']') { i++; return out; }
            while (true) {
                out.add(value(depth + 1));
                ws();
                if (i >= s.length()) throw bad();
                char c = s.charAt(i++);
                if (c == ']') return out;
                if (c != ',') throw bad();
            }
        }
        private String string() throws IOException {
            StringBuilder out = new StringBuilder();
            i++; // opening quote
            while (true) {
                if (i >= s.length()) throw bad();
                char c = s.charAt(i++);
                if (c == '"') return out.toString();
                if (c < 0x20) throw bad(); // raw control: not JSON
                if (c != '\\') { out.append(c); continue; }
                if (i >= s.length()) throw bad();
                char e = s.charAt(i++);
                switch (e) {
                    case '"': out.append('"'); break;
                    case '\\': out.append('\\'); break;
                    case '/': out.append('/'); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u': out.append((char) hex4()); break;
                    default: throw bad();
                }
            }
        }
        private int hex4() throws IOException {
            if (i + 4 > s.length()) throw bad();
            int v = 0;
            for (int k = 0; k < 4; k++) {
                int d = Character.digit(s.charAt(i++), 16);
                if (d < 0) throw bad();
                v = (v << 4) | d;
            }
            return v;
        }
        private Object number() throws IOException {
            int start = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            if (i >= s.length()) throw bad();
            if (s.charAt(i) == '0') i++;
            else if (s.charAt(i) >= '1' && s.charAt(i) <= '9') {
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            } else throw bad();
            boolean real = false;
            if (i < s.length() && s.charAt(i) == '.') {
                real = true; i++;
                if (i >= s.length() || !Character.isDigit(s.charAt(i)))
                    throw bad();
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            }
            if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                real = true; i++;
                if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                if (i >= s.length() || !Character.isDigit(s.charAt(i)))
                    throw bad();
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            }
            String tok = s.substring(start, i);
            try {
                return real ? (Object) Double.valueOf(tok)
                        : (Object) Long.valueOf(tok);
            } catch (NumberFormatException e) {
                throw bad();
            }
        }
    }

    /** Decompressed cap for one entry, or -1 for an entry a .nx
     *  may not carry at all. Assets also share the assets-total
     *  budget, so the cap shrinks as assets accumulate. */
    static int entryCap(String name, int assetsTotalSoFar) {
        if (name == null) return -1;
        if (name.startsWith("assets/")) {
            String bare = name.substring("assets/".length());
            if (!bare.matches("[a-z0-9][a-z0-9._-]{0,63}")) return -1;
            return Math.min(MAX_ASSET_BYTES,
                    Math.max(0, MAX_ASSETS_TOTAL - assetsTotalSoFar));
        }
        switch (name) {
            case "manifest.json": return MAX_MANIFEST_BYTES;
            case "classes.dex": return MAX_DEX_BYTES;
            case "publickey.der":
            case SIG_V1:
            case SIG_V2: return MAX_KEY_OR_SIG_BYTES;
            case "icon.png": return MAX_ICON_BYTES;
            case "banner.png": return MAX_BANNER_BYTES;
            default: return -1;
        }
    }

    /** Reads one entry, refusing as soon as it passes {@code cap}
     *  decompressed bytes instead of inflating it whole. The
     *  declared size only pre-sizes the buffer (bounded by the
     *  cap); a lying header still hits the streaming cap. */
    private static byte[] readAll(InputStream in, int cap, String name,
            long declaredSize) throws IOException {
        int hint = declaredSize > 0
                ? (int) Math.min(declaredSize, (long) cap) : 8192;
        ByteArrayOutputStream out = new ByteArrayOutputStream(hint);
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (out.size() + n > cap)
                throw new IOException("Module entry too large: " + name);
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
