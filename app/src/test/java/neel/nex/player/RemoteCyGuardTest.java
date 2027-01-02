package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteCyGuardTest{
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 @Test public void dc()throws Exception{
  String w=read("src/main/java/neel/nex/player/RemoteWakeChunk.java");
  assertFalse(w.contains("learnMac"));
  String u=read("src/main/java/neel/nex/player/RemoteUiChunk.java");
  assertTrue(u.contains("explicitPressGate"));assertTrue(u.contains("sessionTryWrite"));
  assertTrue(u.contains("wakeStimulus(tv)"));assertTrue(u.contains("wakeAndReconnect(tv);"));
  String n=read("src/main/java/neel/nex/player/RemoteNotifyChunk.java");
  assertTrue(n.contains("explicitPressNeedsBurstLocks"));
  String g=read("build.gradle");assertTrue(g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));}}
