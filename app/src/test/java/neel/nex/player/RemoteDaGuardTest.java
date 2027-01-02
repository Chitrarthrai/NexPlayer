package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteDaGuardTest{
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 @Test public void dc()throws Exception{
  String u=read("src/main/java/neel/nex/player/RemoteUiChunk.java");
  assertTrue(u.contains("admitPowerTap"));assertTrue(u.contains("power-direct"));
  String l=read("src/main/java/neel/nex/player/RemoteListChunk.java");
  assertFalse(l.contains("learnMac"));assertFalse(l.contains("remote_mac_detecting"));
  String s=read("src/main/res/values/strings_remote.xml");
  assertTrue(s.contains("Enter the TV"));assertFalse(s.contains("detects the TV"));
  String g=read("build.gradle");assertTrue(g.contains("versionCode 230"));assertTrue(g.contains("'8.2.30'"));}}
