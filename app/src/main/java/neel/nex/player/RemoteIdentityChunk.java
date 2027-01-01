package neel.nex.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.interfaces.RSAPublicKey;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * TV Remote protocol logic (Android TV Remote v2), chunk 2 of 5:
 * this phone's identity towards the TV — a self-signed RSA-2048
 * certificate the TV remembers after pairing — plus the pinned
 * TLS connect both pairing (6467) and commands (6466) ride on,
 * per-TV certificate pins, and the toggle-off wipe.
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
 * NexPlayer hardening vs the source (which kept a plaintext PKCS#8
 * key file): the private key, certificate and every TV pin are
 * stored ONLY as SecretStore-sealed strings (AES-256-GCM, key in
 * the Android Keystore) inside the existing backup-excluded
 * "nexplayer" prefs file. If sealing fails, storing is REFUSED —
 * there is no plaintext fallback. A stored value that is not
 * sealed is treated as absent/corrupt and never used. Every
 * connect is gated to a private-LAN IPv4 literal via
 * LanMedia.isPrivateV4; hostnames and public addresses never
 * reach a socket. Key material is never logged.
 *
 * Unique per-phone identity (E): every phone used to present
 * the identical pairing client name and certificate CN
 * "NexPlayer", so a TV whose pairing store replaces by name
 * evicted the previously paired phone when a second phone
 * paired. The client name and the CN are now one and the same
 * unique value, "NexPlayer <model> <random suffix>", with the
 * suffix generated once and persisted sealed. A legacy generic
 * identity is NOT rotated on a session connect (that would
 * break a working pairing with no code in hand): it stays
 * active until the user pairs, when a staged unique identity
 * is presented and committed only after pairing + probe
 * succeed. A failed or cancelled pairing therefore leaves the
 * old identity, every saved TV and every pin untouched; the
 * one unavoidable cost is one re-pair per already-paired TV
 * after the first successful unique pairing, with its saved
 * record and pin kept throughout.
 */
final class RemoteIdentityChunk {

    // All remote secrets live under this prefix in the main prefs
    // file so the toggle-off wipe is one sweep.
    private static final String KEY_IDENTITY = "remote_identity_v1";
    // Unique client name (E), sealed like every remote secret
    // and under the same "remote_" prefix, so the toggle-off
    // wipe sweeps it and the next enable mints a fresh suffix.
    // The prefs file is backup-excluded, so the suffix can
    // never clone onto another phone via backup/restore.
    private static final String KEY_CLIENT_NAME =
            "remote_client_name_v1";
    static final String LEGACY_CLIENT_NAME = "NexPlayer";
    private static final String CLIENT_NAME_PREFIX = "NexPlayer ";
    /** Hard bound for client name == cert CN (existing cert
     *  cap; also under the X.520 CN limit of 64). The suffix
     *  is never truncated to fit: the model is. */
    static final int MAX_CLIENT_NAME_CHARS = 48;
    /** 8 lowercase hex chars = 32 random bits: same-model
     *  phones collide with negligible probability, and the
     *  name stays short enough to read on the TV. */
    static final int CLIENT_SUFFIX_CHARS = 8;
    private static final String KEY_PIN_PREFIX = "remote_pin_";
    private static final String KEY_PREFIX = "remote_";

    /**
     * Secret generation (VAPT M1/L10): bumped by every wipeAll()
     * BEFORE the sweep, under SECRET_LOCK. Work that started
     * before a toggle-off captures the generation and must pass
     * it to every secret write (loadOrCreate / savePin / store
     * save); a write whose generation is stale is refused, so a
     * wedged handshake finishing after the wipe can never
     * resurrect the identity, a pin or a saved TV. All secret
     * writes and the wipe itself hold SECRET_LOCK, so the check
     * and the commit are atomic against the wipe.
     */
    static final Object SECRET_LOCK = new Object();
    private static final AtomicLong SECRET_GENERATION = new AtomicLong();

    static long generation() {
        return SECRET_GENERATION.get();
    }

    /** Throws if a wipe happened since {@code gen} was captured. */
    static void checkGeneration(long gen) throws IOException {
        if (gen != SECRET_GENERATION.get()) {
            throw new IOException("the remote was reset");
        }
    }

    /**
     * Cancellable connect handle (VAPT M1): the caller keeps the
     * handle from before the socket exists, so close/cancel/
     * shutdown can abort a connect or TLS handshake that is
     * still in flight instead of waiting for it to return.
     * Cancelling closes the raw socket, which unblocks the
     * connecting thread immediately.
     */
    static final class ConnectHandle {
        private volatile Socket socket;
        private volatile boolean cancelled;
        private volatile boolean deadlineArmed;
        private final AtomicBoolean asyncCloseScheduled =
                new AtomicBoolean(false);

        void attach(Socket s) throws IOException {
            socket = s;
            if (cancelled) {
                closeQuietly(s);
                throw new IOException("connection cancelled");
            }
        }

        /** Synchronous cancel: background threads only. Closing
         *  an SSLSocket writes the TLS close_notify, so calling
         *  this on the main thread crashes with
         *  NetworkOnMainThreadException (7.5.0 onStop crash). */
        void cancel() {
            cancelled = true;
            Socket s = socket;
            if (s != null) closeQuietly(s);
        }

        /** Main-thread-safe cancel: the cancelled flag flips
         *  synchronously (attach()/connect checks see it at
         *  once, so nothing resurrects), but the actual socket
         *  close — TLS close_notify write included — runs on
         *  the BG close thread, never DEADLINES (a slow close
         *  there delayed every watchdog/deadline behind it).
         *  Deduped twice over: repeated cancels schedule at
         *  most one close here, and closeAsync dedupes by
         *  socket against the session's own close paths. If
         *  no socket is attached yet, attach() sees the flag
         *  and closes on the connecting (background) thread. */
        void cancelAsync() {
            cancelled = true;
            final Socket s = socket;
            if (s != null
                    && asyncCloseScheduled.compareAndSet(false, true)) {
                closeAsync(s);
            }
        }

        boolean isCancelled() {
            return cancelled;
        }

        /** Deadline watchdog entry point: a deadline that fires
         *  in the same instant the guarded phase completes must
         *  not kill the now-live socket, so completion disarms
         *  first and a late expire() is a no-op. Explicit
         *  cancel() (user close) always works. */
        void expire() {
            // BG: expire runs ON the DEADLINES thread; the
            // socket close itself must not block it.
            if (deadlineArmed) cancelAsync();
        }

        void disarmDeadline() {
            deadlineArmed = false;
        }

        /** The live socket, for deadline watchdogs that must
         *  close it out from under a blocked read/write. */
        Socket socket() {
            return socket;
        }
    }

    /** Pin mismatch is its own type so the caller can stop the
     *  reconnect loop and ask for re-pairing (VAPT L9) instead
     *  of retrying a TV that will never match again. */
    static final class PinMismatchException extends CertificateException {
        PinMismatchException(String message) { super(message); }
    }

    /** TV cert is not RSA (e.g. EC): pairing proof needs RSA
     *  moduli, so this TV can never pair — say so distinctly
     *  instead of a generic failure (A31). */
    static final class NonRsaCertException extends CertificateException {
        NonRsaCertException(String message) { super(message); }
    }

    /** TV cert outside its validity window: almost always a
     *  wrong clock on phone or TV, not a pairing-code problem
     *  (A31). Distinct type so the UI can say "check clocks". */
    static final class CertValidityException extends CertificateException {
        CertValidityException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    // One daemon scheduler enforcing overall handshake/message
    // deadlines: closing the socket at the deadline is the only
    // bound a byte-trickling peer cannot stretch (per-read
    // SoTimeout resets on every byte).
    private static final ScheduledExecutorService DEADLINES =
            Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "nexplayer-tv-remote-deadline");
                    t.setDaemon(true);
                    return t;
                }
            });

    // BG/BL: socket closes get their OWN bounded pool, off
    // DEADLINES, deduped by socket. BL: single thread let
    // one wedged close (TV just turned off) block cancels
    // and every later close; 4 threads + short socket
    // timeout bound it, and connects no longer drain-wait
    // globally (300ms same-controller grace only).
    private static final ExecutorService CLOSES =
            Executors.newFixedThreadPool(4, new ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "nexplayer-tv-remote-close");
                    t.setDaemon(true);
                    return t;
                }
            });
    /** Sockets with a close queued/running -> completion
     *  callbacks. Weak keys: a closed socket nobody holds
     *  must not leak through this map. Guarded by itself. */
    private static final Map<Socket, List<Runnable>>
            CLOSE_WAITERS = new WeakHashMap<>();
    private static int pendingCloses; // guarded by CLOSE_WAITERS

    /** Closes the handle's socket after {@code delayMs} unless
     *  the returned future is cancelled first. */
    static ScheduledFuture<?> closeAtDeadline(
            final ConnectHandle handle, long delayMs) {
        handle.deadlineArmed = true;
        return DEADLINES.schedule(new Runnable() {
            @Override public void run() { handle.expire(); }
        }, Math.max(1L, delayMs), TimeUnit.MILLISECONDS);
    }

    /** Runs {@code r} after {@code delayMs} on the deadline
     *  thread (write watchdog / forced close grace). */
    static ScheduledFuture<?> schedule(Runnable r, long delayMs) {
        return DEADLINES.schedule(r, Math.max(1L, delayMs),
                TimeUnit.MILLISECONDS);
    }

    /** Repeating watchdog tick on the deadline thread. */
    static ScheduledFuture<?> scheduleRepeating(Runnable r, long periodMs) {
        return DEADLINES.scheduleAtFixedRate(r, periodMs, periodMs,
                TimeUnit.MILLISECONDS);
    }

    // In-process identity cache (7.5.3): pairing and every
    // session in this process must present the SAME cert.
    // Without it, a sealed store whose reveal/decode starts
    // failing mints a different identity per loadOrCreate
    // call — pairing cert != session cert, endless reconnect.
    // Generation-keyed: wipeAll bumps the generation and
    // clears the cache, so a wiped identity never resurrects
    // from memory. Guarded by SECRET_LOCK.
    private static RemoteIdentityChunk cachedIdentity;
    private static long cachedGeneration = -1L;
    // Staged migration identity (E): minted for pairing while
    // a legacy generic identity is still the active one. It is
    // cached separately so a concurrent session attempt keeps
    // presenting the active identity, and it is never written
    // to KEY_IDENTITY until commitPairedIdentity() runs after
    // a successful pairing + probe. Kept across a cancelled
    // pairing (same name, same cert on retry — the TV may
    // already have committed trust for it if the cancel landed
    // after the pairing ack); cleared on commit and on wipe.
    private static RemoteIdentityChunk cachedStagedIdentity;
    private static long cachedStagedGeneration = -1L;

    private final PrivateKey key;
    private final X509Certificate cert;
    /** Pairing client name == certificate CN, always. For a
     *  stored identity this is read back from the cert itself,
     *  never trusted from a separate prefs value. */
    private final String clientName;
    /** True only for a not-yet-committed migration identity. */
    private final boolean staged;

    private RemoteIdentityChunk(PrivateKey key, X509Certificate cert,
                                String clientName, boolean staged) {
        this.key = key;
        this.cert = cert;
        this.clientName = clientName == null
                ? LEGACY_CLIENT_NAME : clientName;
        this.staged = staged;
    }

    X509Certificate cert() {
        return cert;
    }

    String clientName() {
        return clientName;
    }

    boolean isStaged() {
        return staged;
    }

    /** True when this identity already carries a unique
     *  per-phone name; false for the legacy generic name (or
     *  an unreadable CN, which is treated as legacy so the
     *  next pairing migrates it). */
    boolean isUniqueIdentity() {
        return isUniqueClientName(clientName);
    }

    // ---- identity lifecycle -------------------------------------

    static boolean exists(Context ctx) {
        String stored = prefs(ctx).getString(KEY_IDENTITY, null);
        return stored != null && SecretStore.isSealed(stored);
    }

    /**
     * Session identity: loads the stored identity, creating a
     * fresh UNIQUE one only when none is usable (first use, or
     * a sealed value that no longer decrypts/parses — the TV
     * would reject that identity anyway). A stored legacy
     * generic identity is returned as-is, never rotated here:
     * a session connect must not break a working pairing
     * before the user has a pairing code in hand. Migration
     * happens in loadForPairing() + commitPairedIdentity().
     * Throws IOException if a fresh identity cannot be stored
     * sealed — never a plaintext fallback. Key generation on
     * first call: run off the UI thread.
     */
    static RemoteIdentityChunk loadOrCreate(Context ctx, long gen)
            throws IOException, GeneralSecurityException {
        synchronized (SECRET_LOCK) {
            checkGeneration(gen);
            RemoteIdentityChunk active = activeLocked(ctx, gen);
            if (active != null) return active;
            return createAndStoreActiveLocked(ctx, gen);
        }
    }

    /**
     * Pairing identity: the identity to present to the TV for
     * pairing, always unique-named. An already-unique stored
     * identity is returned as-is (stable across every pairing
     * and session). With no usable stored identity a fresh
     * unique one is created and stored at once — there is no
     * old trust to protect. With a legacy generic identity a
     * STAGED unique identity is minted (unique name persisted
     * first, so a retry presents the same name) but the legacy
     * identity stays the stored/active one until
     * commitPairedIdentity() runs after pairing + probe
     * succeed; cancelling or failing the pairing therefore
     * changes nothing the TVs trust. Generation-checked and
     * SECRET_LOCK-held like loadOrCreate. Run off UI thread.
     */
    static RemoteIdentityChunk loadForPairing(Context ctx, long gen)
            throws IOException, GeneralSecurityException {
        synchronized (SECRET_LOCK) {
            checkGeneration(gen);
            RemoteIdentityChunk active = activeLocked(ctx, gen);
            if (active == null) {
                return createAndStoreActiveLocked(ctx, gen);
            }
            if (active.isUniqueIdentity()) {
                // The cert CN is the truth the TV sees; heal a
                // missing/stale saved name from it. Best effort:
                // stability already lives in the cert, so a
                // failed backfill must not block pairing.
                if (!active.clientName.equals(savedClientNameLocked(ctx))) {
                    try {
                        storeClientNameLocked(ctx, active.clientName, gen);
                    } catch (IOException ignored) {
                        // Pairing proceeds with the CN name —
                        // unless a wipe landed meanwhile, which
                        // must still win over this pairing.
                        checkGeneration(gen);
                    }
                }
                return active;
            }
            // Legacy generic identity: stage its replacement.
            if (cachedStagedIdentity != null
                    && cachedStagedGeneration == gen) {
                return cachedStagedIdentity;
            }
            String name = savedClientNameLocked(ctx);
            if (name == null) {
                name = uniqueClientName(Build.MODEL, newSuffix());
                // Persist BEFORE presenting the name: if this
                // pairing is abandoned, the retry must present
                // the same unique name, not mint a new suffix
                // per attempt. Refuse rather than present an
                // unstable name.
                storeClientNameLocked(ctx, name, gen);
            }
            RemoteIdentityChunk stagedIdentity = create(name, true);
            // Stability proof before the TV ever sees it: the
            // sealed form must round-trip to the same key+cert,
            // so commit can never replace a working identity
            // with an unstable store value.
            verifySealedRoundTrip(stagedIdentity);
            checkGeneration(gen);
            cachedStagedIdentity = stagedIdentity;
            cachedStagedGeneration = gen;
            return stagedIdentity;
        }
    }

    /**
     * Commits a successful pairing: the presented identity
     * (staged migration or already active), its unique client
     * name and the paired TV's pin land in ONE committed prefs
     * edit under SECRET_LOCK, generation-checked, so a wipe
     * during pairing still wins and no half-migrated state
     * (new identity without its pin, pin without the identity
     * the TV just trusted) can persist. Saved TVs and other
     * TVs' pins are deliberately untouched: the pin is the
     * TV's certificate hash and does not change when the
     * phone identity does, and other paired TVs keep their
     * records for their one re-pair. Refuses a non-unique
     * identity outright — pairing must never commit the
     * legacy generic name again.
     */
    static void commitPairedIdentity(Context ctx,
                                     RemoteIdentityChunk identity,
                                     String host, byte[] pinSha256,
                                     long gen) throws IOException {
        requirePrivateHost(host);
        if (identity == null || !identity.isUniqueIdentity()) {
            throw new IOException(
                    "refusing to commit a non-unique remote identity");
        }
        if (pinSha256 == null || pinSha256.length != 32) {
            throw new IllegalArgumentException("pin must be a SHA-256 digest");
        }
        final String sealedIdentity;
        final String sealedName;
        final String sealedPin;
        try {
            sealedIdentity = SecretStore.seal(identity.encode());
            sealedName = SecretStore.seal(identity.clientName);
            sealedPin = SecretStore.seal(toHex(pinSha256));
        } catch (GeneralSecurityException e) {
            throw new IOException("Could not store the remote identity", e);
        }
        if (!SecretStore.isSealed(sealedIdentity)
                || !SecretStore.isSealed(sealedName)
                || !SecretStore.isSealed(sealedPin)) {
            throw new IOException(
                    "Could not store the remote identity securely");
        }
        // Round-trip proof BEFORE overwriting the old identity:
        // an unstable store must leave the legacy identity and
        // every pin exactly as they were.
        if (!sameIdentity(decode(SecretStore.reveal(sealedIdentity)),
                identity)) {
            throw new IOException(
                    "remote identity is not stable in storage");
        }
        synchronized (SECRET_LOCK) {
            checkGeneration(gen);
            SharedPreferences sp = prefs(ctx);
            boolean ok = sp.edit()
                    .putString(KEY_IDENTITY, sealedIdentity)
                    .putString(KEY_CLIENT_NAME, sealedName)
                    .putString(pinKey(host), sealedPin)
                    // Drop any legacy IP-bearing pin key.
                    .remove(KEY_PIN_PREFIX + host)
                    .commit();
            if (!ok) {
                throw new IOException("Could not store the remote identity");
            }
            RemoteIdentityChunk back = decode(SecretStore.reveal(
                    sp.getString(KEY_IDENTITY, null)));
            if (!sameIdentity(back, identity)) {
                // The TV already trusts this identity; keep the
                // stored value (a later load treats an unstable
                // value as corrupt and re-mints under the same
                // saved unique name) but report the failure
                // instead of declaring a clean pairing.
                throw new IOException(
                        "remote identity is not stable in storage");
            }
            cachedIdentity = identity;
            cachedGeneration = gen;
            cachedStagedIdentity = null;
            cachedStagedGeneration = -1L;
        }
    }

    /** The stored active identity, or null when absent or
     *  unusable (unsealed, undecryptable, unparseable).
     *  SECRET_LOCK held by caller. */
    private static RemoteIdentityChunk activeLocked(Context ctx, long gen) {
        if (cachedIdentity != null && cachedGeneration == gen) {
            return cachedIdentity;
        }
        String stored = prefs(ctx).getString(KEY_IDENTITY, null);
        if (stored != null && SecretStore.isSealed(stored)) {
            RemoteIdentityChunk loaded =
                    decode(SecretStore.reveal(stored));
            if (loaded != null) {
                cachedIdentity = loaded;
                cachedGeneration = gen;
                return loaded;
            }
            // Sealed value no longer decrypts/parses (Keystore
            // key wiped): unusable; the caller replaces it.
            // Pins are kept — they still authenticate the TV.
        }
        return null;
    }

    /** Creates a fresh unique identity and stores it as the
     *  active one, reusing the saved unique name when there
     *  is one (a corrupt identity re-mints under the same
     *  name, so the TV replaces by that name on re-pair).
     *  SECRET_LOCK held by caller. */
    private static RemoteIdentityChunk createAndStoreActiveLocked(
            Context ctx, long gen)
            throws IOException, GeneralSecurityException {
        String name = savedClientNameLocked(ctx);
        boolean nameIsNew = name == null;
        if (nameIsNew) {
            name = uniqueClientName(Build.MODEL, newSuffix());
        }
        RemoteIdentityChunk fresh = create(name, false);
        String sealed = SecretStore.seal(fresh.encode());
        String sealedName = SecretStore.seal(name);
        if (!SecretStore.isSealed(sealed)
                || !SecretStore.isSealed(sealedName)) {
            throw new IOException(
                    "Could not store the remote identity securely");
        }
        if (!sameIdentity(decode(SecretStore.reveal(sealed)), fresh)) {
            throw new IOException(
                    "remote identity is not stable in storage");
        }
        checkGeneration(gen);
        SharedPreferences sp = prefs(ctx);
        SharedPreferences.Editor edit = sp.edit()
                .putString(KEY_IDENTITY, sealed);
        if (nameIsNew) edit.putString(KEY_CLIENT_NAME, sealedName);
        if (!edit.commit()) {
            throw new IOException("Could not store the remote identity");
        }
        // Stability proof (7.5.3): what was just sealed must
        // reveal/decode back to the same key+cert. A store
        // that cannot do that would mint a different identity
        // per call. Fail closed: drop the unstable value,
        // cache nothing, throw a redacted generic error.
        RemoteIdentityChunk back = decode(SecretStore.reveal(
                sp.getString(KEY_IDENTITY, null)));
        if (!sameIdentity(back, fresh)) {
            sp.edit().remove(KEY_IDENTITY).commit();
            throw new IOException(
                    "remote identity is not stable in storage");
        }
        cachedIdentity = fresh;
        cachedGeneration = gen;
        return fresh;
    }

    /** Sealed round-trip proof for an identity that is not
     *  stored yet (staged migration). Throws, storing
     *  nothing, when the store cannot hold it stably. */
    private static void verifySealedRoundTrip(
            RemoteIdentityChunk identity) throws IOException {
        final String sealed;
        try {
            sealed = SecretStore.seal(identity.encode());
        } catch (GeneralSecurityException e) {
            throw new IOException("Could not store the remote identity", e);
        }
        if (!SecretStore.isSealed(sealed)
                || !sameIdentity(
                        decode(SecretStore.reveal(sealed)), identity)) {
            throw new IOException(
                    "remote identity is not stable in storage");
        }
    }

    /** The persisted unique client name, or null when absent,
     *  unsealed or not unique-shaped (never honoured then).
     *  SECRET_LOCK held by caller. */
    private static String savedClientNameLocked(Context ctx) {
        String stored = prefs(ctx).getString(KEY_CLIENT_NAME, null);
        if (stored == null || !SecretStore.isSealed(stored)) return null;
        String name = SecretStore.reveal(stored);
        return isUniqueClientName(name) ? name : null;
    }

    /** Persists the unique client name sealed, with readback.
     *  Refuses (IOException) rather than store it unsealed or
     *  unstable. SECRET_LOCK held by caller. */
    private static void storeClientNameLocked(Context ctx, String name,
                                              long gen) throws IOException {
        if (!isUniqueClientName(name)) {
            throw new IOException("refusing to store a non-unique client name");
        }
        String sealed = SecretStore.seal(name);
        if (!SecretStore.isSealed(sealed)) {
            throw new IOException(
                    "Could not store the remote identity securely");
        }
        checkGeneration(gen);
        SharedPreferences sp = prefs(ctx);
        if (!sp.edit().putString(KEY_CLIENT_NAME, sealed).commit()
                || !name.equals(SecretStore.reveal(
                        sp.getString(KEY_CLIENT_NAME, null)))) {
            throw new IOException("Could not store the remote identity");
        }
    }

    // ---- unique client name (pure, JVM-tested) ------------------

    /** Fresh random suffix: CLIENT_SUFFIX_CHARS lowercase hex. */
    static String newSuffix() {
        byte[] b = new byte[CLIENT_SUFFIX_CHARS / 2];
        new SecureRandom().nextBytes(b);
        return toHex(b);
    }

    static boolean isValidSuffix(String suffix) {
        if (suffix == null || suffix.length() != CLIENT_SUFFIX_CHARS) {
            return false;
        }
        for (int i = 0; i < suffix.length(); i++) {
            char c = suffix.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    /**
     * "NexPlayer <model> <suffix>", sanitized and bounded to
     * MAX_CLIENT_NAME_CHARS with the suffix always intact
     * (the model is truncated, never the suffix). The model
     * is reduced to a DN-safe printable-ASCII charset
     * (letters, digits, space, - . _ ( )) so the name is
     * identical as pairing client name, certificate CN and
     * DN string; anything else (controls, quotes, DN
     * separators, non-ASCII) becomes a space and whitespace
     * collapses. An empty/garbage model reads "Phone" — the
     * suffix still makes the name unique. Pure.
     */
    static String uniqueClientName(String model, String suffix) {
        if (!isValidSuffix(suffix)) {
            throw new IllegalArgumentException("bad client suffix");
        }
        int modelBudget = MAX_CLIENT_NAME_CHARS
                - CLIENT_NAME_PREFIX.length() - 1 - CLIENT_SUFFIX_CHARS;
        String clean = sanitizeModel(model, modelBudget);
        return CLIENT_NAME_PREFIX + clean + " " + suffix;
    }

    /** True only for the exact unique shape uniqueClientName
     *  mints: prefix, sanitized non-empty model, single
     *  spaces, valid suffix, within the bound. The legacy
     *  generic name and every near-miss are false. Pure. */
    static boolean isUniqueClientName(String name) {
        if (name == null || name.length() > MAX_CLIENT_NAME_CHARS
                || !name.startsWith(CLIENT_NAME_PREFIX)) {
            return false;
        }
        int suffixAt = name.length() - CLIENT_SUFFIX_CHARS;
        if (suffixAt <= CLIENT_NAME_PREFIX.length()
                || name.charAt(suffixAt - 1) != ' '
                || !isValidSuffix(name.substring(suffixAt))) {
            return false;
        }
        String model = name.substring(
                CLIENT_NAME_PREFIX.length(), suffixAt - 1);
        return !model.isEmpty()
                && model.equals(sanitizeModel(model, model.length()));
    }

    private static String sanitizeModel(String model, int budget) {
        StringBuilder sb = new StringBuilder();
        if (model != null) {
            for (int i = 0; i < model.length(); i++) {
                char c = model.charAt(i);
                boolean allowed = (c >= 'A' && c <= 'Z')
                        || (c >= 'a' && c <= 'z')
                        || (c >= '0' && c <= '9')
                        || c == '-' || c == '.' || c == '_'
                        || c == '(' || c == ')';
                if (allowed) {
                    sb.append(c);
                } else if (sb.length() > 0
                        && sb.charAt(sb.length() - 1) != ' ') {
                    sb.append(' ');
                }
            }
        }
        String s = sb.toString().trim();
        if (s.length() > budget) {
            s = s.substring(0, Math.max(0, budget)).trim();
        }
        // No dangling separator after truncation/trim.
        while (!s.isEmpty() && "-._( ".indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1).trim();
        }
        while (!s.isEmpty() && "-._) ".indexOf(s.charAt(0)) >= 0) {
            s = s.substring(1).trim();
        }
        return s.isEmpty() ? "Phone" : s;
    }

    /** CN value from a DN string ("CN=...,O=..."), unescaped,
     *  or null when there is no CN. Our own certs carry a
     *  single sanitized CN, but parsing stays escape-aware so
     *  a legacy/foreign value can never smuggle a separator.
     *  Pure. */
    static String commonName(String dn) {
        if (dn == null) return null;
        int i = 0;
        while (i < dn.length()) {
            int eq = -1;
            for (int j = i; j < dn.length(); j++) {
                char c = dn.charAt(j);
                if (c == '\\') { j++; continue; }
                if (c == '=') { eq = j; break; }
                if (c == ',') break;
            }
            if (eq < 0) return null;
            String type = dn.substring(i, eq).trim();
            StringBuilder value = new StringBuilder();
            int j = eq + 1;
            for (; j < dn.length(); j++) {
                char c = dn.charAt(j);
                if (c == '\\' && j + 1 < dn.length()) {
                    value.append(dn.charAt(++j));
                } else if (c == ',') {
                    break;
                } else {
                    value.append(c);
                }
            }
            if ("CN".equalsIgnoreCase(type)) {
                String v = value.toString().trim();
                return v.isEmpty() ? null : v;
            }
            i = j + 1;
        }
        return null;
    }

    /** Same key+cert, constant-shape compare; key byte
     *  copies are zeroed. Pure apart from cert encoding. */
    static boolean sameIdentity(RemoteIdentityChunk a,
                                RemoteIdentityChunk b) {
        if (a == null || b == null) return false;
        if (a == b) return true;
        byte[] ak = null, bk = null;
        try {
            ak = a.key.getEncoded();
            bk = b.key.getEncoded();
            return ak != null && bk != null
                    && MessageDigest.isEqual(ak, bk)
                    && MessageDigest.isEqual(
                            a.cert.getEncoded(),
                            b.cert.getEncoded());
        } catch (Exception e) {
            return false;
        } finally {
            if (ak != null) Arrays.fill(ak, (byte) 0);
            if (bk != null) Arrays.fill(bk, (byte) 0);
        }
    }

    /** Mints an identity whose cert CN is exactly the unique
     *  client name. Refuses any non-unique name: no code path
     *  may mint the legacy generic identity again. */
    private static RemoteIdentityChunk create(String clientName,
                                              boolean staged)
            throws GeneralSecurityException {
        if (!isUniqueClientName(clientName)) {
            throw new IllegalArgumentException(
                    "refusing to mint a non-unique remote identity");
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        return new RemoteIdentityChunk(kp.getPrivate(),
                selfSigned(kp, clientName), clientName, staged);
    }

    /** hex(pkcs8) + "." + hex(certDer) — the sealed payload. */
    private String encode() throws CertificateException {
        byte[] pkcs8 = key.getEncoded();
        try {
            return toHex(pkcs8) + "." + toHex(cert.getEncoded());
        } finally {
            // Best effort (VAPT L5): the hex String itself cannot
            // be zeroed, but the raw key bytes can.
            if (pkcs8 != null) Arrays.fill(pkcs8, (byte) 0);
        }
    }

    private static RemoteIdentityChunk decode(String plain) {
        if (plain == null) return null;
        int dot = plain.indexOf('.');
        if (dot <= 0) return null;
        byte[] pkcs8 = fromHex(plain.substring(0, dot));
        byte[] der = fromHex(plain.substring(dot + 1));
        try {
            if (pkcs8 == null || der == null) return null;
            PrivateKey key = KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            X509Certificate cert = (X509Certificate) CertificateFactory
                    .getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(der));
            // Client name is read back from the cert CN
            // itself: a stored legacy cert reports the legacy
            // name (and migrates at pairing), a unique cert
            // reports its unique name, whatever any separate
            // prefs value claims.
            String cn = commonName(
                    cert.getSubjectX500Principal().getName());
            return new RemoteIdentityChunk(key, cert,
                    cn == null ? LEGACY_CLIENT_NAME : cn, false);
        } catch (GeneralSecurityException | RuntimeException e) {
            return null;
        } finally {
            if (pkcs8 != null) Arrays.fill(pkcs8, (byte) 0);
        }
    }

    // ---- TV certificate pins ------------------------------------

    /** Remembers the SHA-256 of a paired TV's certificate, sealed.
     *  Refuses (IOException) rather than store it unsealed. */
    static void savePin(Context ctx, String host, byte[] pinSha256) throws IOException {
        savePin(ctx, host, pinSha256, generation());
    }

    static void savePin(Context ctx, String host, byte[] pinSha256, long gen)
            throws IOException {
        requirePrivateHost(host);
        if (pinSha256 == null || pinSha256.length != 32) {
            throw new IllegalArgumentException("pin must be a SHA-256 digest");
        }
        String sealed = SecretStore.seal(toHex(pinSha256));
        if (!SecretStore.isSealed(sealed)) {
            throw new IOException("Could not store the TV pin securely");
        }
        synchronized (SECRET_LOCK) {
            // A wipe since pairing started must win: never
            // re-save a pin for a TV the user just reset away.
            checkGeneration(gen);
            SharedPreferences.Editor edit = prefs(ctx).edit()
                    .putString(pinKey(host), sealed)
                    // Drop any legacy IP-bearing key for this host.
                    .remove(KEY_PIN_PREFIX + host);
            if (!edit.commit()) {
                throw new IOException("Could not store the TV pin");
            }
        }
    }

    /**
     * Pin prefs key: SHA-256 of the host, never the host itself
     * (VAPT L6 — TV IPs used to sit in plaintext prefs key
     * names). Also used as the saved-state tag for the pad page.
     */
    static String hostTag(String host) {
        return host == null ? ""
                : toHex(sha256(host.getBytes(StandardCharsets.UTF_8)));
    }

    private static String pinKey(String host) {
        return KEY_PIN_PREFIX + hostTag(host);
    }

    /** The stored pin for a host, or null if none/unusable. A
     *  non-sealed stored value is never honoured. */
    static byte[] pinFor(Context ctx, String host) {
        // A tampered/restored saved host must never resurrect a
        // pin for a public or hostname target.
        if (!isPrivateHost(host)) return null;
        SharedPreferences sp = prefs(ctx);
        String stored = sp.getString(pinKey(host), null);
        if (stored == null) {
            // Legacy key carried the IP in its name: honour it
            // once, migrate it to the hashed key, remove it.
            // Re-read inside SECRET_LOCK (A26): a wipe between
            // the outer read and the migration write must not
            // resurrect a pin the wipe just swept.
            synchronized (SECRET_LOCK) {
                String legacy =
                        sp.getString(KEY_PIN_PREFIX + host, null);
                if (legacy != null
                        && SecretStore.isSealed(legacy)) {
                    sp.edit().putString(pinKey(host), legacy)
                            .remove(KEY_PIN_PREFIX + host).commit();
                    stored = legacy;
                }
            }
        }
        if (stored == null || !SecretStore.isSealed(stored)) return null;
        byte[] pin = fromHex(SecretStore.reveal(stored));
        return pin != null && pin.length == 32 ? pin : null;
    }

    static void forgetPin(Context ctx, String host) {
        if (host == null) return;
        synchronized (SECRET_LOCK) {
            prefs(ctx).edit().remove(pinKey(host))
                    .remove(KEY_PIN_PREFIX + host).commit();
        }
    }

    /**
     * Toggle-off reset: deletes the identity, every TV pin and
     * every other "remote_" key (saved-TV list, control mode) in
     * one committed sweep, so the next enable starts with a fresh
     * identity and fresh pairing. The caller closes any live
     * session and stops discovery first. commit(), not apply():
     * the wipe must survive an immediate process kill.
     */
    /**
     * @return true if the committed sweep reached disk. The
     * generation bump happens first and unconditionally, so
     * even a failed disk commit still blocks every in-flight
     * secret write from resurrecting what was wiped in memory.
     */
    static boolean wipeAll(Context ctx) {
        synchronized (SECRET_LOCK) {
            SECRET_GENERATION.incrementAndGet();
            cachedIdentity = null;
            cachedGeneration = -1L;
            cachedStagedIdentity = null;
            cachedStagedGeneration = -1L;
            SharedPreferences sp = prefs(ctx);
            for (int attempt = 0; attempt < 2; attempt++) {
                SharedPreferences.Editor edit = sp.edit();
                for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                    if (e.getKey().startsWith(KEY_PREFIX)) {
                        edit.remove(e.getKey());
                    }
                }
                if (edit.commit()) return true;
            }
            return false;
        }
    }

    // ---- host gate + pinned TLS connect -------------------------

    /**
     * THE private-LAN gate for every remote connection: a literal
     * dotted quad in 10/8, 172.16/12, 192.168/16 or 169.254/16
     * (LanMedia.isPrivateV4, which also rejects leading-zero
     * octets). Hostnames, IPv6 and public addresses are refused
     * before any socket or DNS lookup happens.
     */
    static void requirePrivateHost(String host) {
        if (!LanMedia.isPrivateV4(host)) {
            // No host in the message: it can reach logs/UI (L6).
            throw new IllegalArgumentException("Not a private LAN address");
        }
    }

    static boolean isPrivateHost(String host) {
        return LanMedia.isPrivateV4(host);
    }

    /**
     * Opens the command-session TLS connection (6466). A 32-byte
     * pin is MANDATORY here: the TV's certificate must hash to
     * exactly that pin (constant-time compare) or the handshake
     * fails. There is no unpinned session path.
     */
    SSLSocket connectPinned(String host, int port, byte[] pinSha256, int timeoutMs)
            throws IOException {
        return connectPinned(host, port, pinSha256, timeoutMs,
                new ConnectHandle());
    }

    SSLSocket connectPinned(String host, int port, byte[] pinSha256,
                            int timeoutMs, ConnectHandle handle)
            throws IOException {
        return connectPinned(host, port, pinSha256, timeoutMs,
                timeoutMs, handle);
    }

    /** Split-budget variant (A3): TCP connect and the TLS
     *  handshake get separate deadlines, so a standby TV can
     *  handshake slowly without a dead address holding the
     *  reconnect loop for the whole handshake budget. */
    SSLSocket connectPinned(String host, int port, byte[] pinSha256,
                            int tcpTimeoutMs, int handshakeTimeoutMs,
                            ConnectHandle handle)
            throws IOException {
        if (pinSha256 == null || pinSha256.length != 32) {
            throw new IllegalArgumentException(
                    "a 32-byte paired TV pin is required; pair first");
        }
        return connect(host, port, pinSha256.clone(), tcpTimeoutMs,
                handshakeTimeoutMs, handle);
    }

    /**
     * Opens the pairing TLS connection (6467) — the ONLY
     * unpinned connect in the app. Accepting any certificate is
     * safe here and only here: the on-screen code proof binds
     * both certificates together and the pin is captured for
     * every later connection (see RemotePairingChunk.finish).
     */
    SSLSocket connectPairing(String host, int port, int timeoutMs)
            throws IOException {
        return connectPairing(host, port, timeoutMs, new ConnectHandle());
    }

    SSLSocket connectPairing(String host, int port, int timeoutMs,
                             ConnectHandle handle) throws IOException {
        return connect(host, port, null, timeoutMs, timeoutMs, handle);
    }

    /**
     * TCP connect + TLS handshake, each under its own overall
     * deadline (enforced by a watchdog that closes the
     * socket — a peer trickling one byte per SoTimeout cannot
     * stretch it, VAPT M1) and cancellable at any point via
     * {@code handle}. TLS floor is 1.2 (VAPT L3).
     */
    private SSLSocket connect(String host, int port, byte[] pinSha256,
                              int tcpTimeoutMs, int handshakeTimeoutMs,
                              ConnectHandle handle)
            throws IOException {
        requirePrivateHost(host);
        if (handle == null) handle = new ConnectHandle();
        if (handle.isCancelled()) {
            throw new IOException("connection cancelled");
        }
        Socket raw = new Socket();
        // Phase tag for diagnostics: which stage a standby
        // attempt died in (tcp vs handshake) names the fix.
        final String[] phase = {"tcp"};
        final long[] phaseDeadlineAt = {System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(tcpTimeoutMs)};
        ScheduledFuture<?> deadline = closeAtDeadline(handle, tcpTimeoutMs);
        try {
            handle.attach(raw);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(new javax.net.ssl.KeyManager[]{new FixedKeyManager(key, cert)},
                    new TrustManager[]{new PinningTrust(pinSha256)}, null);
            long tcpDeadlineAt = System.nanoTime()
                    + TimeUnit.MILLISECONDS.toNanos(tcpTimeoutMs);
            raw.connect(new InetSocketAddress(host, port),
                    remainingMs(tcpDeadlineAt));
            raw.setTcpNoDelay(true);
            SSLSocket s = (SSLSocket) ctx.getSocketFactory()
                    .createSocket(raw, host, port, true);
            handle.attach(s);
            applyTlsFloor(s);
            // TCP done: re-arm the watchdog for the handshake
            // phase alone, so the handshake budget is measured
            // from here, not eaten by the connect.
            deadline.cancel(false);
            deadline = closeAtDeadline(handle, handshakeTimeoutMs);
            phase[0] = "handshake";
            long handshakeDeadlineAt = System.nanoTime()
                    + TimeUnit.MILLISECONDS.toNanos(handshakeTimeoutMs);
            phaseDeadlineAt[0] = handshakeDeadlineAt;
            s.setSoTimeout(remainingMs(handshakeDeadlineAt));
            s.startHandshake();
            if (handle.isCancelled()) {
                throw new IOException("connection cancelled");
            }
            handle.disarmDeadline();
            return s;
        } catch (GeneralSecurityException e) {
            closeQuietly(raw);
            throw new IOException("TLS setup failed: " + e.getMessage(), e);
        } catch (IOException | RuntimeException e) {
            // Handshake/connect failure must not leak the socket.
            closeQuietly(raw);
            // Deadline watchdog closes the socket, so a stage
            // timeout surfaces as a plain SocketException;
            // re-tag it with the phase that ran out.
            if (e instanceof java.net.SocketException
                    && !handle.isCancelled()
                    && System.nanoTime() >= phaseDeadlineAt[0]) {
                java.net.SocketTimeoutException tagged =
                        new java.net.SocketTimeoutException(
                                phase[0] + "-timeout");
                tagged.initCause(e);
                throw tagged;
            }
            throw e;
        } finally {
            deadline.cancel(false);
            if (pinSha256 != null) Arrays.fill(pinSha256, (byte) 0);
        }
    }

    private static int remainingMs(long deadlineAtNanos) throws IOException {
        long left = TimeUnit.NANOSECONDS.toMillis(
                deadlineAtNanos - System.nanoTime());
        if (left <= 0) throw new IOException("connection timed out");
        return (int) Math.min(left, Integer.MAX_VALUE);
    }

    /** TLS 1.2+ only, and no clearly-weak cipher suites. */
    private static void applyTlsFloor(SSLSocket s) throws IOException {
        List<String> protocols = new ArrayList<>();
        for (String p : s.getSupportedProtocols()) {
            if ("TLSv1.2".equals(p) || "TLSv1.3".equals(p)) {
                protocols.add(p);
            }
        }
        if (protocols.isEmpty()) {
            throw new IOException("TLS 1.2 is not available");
        }
        s.setEnabledProtocols(protocols.toArray(new String[0]));
        List<String> ciphers = new ArrayList<>();
        for (String c : s.getEnabledCipherSuites()) {
            String u = c.toUpperCase(Locale.US);
            if (u.contains("NULL") || u.contains("EXPORT")
                    || u.contains("RC4") || u.contains("_DES_")
                    || u.contains("3DES") || u.contains("MD5")
                    || u.contains("ANON")) {
                continue;
            }
            ciphers.add(c);
        }
        if (!ciphers.isEmpty()) {
            s.setEnabledCipherSuites(ciphers.toArray(new String[0]));
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            // BL: bound TLS close_notify wait on a TV that
            // stopped reading / powered off.
            try { s.setSoTimeout(250); }
            catch (IOException | RuntimeException ignored) {}
            s.close();
        } catch (IOException | RuntimeException ignored) {
            // SSLSocket.close() can also fail with a runtime
            // exception from the close_notify write; a close
            // must never crash its caller.
        }
    }

    /** Closes {@code s} on the BG close thread, never on the
     *  caller's thread and never on DEADLINES: SSLSocket
     *  .close() performs network IO (TLS close_notify),
     *  which is fatal on the main thread and must not block
     *  watchdogs. Safe from any thread. Deduped by socket:
     *  racing closers (writer, force-close timer, handle
     *  cancel, fail path) queue exactly one close; later
     *  callers only register their completion callback. */
    static void closeAsync(final Socket s) {
        closeAsync(s, null);
    }

    /** As above; {@code after} (nullable) runs on the close
     *  thread once the socket is actually closed — also
     *  when this call was deduped into an earlier close. */
    static void closeAsync(final Socket s, Runnable after) {
        if (s == null) {
            if (after != null) after.run();
            return;
        }
        synchronized (CLOSE_WAITERS) {
            List<Runnable> waiters = CLOSE_WAITERS.get(s);
            if (waiters != null) {
                if (after != null) waiters.add(after);
                return;
            }
            waiters = new ArrayList<>();
            if (after != null) waiters.add(after);
            CLOSE_WAITERS.put(s, waiters);
            pendingCloses++;
        }
        CLOSES.execute(new Runnable() {
            @Override public void run() {
                closeQuietly(s);
                List<Runnable> waiters;
                synchronized (CLOSE_WAITERS) {
                    waiters = CLOSE_WAITERS.remove(s);
                    pendingCloses--;
                    CLOSE_WAITERS.notifyAll();
                }
                if (waiters != null) {
                    for (Runnable r : waiters) {
                        try { r.run(); }
                        catch (RuntimeException ignored) {}
                    }
                }
            }
        });
    }

    /** BG close-before-connect serialization: block a
     *  background thread until every queued socket close has
     *  finished, bounded by {@code timeoutMs} so a wedged
     *  close_notify can never strand the reconnect. Never
     *  call on the main thread. @return true if drained. */
    static boolean awaitCloses(long timeoutMs) {
        long deadline = System.currentTimeMillis()
                + Math.max(0L, timeoutMs);
        synchronized (CLOSE_WAITERS) {
            while (pendingCloses > 0) {
                long left = deadline
                        - System.currentTimeMillis();
                if (left <= 0L) return false;
                try {
                    CLOSE_WAITERS.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    /** Queued/running closes right now. Pure read for tests. */
    static int pendingCloseCount() {
        synchronized (CLOSE_WAITERS) {
            return pendingCloses;
        }
    }

    static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class PinningTrust implements X509TrustManager {
        private final byte[] pin;

        PinningTrust(byte[] pin) {
            this.pin = pin;
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String type) {}

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type)
                throws CertificateException {
            if (chain == null || chain.length == 0 || chain[0] == null) {
                throw new CertificateException("The TV sent no certificate");
            }
            if (pin == null) {
                // Pairing only; see connect(). The code proof
                // binds this cert, but a weak/expired cert must
                // not become a forever pin (VAPT L3): RSA-2048+,
                // currently valid, no MD5 signature.
                checkPairingCert(chain[0]);
                return;
            }
            if (!MessageDigest.isEqual(pin, sha256(chain[0].getEncoded()))) {
                throw new PinMismatchException(
                        "The TV's certificate is not the one it paired with");
            }
        }

        private static void checkPairingCert(X509Certificate cert)
                throws CertificateException {
            if (!(cert.getPublicKey() instanceof RSAPublicKey)) {
                throw new NonRsaCertException(
                        "The TV's certificate is not RSA");
            }
            if (((RSAPublicKey) cert.getPublicKey())
                    .getModulus().bitLength() < 2048) {
                throw new CertificateException(
                        "The TV's certificate key is too weak");
            }
            String alg = cert.getSigAlgName();
            if (alg != null && alg.toUpperCase(Locale.US).contains("MD5")) {
                throw new CertificateException(
                        "The TV's certificate signature is too weak");
            }
            try {
                cert.checkValidity();
            } catch (CertificateExpiredException
                    | CertificateNotYetValidException e) {
                throw new CertValidityException(
                        "The TV's certificate is not currently valid", e);
            }
        }

        @Override public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    private static final class FixedKeyManager implements X509KeyManager {
        private final PrivateKey key;
        private final X509Certificate cert;

        FixedKeyManager(PrivateKey key, X509Certificate cert) {
            this.key = key;
            this.cert = cert;
        }

        @Override public String[] getClientAliases(String t, Principal[] i) {
            return new String[]{"c"};
        }
        @Override public String chooseClientAlias(String[] t, Principal[] i, Socket s) {
            return "c";
        }
        @Override public String[] getServerAliases(String t, Principal[] i) { return null; }
        @Override public String chooseServerAlias(String t, Principal[] i, Socket s) {
            return null;
        }
        @Override public X509Certificate[] getCertificateChain(String a) {
            return new X509Certificate[]{cert};
        }
        @Override public PrivateKey getPrivateKey(String a) { return key; }
    }

    // ---- storage + hex ------------------------------------------

    private static SharedPreferences prefs(Context ctx) {
        // Same file as Prefs (PrefsKeysChunk.NAME): excluded from
        // backup/device transfer in backup_rules.xml.
        return ctx.getApplicationContext()
                .getSharedPreferences(PrefsKeysChunk.NAME, Context.MODE_PRIVATE);
    }

    static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte v : b) {
            sb.append(Character.forDigit((v >> 4) & 0xF, 16));
            sb.append(Character.forDigit(v & 0xF, 16));
        }
        return sb.toString();
    }

    /** Null on any malformed input (odd length, non-hex). */
    static byte[] fromHex(String s) {
        if (s == null || (s.length() & 1) != 0) return null;
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    // ---- minimal DER writer for one self-signed certificate -----

    private static X509Certificate selfSigned(KeyPair kp, String name)
            throws GeneralSecurityException {
        byte[] sigAlg = seq(oid("1.2.840.113549.1.1.11"), tlv(0x05));
        byte[] subject = seq(set(seq(oid("2.5.4.3"),
                tlv(0x0C, name.getBytes(StandardCharsets.UTF_8)))));
        long now = System.currentTimeMillis();
        byte[] validity = seq(
                utcTime(new Date(now - 24L * 3600 * 1000)),
                utcTime(new Date(now + 3650L * 24 * 3600 * 1000)));
        // BasicConstraints CA:false (empty sequence) — this is
        // an end-entity client certificate, not a CA (VAPT L4).
        byte[] basic = seq(oid("2.5.29.19"), tlv(0x04, seq()));
        byte[] san = seq(oid("2.5.29.17"),
                tlv(0x04, seq(tlv(0x82, "nexplayer.local"
                        .getBytes(StandardCharsets.US_ASCII)))));
        BigInteger serial = new BigInteger(63, new SecureRandom()).add(BigInteger.ONE);
        byte[] tbs = seq(
                tlv(0xA0, integer(BigInteger.valueOf(2))),
                integer(serial),
                sigAlg, subject, validity, subject,
                kp.getPublic().getEncoded(),
                tlv(0xA3, seq(basic, san)));
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] sigBytes = sig.sign();
        byte[] bits = new byte[sigBytes.length + 1];
        System.arraycopy(sigBytes, 0, bits, 1, sigBytes.length);
        byte[] der = seq(tbs, sigAlg, tlv(0x03, bits));
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
    }

    private static byte[] tlv(int tag, byte[]... parts) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (byte[] p : parts) body.write(p, 0, p.length);
        byte[] b = body.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (b.length < 128) {
            out.write(b.length);
        } else if (b.length < 256) {
            out.write(0x81);
            out.write(b.length);
        } else {
            out.write(0x82);
            out.write(b.length >> 8);
            out.write(b.length & 0xFF);
        }
        out.write(b, 0, b.length);
        return out.toByteArray();
    }

    private static byte[] seq(byte[]... p) { return tlv(0x30, p); }
    private static byte[] set(byte[]... p) { return tlv(0x31, p); }
    private static byte[] integer(BigInteger v) { return tlv(0x02, v.toByteArray()); }

    private static byte[] utcTime(Date d) {
        SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x17, f.format(d).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] oid(String dotted) {
        String[] parts = dotted.split("\\.");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(Integer.parseInt(parts[0]) * 40 + Integer.parseInt(parts[1]));
        for (int i = 2; i < parts.length; i++) {
            long v = Long.parseLong(parts[i]);
            byte[] tmp = new byte[10];
            int n = 0;
            tmp[n++] = (byte) (v & 0x7F);
            v >>= 7;
            while (v > 0) {
                tmp[n++] = (byte) ((v & 0x7F) | 0x80);
                v >>= 7;
            }
            while (n > 0) out.write(tmp[--n]);
        }
        return tlv(0x06, out.toByteArray());
    }
}
