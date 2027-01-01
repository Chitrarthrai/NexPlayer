package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
public class RemoteBvGuardTest{
 static String read(String r)throws Exception{for(String c:new String[]{r,"app/"+r,"../app/"+r}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(r);return"";}
 @Test public void bvQuietOpenNoWake()throws Exception{
  String a=read("src/main/java/neel/nex/player/RemoteActivity.java");
  // Pad open / onStart / onResume reconnects are quiet:
  // merely opening Remote never wakes a screen-off TV.
  // 3 pad/resume quiet sites; CI removed list Power.
  assertEquals(3,a.split("controller\\.connectQuiet\\(", -1).length-1);
  assertFalse(a.contains("controller.connect("));
  String g=read("src/main/java/neel/nex/player/RemoteGraceChunk.java");
  assertTrue(g.contains("c.connectQuiet(wanted)"));
  assertFalse(g.contains("c.connect(wanted)"));
  String u=read("src/main/java/neel/nex/player/RemoteUiChunk.java");
  // Wake stimulus on connect only for explicit-input
  // one-shot (direct) / non-quiet paths; quiet + probe
  // never wake. Explicit input still wakes fast.
  assertTrue(u.contains("if (!probeOnly && !quiet) wake(tv);"));
  assertTrue(u.contains("connectInternal(tv, false, true)"));
  assertTrue(u.contains("wakeAndReconnect(tv)"));
  assertTrue(u.contains("wakeRestartArmed"));
  String n=read("src/main/java/neel/nex/player/RemoteNotifyChunk.java");
  assertFalse(n.contains("connectDirect(tv)"));
  String gradle=read("build.gradle");
  assertTrue(gradle.contains("versionCode 223"));
  assertTrue(gradle.contains("'8.2.23'"));
 }
}
