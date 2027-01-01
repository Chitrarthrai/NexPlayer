package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteCqGuardTest{
 static String r(String f)throws Exception{return new String(Files.readAllBytes(Paths.get("src/main/java/neel/nex/player/"+f)),"UTF-8");}
 @Test public void pocketFreshTransplantFreshIdentity()throws Exception{
  String p=r("RemotePairingChunk.java"),i=r("RemoteIdentityChunk.java"),
         u=r("RemoteUiChunk.java"),se=r("RemoteSessionChunk.java"),g=r("RemoteGraceChunk.java");
  // Pocket Pairing exact shape
  assertTrue(p.contains("identity.connectPairing(host, PORT, 8000)"));
  assertTrue(p.contains("expect(11, \"pairing request\")"));
  assertTrue(p.contains("expect(41, \"secret\")"));
  assertFalse(p.contains("closeAtDeadline"));assertFalse(p.contains("CODE_ENTRY_TIMEOUT"));
  // Pocket Identity cert/connect exact
  assertTrue(i.contains("now - 60_000L"));assertTrue(i.contains("BigInteger.valueOf(1000)"));
  assertFalse(i.contains("nexplayer.local"));assertFalse(i.contains("applyTlsFloor"));
  assertTrue(i.contains("s.setSoTimeout(timeoutMs)"));
  // Pocket session 20s, no proactive set_active
  assertTrue(se.contains("20_000, 20_000, connectHandle"));
  assertFalse(se.contains("Proactive set_active"));
  // Invented handling removed
  assertFalse(u.contains("RejectionGate"));assertFalse(u.contains("noteFailureOutcome"));
  assertFalse(u.contains("pairingActive"));assertFalse(g.contains("pairingActive"));
  // Fresh identity every pairing, random code alongside device
  assertTrue(i.contains("uniqueClientName(Build.MODEL, newSuffix())"));
  assertTrue(i.contains("new SecureRandom().nextBytes"));
  String gr=new String(Files.readAllBytes(Paths.get("build.gradle")),"UTF-8");
  assertTrue(gr.contains("versionCode 223"));assertTrue(gr.contains("'8.2.23'"));}
}
