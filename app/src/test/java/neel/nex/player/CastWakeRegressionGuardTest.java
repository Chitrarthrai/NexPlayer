package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

/** 7.5.2 Cast regression guard: the Remote wake stimulus
 *  keeps a separate identity from Cast — never the
 *  controlling sender's id, never a virtual-connection
 *  CLOSE or an empty device-auth challenge, and never
 *  fires while a Cast session is selecting/active. With
 *  no Cast session the WoL+burst+CONNECT stimulus stays
 *  for seamless long-sleep wake. */
public class CastWakeRegressionGuardTest {
    private static String host(String name) throws Exception {
        File f = new File(
                "app/src/main/java/neel/nex/player/" + name);
        if (!f.exists())
            f = new File("../app/src/main/java/neel/nex/player/"
                    + name);
        return new String(Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8);
    }

    @Test public void wakeWireCannotKillCastSession()
            throws Exception {
        String wake = host("RemoteWakeChunk.java");
        assertTrue(wake.contains("\"sender-nexwake\""));
        assertFalse(wake.contains("\"sender-0\""));
        assertFalse(wake.contains("tp.deviceauth"));
        assertFalse(wake.contains("\\\"CLOSE\\\""));
        assertTrue(wake.contains("castConnectFrame()"));
        // The actual frame bytes carry the unique id only.
        String frame = new String(
                RemoteWakeChunk.castConnectFrame(),
                StandardCharsets.UTF_8);
        assertTrue(frame.contains("sender-nexwake"));
        assertFalse(frame.contains("sender-0"));
        assertTrue(frame.contains("receiver-0"));
        assertTrue(frame.contains("\"CONNECT\""));
    }

    @Test public void wakeGatedOnCastSessionButStimulusKept()
            throws Exception {
        String ui = host("RemoteUiChunk.java");
        assertTrue(ui.contains(
                "CastHostState.get().hasSession()"));
        assertTrue(ui.contains("!castActive"));
        // Seamless TV-off wake retained when no Cast
        // session: CONNECT stimulus + burst + WoL send.
        assertTrue(ui.contains("castConnectWake("));
        assertTrue(ui.contains("wakeBurst("));
        assertTrue(ui.contains("RemoteWakeChunk.send("));
    }
}
