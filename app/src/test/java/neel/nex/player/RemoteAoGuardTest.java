package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AO: 8 showcase widget designs, exact picker previews. */
public class RemoteAoGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 private static boolean exists(String rel){return new File(rel).isFile()||new File("app/"+rel).isFile();}
 private static final String[] KEYS={"warm_arcs","warm_dots","warm_blob","coral",
  "sage","ocean","lavender","charcoal"};
 @Test public void eightDesignsExactPreviews()throws Exception{
  String m=read("src/main/AndroidManifest.xml");
  for(String k:KEYS){
   String info=read("src/main/res/xml/widget_nexremote_"+k+"_info.xml");
   assertTrue(info.contains("previewImage=\"@drawable/widget_preview_"+k+"\""));
   assertTrue(info.contains("previewLayout=\"@layout/widget_nexremote_"+k+"_compact\""));
   assertTrue(info.contains("resizeMode=\"none\""));
   assertTrue(info.contains("RemoteWidgetConfigActivity"));
   String l=read("src/main/res/layout/widget_nexremote_"+k+"_compact.xml");
   assertTrue(l.contains("@drawable/widget_bg_"+k));
   assertTrue(l.contains("@drawable/ic_remote\""));
   assertFalse(l.contains("<View "));assertFalse(l.contains("<Button"));
   assertFalse(l.contains("chevron"));
   assertTrue(exists("src/main/res/drawable-nodpi/widget_bg_"+k+".png"));
   assertTrue(exists("src/main/res/drawable-nodpi/widget_preview_"+k+".png"));
   assertTrue(m.contains("widget_nexremote_"+k+"_info"));
  }
  // AU: original inner-box widget removed.
  assertFalse(m.contains("\".RemoteWidgetProvider\""));
  String p=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
  assertTrue(p.contains("STYLE_LAYOUTS"));assertTrue(p.contains("styleOf"));
 }
}
