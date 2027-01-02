package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
public class RemoteBuGuardTest{
 static String read(String r)throws Exception{for(String c:new String[]{r,"app/"+r,"../app/"+r}){File f=new File(c);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(r);return"";}
 @Test public void buGateOnlyAndroid11AndBelow(){
  assertFalse(RemoteWidgetProvider.pillAnimSupported(30));
  assertFalse(RemoteWidgetProvider.pillAnimSupported(29));
  assertTrue(RemoteWidgetProvider.pillAnimSupported(31));
  assertTrue(RemoteWidgetProvider.pillAnimSupported(35));
 }
 @Test public void buNoFloatActionsBelowGate()throws Exception{
  String s=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
  assertTrue(s.contains("pillAnimSupported(Build.VERSION.SDK_INT)"));
  int idx=0,count=0;
  while((idx=s.indexOf("setFloat",idx))>=0){count++;
   String before=s.substring(Math.max(0,idx-420),idx);
   assertTrue("setFloat ungated at "+idx,before.contains("pillAnimSupported"));
   idx+=8;}
  assertEquals(4,count);
  String g=read("build.gradle");
  assertTrue(g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));
 }
}
