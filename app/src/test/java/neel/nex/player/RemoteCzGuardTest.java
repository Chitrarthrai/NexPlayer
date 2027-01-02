package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteCzGuardTest{
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 @Test public void dc()throws Exception{
  String w=read("src/main/java/neel/nex/player/RemoteWakeChunk.java");
  assertFalse(w.contains("eureka"));
  String sess=read("src/main/java/neel/nex/player/RemoteSessionChunk.java");
  assertTrue(sess.contains("onInbound"));
  String u=read("src/main/java/neel/nex/player/RemoteUiChunk.java");
  assertTrue(u.contains("core.noteInbound(nowMs())"));
  assertTrue(u.contains("return sessionLive(s);"));
  assertTrue(u.contains("queueFallback.run();"));
  String n=read("src/main/java/neel/nex/player/RemoteNotifyChunk.java");
  assertTrue(n.contains("LOCK_BURST_MS = 75_000L"));
  String g=read("build.gradle");assertTrue(g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));}}
