package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AR: exact-size bitmap backgrounds, no nine-patch shift. */
public class RemoteArGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 @Test public void exactSizeBitmapAllNine()throws Exception{
  String g=read("build.gradle");
  assertTrue(g.contains("versionCode 223"));assertTrue(g.contains("'8.2.23'"));
  String chunk=read("src/main/java/neel/nex/player/RemoteWidgetBgChunk.java");
  assertTrue(chunk.contains("1_200_000"));assertTrue(chunk.contains("full design into the exact placed rect"));
  String prov=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
  assertTrue(prov.contains("setImageViewBitmap(R.id.widgetNexRemoteBg"));
  String[] keys={"warm_arcs","warm_dots","warm_blob","coral","sage","ocean","lavender","charcoal"};
  for(String k:keys)for(String suf:new String[]{"_compact"}){
   String l=read("src/main/res/layout/widget_nexremote_"+k+suf+".xml");
   assertTrue(l.contains("widgetNexRemoteBg"));assertFalse(l.contains(".9"));
   assertFalse(l.contains("layout_marginEnd=\"56dp\""));
  }
  File[] nine=new File("app/src/main/res/drawable-xxxhdpi").listFiles((d,n)->n.startsWith("widget_bg_")&&n.endsWith(".9.png"));
  if(nine==null)nine=new File("src/main/res/drawable-xxxhdpi").listFiles((d,n)->n.startsWith("widget_bg_")&&n.endsWith(".9.png"));
  assertTrue(nine==null||nine.length==0);
 }
}
