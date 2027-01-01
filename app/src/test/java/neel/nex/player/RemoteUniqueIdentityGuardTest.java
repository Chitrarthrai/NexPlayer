package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Guard tests for E (unique per-phone remote identity): the
 * pairing client name and certificate CN are one unique value,
 * "NexPlayer <model> <saved random suffix>", so two phones
 * paired to the same TV coexist instead of the second evicting
 * the first from a name-keyed TV pairing store. Pure tests pin
 * the name builder/sanitizer/shape check; source guards pin
 * the Android-bound migration contract plain JVM tests cannot
 * reach: a legacy generic identity is staged at pairing and
 * committed (identity + name + pin, one edit) only after
 * pairing + probe, never rotated on a session connect, and
 * saved TVs / pins are never wiped by migration.
 */
public class RemoteUniqueIdentityGuardTest {

    private static String read(String name) throws Exception {
        String rel = "src/main/java/neel/nex/player/" + name;
        for (String c : new String[]{rel, "app/" + rel, "../app/" + rel}) {
            File f = new File(c);
            if (f.isFile()) return new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    private static String section(String src, String from, String to) {
        int a = src.indexOf(from);
        assertTrue(from, a >= 0);
        int b = to == null ? src.length() : src.indexOf(to, a);
        assertTrue(to, b > a);
        return src.substring(a, b);
    }

    // ---- name builder: unique, stable, sanitized, bounded -------

    @Test public void sameModelPhonesGetDifferentNames() {
        String a = RemoteIdentityChunk.uniqueClientName(
                "Redmi 10 2022", "a1b2c3d4");
        String b = RemoteIdentityChunk.uniqueClientName(
                "Redmi 10 2022", "0f1e2d3c");
        assertEquals("NexPlayer Redmi 10 2022 a1b2c3d4", a);
        assertNotEquals(a, b);
        assertTrue(RemoteIdentityChunk.isUniqueClientName(a));
        assertTrue(RemoteIdentityChunk.isUniqueClientName(b));
        // Stable: same model + saved suffix, same name forever.
        assertEquals(a, RemoteIdentityChunk.uniqueClientName(
                "Redmi 10 2022", "a1b2c3d4"));
    }

    @Test public void modelSanitizedToDnSafeAscii() {
        // Controls, quotes, backslash, DN separators, bidi and
        // non-ASCII never reach the TV or the cert CN.
        String name = RemoteIdentityChunk.uniqueClientName(
                "Pixel\"8\\Pro,CN=evil\n\u202E\u00e9", "deadbeef");
        assertEquals("NexPlayer Pixel 8 Pro CN evil deadbeef", name);
        assertTrue(RemoteIdentityChunk.isUniqueClientName(name));
        // Whitespace collapses; dangling separators are trimmed.
        assertEquals("NexPlayer SM-S918B a1b2c3d4",
                RemoteIdentityChunk.uniqueClientName(
                        "  SM-S918B  ", "a1b2c3d4"));
        assertEquals("NexPlayer Pixel (8) a1b2c3d4",
                RemoteIdentityChunk.uniqueClientName(
                        "Pixel (8)", "a1b2c3d4"));
    }

    @Test public void emptyOrGarbageModelStillUnique() {
        for (String model : new String[]{null, "", "   ", "---",
                "\u0000\u001f", "\u4e2d\u6587"}) {
            String name = RemoteIdentityChunk.uniqueClientName(
                    model, "0123abcd");
            assertEquals("NexPlayer Phone 0123abcd", name);
            assertTrue(RemoteIdentityChunk.isUniqueClientName(name));
        }
    }

    @Test public void longModelTruncatedSuffixIntact() {
        StringBuilder model = new StringBuilder();
        for (int i = 0; i < 200; i++) model.append('x');
        String name = RemoteIdentityChunk.uniqueClientName(
                model.toString(), "cafef00d");
        assertEquals(RemoteIdentityChunk.MAX_CLIENT_NAME_CHARS,
                name.length());
        assertTrue(name.endsWith(" cafef00d"));
        assertTrue(RemoteIdentityChunk.isUniqueClientName(name));
    }

    @Test public void badSuffixRefused() {
        for (String suffix : new String[]{null, "", "abc123",
                "a1b2c3d4e", "A1B2C3D4", "a1b2c3dg", "a1b2 c3d"}) {
            try {
                RemoteIdentityChunk.uniqueClientName("Pixel", suffix);
                fail(String.valueOf(suffix));
            } catch (IllegalArgumentException expected) {}
            assertFalse(RemoteIdentityChunk.isValidSuffix(suffix));
        }
        assertTrue(RemoteIdentityChunk.isValidSuffix("0123abcd"));
        // Generated suffixes always have the valid shape.
        for (int i = 0; i < 32; i++) {
            assertTrue(RemoteIdentityChunk.isValidSuffix(
                    RemoteIdentityChunk.newSuffix()));
        }
    }

    @Test public void uniqueShapeRejectsLegacyAndNearMisses() {
        assertFalse(RemoteIdentityChunk.isUniqueClientName(null));
        assertFalse(RemoteIdentityChunk.isUniqueClientName(""));
        // The legacy generic name every phone used to present.
        assertFalse(RemoteIdentityChunk.isUniqueClientName("NexPlayer"));
        assertFalse(RemoteIdentityChunk.isUniqueClientName(
                RemoteIdentityChunk.LEGACY_CLIENT_NAME));
        assertFalse(RemoteIdentityChunk.isUniqueClientName(
                "NexPlayer Pixel"));
        assertFalse(RemoteIdentityChunk.isUniqueClientName(
                "NexPlayer Pixel A1B2C3D4"));
        assertFalse(RemoteIdentityChunk.isUniqueClientName(
                "NexPlayer  Pixel a1b2c3d4"));
        assertFalse(RemoteIdentityChunk.isUniqueClientName(
                "NexPlayer Pixel,CN=x a1b2c3d4"));
        assertFalse(RemoteIdentityChunk.isUniqueClientName(
                "Other Pixel a1b2c3d4"));
        StringBuilder longName = new StringBuilder("NexPlayer ");
        for (int i = 0; i < 40; i++) longName.append('x');
        longName.append(" a1b2c3d4");
        assertFalse(RemoteIdentityChunk.isUniqueClientName(
                longName.toString()));
    }

    @Test public void commonNameReadBackFromDn() {
        assertEquals("NexPlayer",
                RemoteIdentityChunk.commonName("CN=NexPlayer"));
        assertEquals("NexPlayer Pixel 8 a1b2c3d4",
                RemoteIdentityChunk.commonName(
                        "CN=NexPlayer Pixel 8 a1b2c3d4"));
        assertEquals("NexPlayer Pixel 8 a1b2c3d4",
                RemoteIdentityChunk.commonName(
                        "O=Other,CN=NexPlayer Pixel 8 a1b2c3d4"));
        // Escaped separators stay inside the value.
        assertEquals("a,b",
                RemoteIdentityChunk.commonName("CN=a\\,b,O=x"));
        assertNull(RemoteIdentityChunk.commonName(null));
        assertNull(RemoteIdentityChunk.commonName(""));
        assertNull(RemoteIdentityChunk.commonName("O=Other"));
        assertNull(RemoteIdentityChunk.commonName("CN="));
    }

    // ---- migration contract (source guards) ---------------------

    @Test public void pairingNameDerivedFromIdentityOnly()
            throws Exception {
        String pairing = read("RemotePairingChunk.java");
        // No caller-supplied name, no generic fallback: the
        // presented name is the identity's CN, unique-checked.
        assertTrue(pairing.contains(
                "RemotePairingChunk(RemoteIdentityChunk identity, String host)"));
        assertTrue(pairing.contains(
                "this.clientName = identity.clientName();"));
        assertTrue(pairing.contains("identity.isUniqueIdentity()"));
        assertFalse(pairing.contains("\"NexPlayer\""));
        assertTrue(pairing.contains(".string(2, clientName)"));
        String ui = read("RemoteUiChunk.java");
        assertFalse(ui.contains("CLIENT_NAME"));
        assertFalse(ui.contains("\"NexPlayer\""));
        assertTrue(ui.contains("new RemotePairingChunk(identity, host)"));
    }

    @Test public void legacyStagedAtPairingNeverRotatedOnSession()
            throws Exception {
        String id = read("RemoteIdentityChunk.java");
        String session = section(id,
                "static RemoteIdentityChunk loadOrCreate(",
                "static RemoteIdentityChunk loadForPairing(");
        // Session load returns the stored identity as-is; it
        // mints only when none is usable, and never stages.
        assertTrue(session.contains("activeLocked(ctx, gen)"));
        assertFalse(session.contains("cachedStagedIdentity"));
        assertFalse(session.contains("create(name, true)"));
        String pairing = section(id,
                "static RemoteIdentityChunk loadForPairing(",
                "static void commitPairedIdentity(");
        // CN: every attempt stages a fresh cert + random code;
        // nothing persisted before ack/commit.
        int staged = pairing.indexOf("create(name, true)");
        assertTrue(staged >= 0);
        assertFalse(pairing.contains("active.isUniqueIdentity()"));
        assertFalse(pairing.contains("storeClientNameLocked"));
        assertTrue(pairing.contains("Build.MODEL"));
        assertTrue(pairing.contains("newSuffix()"));
        // Staging writes no active identity: commit is the
        // only migration write of KEY_IDENTITY.
        assertFalse(pairing.contains("putString(KEY_IDENTITY"));
        String ui = read("RemoteUiChunk.java");
        assertTrue(ui.contains("RemoteIdentityChunk.loadForPairing("));
        assertTrue(ui.contains("RemoteIdentityChunk.loadOrCreate("));
    }

    @Test public void commitAtomicAfterPocketFinishAndKeepsSavedData()
            throws Exception {
        String id = read("RemoteIdentityChunk.java");
        String commit = section(id,
                "static void commitPairedIdentity(",
                "private static RemoteIdentityChunk activeLocked(");
        // Identity + name + pin in one committed edit,
        // generation-checked, legacy pin key dropped.
        assertTrue(commit.contains("checkGeneration(gen)"));
        assertTrue(commit.contains("putString(KEY_IDENTITY, sealedIdentity)"));
        assertTrue(commit.contains("putString(KEY_CLIENT_NAME, sealedName)"));
        assertTrue(commit.contains("putString(pinKey(host), sealedPin)"));
        assertTrue(commit.contains("remove(KEY_PIN_PREFIX + host)"));
        assertEquals(1, commit.split("\\.commit\\(\\)", -1).length - 1);
        // Non-unique identities and unsealed values refused;
        // round-trip proof runs before the overwrite.
        assertTrue(commit.contains("!identity.isUniqueIdentity()"));
        assertTrue(commit.contains("SecretStore.isSealed(sealedIdentity)"));
        assertTrue(commit.indexOf("sameIdentity(decode(")
                < commit.indexOf("putString(KEY_IDENTITY"));
        // Migration never wipes saved TVs, pins or the store.
        assertFalse(commit.contains("wipeAll"));
        assertFalse(commit.contains("forgetPin"));
        assertFalse(commit.contains("KEY_TVS"));
        assertFalse(commit.contains("RemoteStoreChunk"));
        // CO order: finish -> close -> commit/save, no probe.
        String ui = read("RemoteUiChunk.java");
        int finish = ui.indexOf("pin = p.finish(code)");
        int close = ui.indexOf("p.closeSync()", finish);
        int commitAt = ui.indexOf(
                "RemoteIdentityChunk.commitPairedIdentity(", close);
        assertTrue(finish > 0 && close > finish
                && commitAt > close);
        assertFalse(ui.contains("probePairedSession"));
        // Cancel discards nothing on disk: no commit, no wipe,
        // no pin forget on the cancel path.
        String cancel = section(ui, "public void cancelPairing()",
                "// -- session --");
        assertFalse(cancel.contains("commitPairedIdentity"));
        assertFalse(cancel.contains("wipeAll"));
        assertFalse(cancel.contains("forgetPin"));
    }

    @Test public void namePersistedSealedAndWipedWithRemote()
            throws Exception {
        String id = read("RemoteIdentityChunk.java");
        // Under the remote_ prefix, so toggle-off sweeps the
        // name (fresh suffix next enable) with identity+pins.
        assertTrue(id.contains("\"remote_client_name_v1\""));
        String saved = section(id,
                "private static String savedClientNameLocked(",
                "private static void storeClientNameLocked(");
        assertTrue(saved.contains("SecretStore.isSealed(stored)"));
        assertTrue(saved.contains("isUniqueClientName(name)"));
        String store = section(id,
                "private static void storeClientNameLocked(",
                "static String newSuffix()");
        assertTrue(store.contains("SecretStore.seal(name)"));
        assertTrue(store.contains("!SecretStore.isSealed(sealed)"));
        assertTrue(store.contains("checkGeneration(gen)"));
        // Wipe clears the staged cache with the active cache.
        String wipe = section(id, "static boolean wipeAll(",
                "// ---- host gate");
        assertTrue(wipe.contains("cachedIdentity = null"));
        assertTrue(wipe.contains("cachedStagedIdentity = null"));
        assertTrue(wipe.contains("startsWith(KEY_PREFIX)"));
        // Minting a non-unique identity is refused outright.
        String create = section(id,
                "private static RemoteIdentityChunk create(",
                "private String encode()");
        assertTrue(create.contains("!isUniqueClientName(clientName)"));
        assertTrue(create.contains("selfSigned(kp, clientName)"));
        // Stored identity reports the CN from its own cert.
        assertTrue(id.contains(
                "cert.getSubjectX500Principal().getName()"));
    }
}
