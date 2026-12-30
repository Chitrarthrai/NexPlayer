package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AU: 8 frosted designs only, clean picker, no classic/dead code. */
public class RemoteAuGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 private static boolean exists(String rel){for(String c:new String[]{rel,"app/"+rel,"../app/"+rel})if(new File(c).isFile())return true;return false;}
 @Test public void eightFrostedCleanPicker()throws Exception{
  String g=read("build.gradle");
  assertTrue(g.contains("versionCode 177"));assertTrue(g.contains("'7.9.5'"));
  String s=read("src/main/res/values/strings.xml");
  assertFalse(s.contains("Classic"));assertTrue(s.contains(">Warm Arcs<"));
  assertTrue(s.contains(">Saved TV<"));assertFalse(s.contains("Open NexRemote for a saved TV"));
  String m=read("src/main/AndroidManifest.xml");
  assertFalse(m.contains("\".RemoteWidgetProvider\""));
  assertFalse(exists("src/main/res/xml/widget_nexremote_info.xml"));
  assertFalse(exists("src/main/res/layout/widget_nexremote_compact.xml"));
  assertFalse(exists("src/main/res/drawable/widget_nexremote_inner.xml"));
  for(String k:new String[]{"_warm_arcs","_warm_dots","_warm_blob","_coral","_sage","_ocean","_lavender","_charcoal"}){
   String i=read("src/main/res/xml/widget_nexremote"+k+"_info.xml");
   assertTrue(i.contains("targetCellWidth=\"2\""));assertTrue(i.contains("targetCellHeight=\"1\""));
   assertTrue(i.contains("resizeMode=\"none\""));
   assertTrue(i.contains("previewLayout=\"@layout/widget_nexremote"+k+"_compact\""));
   assertTrue(i.contains("initialLayout=\"@layout/widget_nexremote"+k+"_compact\""));
   assertTrue(i.contains("description=\"@string/widget_nexremote_desc\""));
   String l=read("src/main/res/layout/widget_nexremote"+k+"_compact.xml");
   assertTrue(l.contains("layout_marginStart=\"10dp\""));
   assertTrue(l.contains("paddingBottom=\"10dp\""));
   assertFalse(exists("src/main/res/layout/widget_nexremote"+k+"_large.xml"));
  }
  String bg=read("src/main/java/neel/nex/player/RemoteWidgetBgChunk.java");
  assertFalse(bg.contains("originalColor"));
 }
}
