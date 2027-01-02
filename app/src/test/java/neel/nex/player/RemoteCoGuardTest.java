package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteCoGuardTest{
 static String r(String f)throws Exception{return new String(Files.readAllBytes(Paths.get("src/main/java/neel/nex/player/"+f)),"UTF-8");}
 @Test public void freshIdentityPocketSaveNoProbe()throws Exception{
  String i=r("RemoteIdentityChunk.java"),u=r("RemoteUiChunk.java"),g=r("RemoteGraceChunk.java");
  assertTrue(i.contains("uniqueClientName(Build.MODEL, newSuffix())"));
  assertTrue(i.contains("new SecureRandom().nextBytes"));
  int finish=u.indexOf("pin = p.finish(code)"),close=u.indexOf("p.closeSync()",finish);
  int save=u.indexOf("commitPairedIdentity(",close),paired=u.indexOf("cb.onPaired(pinHex)",save);
  assertTrue(finish>0&&close>finish&&save>close&&paired>save);
  assertFalse(u.contains("probePairedSession"));assertFalse(u.contains("awaitPairGrace"));
  assertFalse(u.contains("PAIR_CLOSE_GRACE_MS"));assertFalse(u.contains("pair-probe"));
  assertFalse(u.contains("PAIRING_ACTIVE"));assertFalse(g.contains("pairingActive()"));
  String gr=new String(Files.readAllBytes(Paths.get("build.gradle")),"UTF-8");
  assertTrue(gr.contains("versionCode 230"));assertTrue(gr.contains("'8.2.30'"));}
}
