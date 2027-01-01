package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import javax.net.ssl.*;
/** CQ: strike gate removed; classifier kept for logs only. */
public class RemotePairingRejectionTest {
    private static String read(String name) throws Exception {
        String[] c={"app/src/main/java/neel/nex/player/"+name,
            "src/main/java/neel/nex/player/"+name,
            "../app/src/main/java/neel/nex/player/"+name};
        for(String p:c){File f=new File(p);
            if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}
        fail("cannot locate "+name);return "";
    }
    @Test public void classifierClasses() {
        assertEquals("connection-reset",RemoteUiChunk.classifyFailure(new SocketException("Connection reset")));
        assertEquals("ssl-protocol",RemoteUiChunk.classifyFailure(new SSLProtocolException("protocol_version")));
        assertEquals("eof",RemoteUiChunk.classifyFailure(new EOFException("connection closed")));
        assertEquals("connect-refused",RemoteUiChunk.classifyFailure(new ConnectException("Connection refused")));
        assertEquals("none",RemoteUiChunk.classifyFailure(null));
    }
    @Test public void cqNoStrikesPocketOrder() throws Exception {
        String ui=read("RemoteUiChunk.java");
        assertFalse(ui.contains("RejectionGate"));
        assertFalse(ui.contains("isIdentityRejection"));
        assertFalse(ui.contains("noteFailureOutcome"));
        assertFalse(ui.contains("pairingActive"));
        int finish=ui.indexOf("pin = p.finish(code)");
        int close=ui.indexOf("p.closeSync();",finish);
        int save=ui.indexOf("RemoteIdentityChunk.commitPairedIdentity(",close);
        int paired=ui.indexOf("cb.onPaired(pinHex)",save);
        assertTrue(finish>0&&close>finish&&save>close&&paired>save);
        String pairing=read("RemotePairingChunk.java");
        assertFalse(pairing.contains("CODE_ENTRY_TIMEOUT_MS"));
        assertTrue(pairing.contains("expect(41, \"secret\")"));
    }
}
