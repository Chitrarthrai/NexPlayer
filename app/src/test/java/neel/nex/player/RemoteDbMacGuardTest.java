package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteDbMacGuardTest{
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 @Test public void dc()throws Exception{
  // DC: MAC manual only, deep auto-learn removed.
  String w=read("src/main/java/neel/nex/player/RemoteWakeChunk.java");
  assertFalse(w.contains("learnMac"));assertFalse(w.contains("8443"));
  assertTrue(w.contains("parseMac"));assertTrue(w.contains("magicPacket"));
  String l=read("src/main/java/neel/nex/player/RemoteListChunk.java");
  assertFalse(l.contains("learnMac"));
  String u=read("src/main/java/neel/nex/player/RemoteUiChunk.java");
  assertFalse(u.contains("learnMac"));
  String g=read("build.gradle");assertTrue(g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));}}
