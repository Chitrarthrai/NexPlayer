package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AK widget smaller + resizable guard. */
public class RemoteAkGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 @Test public void smallerResizableBothWays()throws Exception{
  String i=read("src/main/res/xml/widget_nexremote_warm_arcs_info.xml");
  assertTrue(i.contains("minWidth=\"95dp\""));assertTrue(i.contains("minHeight=\"40dp\""));
  assertTrue(i.contains("targetCellWidth=\"2\""));assertTrue(i.contains("targetCellHeight=\"1\""));
  assertTrue(i.contains("minResizeWidth=\"95dp\""));assertTrue(i.contains("minResizeHeight=\"40dp\""));
  assertTrue(i.contains("resizeMode=\"none\""));
  String p=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
  assertTrue(p.contains("onAppWidgetOptionsChanged"));
  String l=read("src/main/res/layout/widget_nexremote_warm_arcs_compact.xml");
  assertTrue(l.contains("widgetNexRemoteTitle"));
  assertTrue(l.contains("gravity=\"center_vertical\""));
 }
}
