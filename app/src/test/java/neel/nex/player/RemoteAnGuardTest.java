package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** AN warm widget redesign guard. */
public class RemoteAnGuardTest{
 private static String read(String rel)throws Exception{for(String c:new String[]{rel,"app/"+rel,"../app/"+rel}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 @Test public void smallTopLeftIconLowWave()throws Exception{
  String l=read("src/main/res/layout/widget_nexremote_warm_arcs_compact.xml");
  assertTrue(l.contains("android:layout_width=\"16dp\" android:layout_height=\"16dp\""));
  assertFalse(l.contains("warm_tile"));assertFalse(l.contains("52dp"));
  // AO: wave baked into background, no separate wave ImageView.
  assertFalse(l.contains("warm_wave"));
  assertFalse(l.contains("120dp"));assertFalse(l.contains("44dp"));
  assertTrue(l.contains("paddingBottom=\"10dp\""));
  assertFalse(l.contains("<View "));assertFalse(l.contains("chevron"));
 }
}
