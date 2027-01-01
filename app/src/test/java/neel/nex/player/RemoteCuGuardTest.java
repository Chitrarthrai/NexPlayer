package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteCuGuardTest{
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 @Test public void cu()throws Exception{
  String pad=read("src/main/java/neel/nex/player/RemotePadChunk.java");
  assertTrue(pad.contains("scheduleMirror()"));assertTrue(pad.contains("90L"));assertTrue(pad.contains("flushMirror();"));
  String w=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
  assertTrue(w.contains("setChronometer"));assertTrue(w.contains("widgetNexRemoteTimerText"));assertFalse(w.contains("seenFadeAttempts"));assertFalse(w.contains("BG_CACHE"));
  for(String f:new String[]{"coral","sage","ocean","lavender","charcoal","warm_arcs","warm_dots","warm_blob"}){
   String l=read("src/main/res/layout/widget_nexremote_"+f+"_compact.xml");
   assertTrue(l.contains("<Chronometer"));assertTrue(l.contains("widgetNexRemoteTimerText"));}
  String g=read("build.gradle");assertTrue(g.contains("versionCode 223"));assertTrue(g.contains("'8.2.23'"));}}
