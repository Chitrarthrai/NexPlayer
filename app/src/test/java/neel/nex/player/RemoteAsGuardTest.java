package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AS: pattern visible + wave proportion at placed aspect. */
public class RemoteAsGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 @Test public void proportionalExactAspectAllNine()throws Exception{
  String g=read("build.gradle");
  assertTrue(g.contains("versionCode 223"));assertTrue(g.contains("'8.2.23'"));
  String chunk=read("src/main/java/neel/nex/player/RemoteWidgetBgChunk.java");
  // Full design into exact placed rect: no crop, no anchored
  // height-only scale that pushed pattern/wave out of shape.
  assertTrue(chunk.contains("new RectF(0, 0, w, h)"));
  assertFalse(chunk.contains("w - sw"));
  String prov=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
  // Correct orientation size pair from widget options.
  assertTrue(prov.contains("OPTION_APPWIDGET_MAX_WIDTH"));
  assertTrue(prov.contains("OPTION_APPWIDGET_MAX_HEIGHT"));
  assertTrue(prov.contains("ORIENTATION_LANDSCAPE"));
  String[] keys={"warm_arcs","warm_dots","warm_blob","coral","sage","ocean","lavender","charcoal"};
  for(String k:keys)for(String suf:new String[]{"_compact"}){
   String l=read("src/main/res/layout/widget_nexremote_"+k+suf+".xml");
   assertTrue(l.contains("widgetNexRemoteBg"));
   // fitXY: launcher can never centre-crop pattern away.
   assertTrue(l.contains("android:scaleType=\"fitXY\""));
   assertFalse(l.contains("centerCrop"));
  }
 }
}
