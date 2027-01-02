package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteCxGuardTest{
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 @Test public void dc()throws Exception{
  String s=read("src/main/java/neel/nex/player/RemoteSessionChunk.java");
  int cfg=s.indexOf("sendLocked(configureMessage(active)");
  int act=s.indexOf("sendLocked(setActiveMessage(active)",cfg);
  assertTrue(cfg>=0&&act>cfg);
  String w=read("src/main/java/neel/nex/player/RemoteWakeChunk.java");
  assertFalse(w.contains("learnMac"));assertFalse(w.contains("eureka"));
  String store=read("src/main/java/neel/nex/player/RemoteStoreChunk.java");
  assertTrue(store.contains("(samePin || sameHost)"));
  String g=read("build.gradle");assertTrue(g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));}}
