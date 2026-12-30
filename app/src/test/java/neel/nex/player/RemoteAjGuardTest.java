package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AJ NexRemote widget guard. */
public class RemoteAjGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 @Test public void widgetShapeAndTap()throws Exception{
  String l=read("src/main/res/layout/widget_nexremote_warm_arcs_compact.xml");
  assertTrue(l.contains("widget_bg_warm_arcs"));assertTrue(l.contains("gravity=\"center_vertical\""));assertFalse(l.contains("<Button"));
  String p=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
  assertTrue(p.contains("FLAG_IMMUTABLE"));assertTrue(p.contains("hostTag"));
  assertFalse(p.contains("startForeground"));
 }
 @Test public void configModesAndRedirect()throws Exception{
  String c=read("src/main/java/neel/nex/player/RemoteWidgetConfigActivity.java");
  assertTrue(c.contains("remoteTabShown"));assertTrue(c.contains("askEnable"));
  assertTrue(c.contains("RemoteStoreChunk.list"));assertTrue(c.contains("openPad"));
  String a=read("src/main/java/neel/nex/player/RemoteActivity.java");
  assertTrue(a.contains("EXTRA_WIDGET_TV_TAG"));assertTrue(a.contains("onNewIntent"));
  String m=read("src/main/AndroidManifest.xml");
  assertTrue(m.contains("APPWIDGET_CONFIGURE"));assertTrue(m.contains("APPWIDGET_UPDATE"));
  String info=read("src/main/res/xml/widget_nexremote_warm_arcs_info.xml");
  assertTrue(info.contains("targetCellWidth=\"2\""));assertTrue(info.contains("minWidth=\"95dp\""));
 }
}
