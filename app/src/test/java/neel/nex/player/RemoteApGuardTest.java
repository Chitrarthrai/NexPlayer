package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AP: dynamic size buckets, no clipped TV-name baseline. */
public class RemoteApGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 @Test public void compactAllEight()throws Exception{
  String p=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
  assertTrue(p.contains("STYLE_LAYOUTS"));
  assertTrue(p.contains("onAppWidgetOptionsChanged"));
  for(String k:new String[]{"warm_arcs","warm_dots","warm_blob","coral","sage","ocean","lavender","charcoal"}){
   for(String s:new String[]{"_compact"}){
    String l=read("src/main/res/layout/widget_nexremote_"+k+s+".xml");
    assertTrue(l.contains("@drawable/widget_bg_"+k));
    assertTrue(l.contains("includeFontPadding=\"true\""));
    assertFalse(l.contains("<View "));
   }
   String c=read("src/main/res/layout/widget_nexremote_"+k+"_compact.xml");
   assertTrue(c.contains("paddingTop=\"8dp\""));
   assertTrue(c.contains("android:textSize=\"13sp\""));
  }
 }
}
