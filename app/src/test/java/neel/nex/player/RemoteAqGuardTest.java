package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AQ: exact showcase pattern/design/colours, dynamic no distortion. */
public class RemoteAqGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 private static final String[] KEYS={"warm_arcs","warm_dots","warm_blob","coral",
  "sage","ocean","lavender","charcoal"};
 @Test public void exactShowcaseAssetsAndVersion()throws Exception{
  String g=read("build.gradle");
  assertTrue(g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));
  for(String k:KEYS){
   File bg=new File("app/src/main/res/drawable-nodpi/widget_bg_"+k+".png");
   if(!bg.isFile())bg=new File("src/main/res/drawable-nodpi/widget_bg_"+k+".png");
   assertTrue(k,bg.isFile()&&bg.length()>50000);
   String info=read("src/main/res/xml/widget_nexremote_"+k+"_info.xml");
   assertTrue(info.contains("previewImage=\"@drawable/widget_preview_"+k+"\""));
   assertTrue(info.contains("previewLayout=\"@layout/widget_nexremote_"+k+"_compact\""));
   for(String suf:new String[]{"_compact"}){
    String l=read("src/main/res/layout/widget_nexremote_"+k+suf+".xml");
    assertTrue(l.contains("@drawable/widget_bg_"+k));
    assertTrue(l.contains("@drawable/ic_remote\""));
    assertFalse(l.contains("<View "));assertFalse(l.contains("<Button"));
   }
  }
 }
}
