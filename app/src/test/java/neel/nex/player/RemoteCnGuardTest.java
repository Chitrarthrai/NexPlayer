package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteCnGuardTest{
 static String r(String f)throws Exception{return new String(Files.readAllBytes(Paths.get("src/main/java/neel/nex/player/"+f)),"UTF-8");}
 @Test public void freshRandomIdentityEveryPairing()throws Exception{
  String i=r("RemoteIdentityChunk.java"),u=r("RemoteUiChunk.java"),g=r("RemoteGraceChunk.java");
  int a=i.indexOf("static RemoteIdentityChunk loadForPairing");
  String m=i.substring(a,i.indexOf("commitPairedIdentity",a));
  assertTrue(m.contains("uniqueClientName(Build.MODEL, newSuffix())"));
  assertTrue(m.contains("create(name, true)"));
  assertFalse(m.contains("activeLocked"));assertFalse(m.contains("cachedStagedIdentity != null"));
  assertFalse(m.contains("storeClientNameLocked"));assertFalse(m.contains("createAndStoreActiveLocked"));
  assertTrue(i.contains("new SecureRandom().nextBytes"));
  assertFalse(u.contains("probePairedSession"));assertTrue(u.indexOf("p.close();")<u.indexOf("commitPairedIdentity("));
  assertFalse(u.contains("PAIRING_ACTIVE"));
  assertFalse(g.contains("pairingActive()"));
  String gr=new String(Files.readAllBytes(Paths.get("build.gradle")),"UTF-8");
  assertTrue(gr.contains("versionCode 230"));assertTrue(gr.contains("'8.2.30'"));}
}
