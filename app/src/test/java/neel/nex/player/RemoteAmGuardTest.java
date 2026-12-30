package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AM warm widget Can't-load fix guard. */
public class RemoteAmGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 @Test public void warmLayoutRemoteViewsSupportedOnly()throws Exception{
  String l=read("src/main/res/layout/widget_nexremote_warm_arcs_compact.xml");
  // Plain View is not a RemoteViews-supported widget class.
  assertFalse(l.contains("<View "));assertFalse(l.contains("<Button"));
  assertTrue(l.contains("<FrameLayout"));assertTrue(l.contains("<LinearLayout"));
  assertTrue(l.contains("<ImageView"));assertTrue(l.contains("<TextView"));
  assertTrue(l.contains("@drawable/ic_remote\""));assertFalse(l.contains("chevron"));
  // AO: single baked nine-patch background, no layered wave view.
  assertTrue(l.contains("@drawable/widget_bg_warm_arcs"));
  assertTrue(new File("src/main/res/drawable-nodpi/widget_bg_warm_arcs.png").isFile()
   || new File("app/src/main/res/drawable-nodpi/widget_bg_warm_arcs.png").isFile());
 }
}
