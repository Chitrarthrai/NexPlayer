package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.lang.reflect.Field;import java.nio.file.*;import java.util.Arrays;
public class RemoteBzGuardTest{
 @Test public void githubIdentityNoSslCache()throws Exception{String i=new String(Files.readAllBytes(Paths.get("src/main/java/neel/nex/player/RemoteIdentityChunk.java")),"UTF-8");assertFalse(i.contains("SSL_CACHE"));assertFalse(i.contains("sslContextFor"));assertTrue(i.contains("new PinningTrust(pinSha256)"));}
 @Test public void dismissOnlyDismissesAndVersion()throws Exception{String n=new String(Files.readAllBytes(Paths.get("src/main/java/neel/nex/player/RemoteNotifyChunk.java")),"UTF-8");int a=n.indexOf("static void onDismissed");String d=n.substring(a,n.indexOf("}",a));assertTrue(d.contains("KEY_DISMISSED"));assertFalse(d.contains("wipeAll("));assertFalse(d.contains("forgetPin("));String g=new String(Files.readAllBytes(Paths.get("build.gradle")),"UTF-8");assertTrue(g.contains("versionCode 223"));assertTrue(g.contains("'8.2.23'"));}
}
