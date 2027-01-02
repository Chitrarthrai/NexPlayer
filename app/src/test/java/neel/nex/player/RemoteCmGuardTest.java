package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteCmGuardTest{
 static String r(String f)throws Exception{return new String(Files.readAllBytes(Paths.get("src/main/java/neel/nex/player/"+f)),"UTF-8");}
 @Test public void githubPairingConnect()throws Exception{
  String i=r("RemoteIdentityChunk.java"),u=r("RemoteUiChunk.java"),s=r("RemoteSessionChunk.java");
  assertFalse(i.contains("SSL_CACHE"));assertFalse(i.contains("sslContextFor"));
  assertTrue(u.contains(".tcpTimeoutForAttempt(failuresAtStart)"));
  assertFalse(u.contains("phaseDeadlineMs"));
  assertTrue(u.contains("? CONFIGURED_READY_DEADLINE_MS"));
  assertTrue(s.contains("> 10_000L)"));
  assertFalse(s.contains("WRITE_FAIL_MS"));
  String g=new String(Files.readAllBytes(Paths.get("build.gradle")),"UTF-8");
  assertTrue(g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));}
}
