package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AW: full-bleed baked frost, narrower fixed widget. */
public class RemoteAwGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 @Test public void aw()throws Exception{
  String g=read("build.gradle");
  assertTrue(g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));
  String b=read("src/main/java/neel/nex/player/RemoteWidgetBgChunk.java");
  assertTrue(b.contains("overscan 2%"));assertTrue(b.contains("-ox, -oy, w + ox, h + oy"));
  for(String k:new String[]{"_warm_arcs","_warm_dots","_warm_blob","_coral","_sage","_ocean","_lavender","_charcoal"}){
   String i=read("src/main/res/xml/widget_nexremote"+k+"_info.xml");
   assertTrue(i.contains("minWidth=\"95dp\""));assertTrue(i.contains("maxResizeWidth=\"95dp\""));
   assertTrue(i.contains("resizeMode=\"none\""));
  }
 }
}
