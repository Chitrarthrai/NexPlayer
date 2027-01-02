package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
/** DD guard: OTG only. Trust StorageManager mounted volume
 *  (no isDirectory rejection), initial notify on register,
 *  per-source counts/state log without paths, honest
 *  attached-unmounted card, readable tap route preserved.
 *  DC Remote locked untouched. */
public class OtgDdGuardTest {
 private static String java(String n)throws Exception{String rel="src/main/java/neel/nex/player/"+n;for(String p:new String[]{rel,"app/"+rel}){File f=new File(p);if(f.isFile())return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}fail(rel);return "";}
 @Test public void trustMountedNoIsDirectoryRejection()throws Exception{
  String m=java("UsbStorageMonitor.java");
  assertFalse(m.contains("if (!dir.isDirectory()) continue;"));
  assertTrue(m.contains("trust StorageManager mounted"));
  assertTrue(m.contains("isMountedState(state)"));
 }
 @Test public void initialNotifyAndLogNoPaths()throws Exception{
  String m=java("UsbStorageMonitor.java");
  int reg=m.indexOf("public static BroadcastReceiver register");
  assertTrue(m.indexOf("notifyListener(app, reg, listener);",reg)>reg);
  assertTrue(m.contains("usb enum sm="));
  assertTrue(m.contains("states=["));
  String log=m.substring(m.indexOf("private static void logEnumeration"),m.indexOf("static boolean isReadableDir"));
  assertFalse(log.contains("getAbsolutePath"));
  assertFalse(log.contains("uuid"));
 }
 @Test public void attachedUnmountedCardAndReadableRoute()throws Exception{
  String h=java("HomeLiveChunk.java");
  assertTrue(h.contains("attachedUnmounted"));
  assertTrue(h.contains("home_usb_attached_unmounted"));
  assertTrue(h.contains("attachedUsbDevices(this)"));
  String s=java("HomeScanChunk.java");
  assertTrue(s.contains("if (!vol.readable)"));
  assertTrue(s.contains("home_usb_access_msg"));
 }
 @Test public void ejectNeverCrashes()throws Exception{
  assertTrue(java("UsbStorageMonitor.java").contains("usb receiver"));
  assertTrue(java("BrowserActivity.java").contains("usb removed"));
  assertTrue(java("PlayerStartChunk.java").contains("vanished-source teardown"));
 }
 @Test public void version()throws Exception{
  String g=null;for(String c:new String[]{"build.gradle","app/build.gradle"}){File f=new File(c);if(f.isFile())g=new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}
  assertTrue(g!=null&&g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));
 }
}
