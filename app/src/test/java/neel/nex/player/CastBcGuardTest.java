package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
/** BC: cast bars hidden initially/black/unlock, no tap needed. */
public class CastBcGuardTest {
 private static String read(String p) throws Exception {
  return new String(Files.readAllBytes(Paths.get(p)), StandardCharsets.UTF_8); }
 @Test public void castNeverShowsBars() throws Exception {
  String r = read("src/main/java/neel/nex/player/PlayerReturnChunk.java");
  assertTrue(r.contains("castMode.hideBars()"));
  assertTrue(r.contains("PlayerCastUi.seamlessBars(this,"));
  assertFalse(r.contains("if (castMode != null || castReopen) {\n            showSystemUi();"));
  assertTrue(r.contains("onWindowFocusChanged"));
 }
 @Test public void hideOnBlackAndPrepare() throws Exception {
  String m = read("src/main/java/neel/nex/player/PlayerCastMode.java");
  assertTrue(m.contains("seamlessBars(); // BC over black"));
  assertTrue(m.contains("root.post(this::seamlessBars)"));
  assertTrue(m.contains("void hideBars()"));
 }
 @Test public void versionIs804() throws Exception {
  String g = read("build.gradle");
  assertTrue(g.contains("versionCode 230"));
  assertTrue(g.contains("'8.2.30'"));
 }
}
