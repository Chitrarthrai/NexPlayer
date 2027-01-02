package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
/** BB: cast fullscreen, Keep Screen Lit, video icon only. */
public class CastBbGuardTest {
 private static String read(String p) throws Exception {
  return new String(Files.readAllBytes(Paths.get(p)), StandardCharsets.UTF_8); }
 @Test public void fullscreenHidesBars() throws Exception {
  String ui = read("src/main/java/neel/nex/player/PlayerCastUi.java");
  assertTrue(ui.contains("BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE"));
  assertTrue(ui.contains("c.hide(androidx.core.view.WindowInsetsCompat"));
  assertFalse(ui.contains("c.show(androidx.core.view.WindowInsetsCompat"));
 }
 @Test public void keepLitToggleDefaultOff() throws Exception {
  String prefs = read("src/main/java/neel/nex/player/Prefs.java");
  assertTrue(prefs.contains("safeBoolean(sp, KEY_CAST_KEEP_LIT, false)"));
  String ui = read("src/main/java/neel/nex/player/PlayerCastUi.java");
  assertTrue(ui.contains("R.string.cast_keep_screen_lit"));
  String chunk = read("src/main/java/neel/nex/player/CastKeepLitChunk.java");
  assertTrue(chunk.contains("FLAG_KEEP_SCREEN_ON"));
  String mode = read("src/main/java/neel/nex/player/PlayerCastMode.java");
  assertTrue(mode.contains("if (CastKeepLitChunk.on(PlayerCastMode.this.activity)) return;"));
 }
 @Test public void rectangleVideoIconOnly() throws Exception {
  String ui = read("src/main/java/neel/nex/player/PlayerCastUi.java");
  assertTrue(ui.contains("r.glyph.setImageResource(R.drawable.ic_video)"));
  assertFalse(ui.contains("CastIconChunk.apply(r.glyph"));
  String mode = read("src/main/java/neel/nex/player/PlayerCastMode.java");
  assertTrue(mode.contains("applyStage(s.stage, castIcon, null,"));
 }
 @Test public void versionIs803() throws Exception {
  String g = read("build.gradle");
  assertTrue(g.contains("versionCode 230"));
  assertTrue(g.contains("'8.2.30'"));
 }
}
