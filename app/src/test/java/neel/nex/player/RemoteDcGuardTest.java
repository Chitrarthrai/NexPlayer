package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteDcGuardTest{
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 @Test public void dc()throws Exception{
  // DC sequencer: pending wake click coalesces, no flip.
  RemoteControlCore.PowerTapSequencer s=new RemoteControlCore.PowerTapSequencer();
  assertEquals(RemoteControlCore.PowerTapSequencer.Decision.SEND,s.tap(1L,true,0L));
  assertEquals(RemoteControlCore.PowerTapSequencer.Decision.COALESCE,s.tap(2L,true,100L));
  assertEquals(1,s.pendingCount());assertTrue(s.outstanding().targetOn);
  assertEquals(RemoteControlCore.PowerTapSequencer.Decision.DUPLICATE,s.tap(2L,true,200L));
  String u=read("src/main/java/neel/nex/player/RemoteUiChunk.java");
  assertTrue(u.contains("power-direct"));assertTrue(u.contains("escalatePowerWake"));
  assertTrue(u.contains("Decision.COALESCE"));
  assertFalse(u.contains("learnMac"));
  String l=read("src/main/java/neel/nex/player/RemoteListChunk.java");
  assertFalse(l.contains("learnMac"));
  String g=read("build.gradle");assertTrue(g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));}}
