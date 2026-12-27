package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

/** "Remember password" off: the password lives only in memory for
 *  this app session; the saved entry keeps host and user only. */
public class SessionLoginsTest {
    @After public void tearDown() { SessionLogins.clearAll(); }

    @Test public void rememberedByDefault() {
        assertFalse(SessionLogins.sessionOnly("192.168.1.41"));
    }

    @Test public void untickedIsSessionOnly() {
        SessionLogins.setRemember("192.168.1.41", false);
        assertTrue(SessionLogins.sessionOnly("192.168.1.41"));
        assertFalse(SessionLogins.sessionOnly("192.168.1.50"));
    }

    @Test public void tickedAgainClears() {
        SessionLogins.setRemember("h", false);
        SessionLogins.put("h", "neel", "pw");
        SessionLogins.setRemember("h", true);
        assertFalse(SessionLogins.sessionOnly("h"));
        assertNull(SessionLogins.passFor("h", "neel"));
    }

    @Test public void passwordForSameUserOnly() {
        SessionLogins.setRemember("h", false);
        SessionLogins.put("h", "me@example.com", "pw");
        assertEquals("pw", SessionLogins.passFor("h", "me@example.com"));
        assertNull(SessionLogins.passFor("h", "other"));
        assertNull(SessionLogins.passFor("x", "me@example.com"));
    }

    @Test public void forgetDropsEverything() {
        SessionLogins.setRemember("h", false);
        SessionLogins.put("h", "u", "pw");
        SessionLogins.forget("h");
        assertFalse(SessionLogins.sessionOnly("h"));
        assertNull(SessionLogins.passFor("h", "u"));
    }

    @Test public void prefsUseIt() throws Exception {
        String p = NetworkRowsGuardTest.src("PrefsServersChunk.java");
        assertTrue("saveServer stores no password when session-only",
                p.contains("SessionLogins.sessionOnly(host)"));
        assertTrue("credsFor falls back to the session password", p.contains("SessionLogins.passFor("));
    }

    @Test public void dialogsHaveCheckbox() throws Exception {
        // 26 Dec 2026: both sign-in entry points share the one
        // DialogInputs dialog, which carries the Remember
        // checkbox (default from SessionLogins) for both.
        assertTrue(NetworkRowsGuardTest.src("BrowserAutoplayChunk.java")
                .contains("DialogInputs.signInDialog"));
        assertTrue(NetworkRowsGuardTest.src("SmbSetupCredsChunk.java")
                .contains("DialogInputs.signInDialog"));
        String d = NetworkRowsGuardTest.src("DialogInputs.java");
        assertTrue(d.contains("R.string.smb_remember_password"));
        assertTrue(d.contains("SessionLogins.sessionOnly(host)"));
    }
}
