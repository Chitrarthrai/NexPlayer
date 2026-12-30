package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AL two widget options guard. */
public class RemoteAlGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 @Test public void twoOptionsFixedCorners()throws Exception{
  String m=read("src/main/AndroidManifest.xml");
  assertTrue(m.contains("RemoteWidgetConfigActivity"));assertTrue(m.contains("RemoteWidgetWarmProvider"));
  assertFalse(m.contains("\".RemoteWidgetProvider\""));assertTrue(m.contains("widget_nexremote_warm_arcs_info"));
  String info=read("src/main/res/xml/widget_nexremote_warm_arcs_info.xml");
  assertTrue(info.contains("resizeMode=\"none\""));
  assertTrue(info.contains("RemoteWidgetConfigActivity"));
 }
 @Test public void warmConceptPaletteNoArrow()throws Exception{
  String l=read("src/main/res/layout/widget_nexremote_warm_arcs_compact.xml");
  assertTrue(l.contains("@drawable/ic_remote\""));assertTrue(l.contains("ic_remote_tv"));
  assertTrue(l.contains("#4A2E20"));assertFalse(l.contains("chevron"));
  assertFalse(l.contains("<Button"));
  // AO: palette/pattern/wave baked into one nine-patch background.
  assertTrue(l.contains("@drawable/widget_bg_warm_arcs"));
  assertTrue(l.contains("#7A3B1E"));assertFalse(l.contains("warm_tile"));
  String p=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
  assertTrue(p.contains("styleOf"));assertTrue(p.contains("RemoteWidgetWarmProvider.class"));
 }
}
