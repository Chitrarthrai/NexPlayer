package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteCpGuardTest{
 static String r(String f)throws Exception{return new String(Files.readAllBytes(Paths.get("src/main/java/neel/nex/player/"+f)),"UTF-8");}
 @Test public void cqRemovedCpGateProofGrace()throws Exception{
  String u=r("RemoteUiChunk.java");
  assertFalse(u.contains("ALL_CONTROLLERS"));assertFalse(u.contains("quiesceForPairing"));
  assertFalse(u.contains("provePairedSession"));assertFalse(u.contains("POST_PAIR_GRACE"));
  assertFalse(u.contains("PAIRING_ACTIVE"));assertFalse(u.contains("pairingOwner"));
  int ack=u.indexOf("pin = p.finish(code)"),close=u.indexOf("p.closeSync();",ack);
  int save=u.indexOf("commitPairedIdentity(",close),paired=u.indexOf("cb.onPaired(pinHex)",save);
  assertTrue(ack>0&&close>ack&&save>close&&paired>save);
  String gr=new String(Files.readAllBytes(Paths.get("build.gradle")),"UTF-8");
  assertTrue(gr.contains("versionCode 223"));assertTrue(gr.contains("'8.2.23'"));}
}
