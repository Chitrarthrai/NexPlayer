package neel.nex.player;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import neel.nex.player.modules.host.ModuleHost;

public class AppBackupTest {
    private static final char[] PASS = "correct horse".toCharArray();

    private static void refused(byte[] d, char[] pass, String part) {
        try {
            BackupFile.read(d, pass);
            fail("should be refused");
        } catch (BackupFile.Problem e) {
            assertTrue(e.getMessage(), e.getMessage().contains(part));
        }
    }

    @Test public void plainAndLockedRoundTrip() throws Exception {
        String json = "{\"a\":\"\u00e9\u4e2d\"}";
        byte[] plain = BackupFile.write(json, null), locked = BackupFile.write(json, PASS);
        assertFalse(BackupFile.locked(plain));
        assertTrue(BackupFile.locked(locked));
        assertEquals(json, BackupFile.read(plain, null));
        assertEquals(json, BackupFile.read(locked, PASS));
    }

    @Test public void lockedFilesHideAndProtectTheirContent() throws Exception {
        byte[] d = BackupFile.write("{\"pass\":\"hunter2\"}", PASS);
        assertFalse(new String(d, "ISO-8859-1").contains("hunter2"));
        refused(d, null, "needs its password");
        refused(d, "wrong password".toCharArray(), "isn't right");
        // Any changed byte after the version: body, salt, iv or tag.
        for (int at : new int[]{8, 30, d.length - 1}) {
            byte[] bad = d.clone();
            bad[at] ^= 1;
            refused(bad, PASS, "isn't right");
        }
        assertFalse("two backups never look the same",
                Arrays.equals(d, BackupFile.write("{\"pass\":\"hunter2\"}", PASS)));
    }

    @Test public void otherFilesAreRefused() throws Exception {
        refused(null, null, "isn't a NexPlayer backup");
        refused(new byte[0], null, "isn't a NexPlayer backup");
        refused("PK\3\4 something else".getBytes(), null, "isn't a NexPlayer backup");
        refused(new byte[]{'N', 'X', 'B', 'K', 1, 0, 5, 5, 5}, null, "damaged");
        refused(new byte[]{'N', 'X', 'B', 'K', 2, 0, 5, 5, 5}, null, "newer NexPlayer");
        // A huge iteration count must fail at once, not hang.
        byte[] d = BackupFile.write("{}", PASS);
        d[22] = 0x7f;
        long t = System.nanoTime();
        refused(d, PASS, "isn't right");
        assertTrue(System.nanoTime() - t < 2_000_000_000L);
    }

    @Test public void zipBombStops() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(new byte[]{'N', 'X', 'B', 'K', 1, 0});
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(out)) {
            byte[] mb = new byte[1024 * 1024];
            for (int i = 0; i < 40; i++) gz.write(mb);
        }
        refused(out.toByteArray(), null, "damaged");
    }

    @Test public void onlyListedSettingsOfTheRightKind() {
        assertEquals("dark", AppBackup.setting(Prefs.KEY_THEME, "dark"));
        assertNull("module themes stay out", AppBackup.setting(Prefs.KEY_THEME, "module"));
        assertNull(AppBackup.setting(Prefs.KEY_THEME, true));
        assertEquals(true, AppBackup.setting(Prefs.KEY_HIDDEN_PRIVATE, true));
        assertNull(AppBackup.setting(Prefs.KEY_HIDDEN_PRIVATE, "true"));
        assertNull(AppBackup.setting(Prefs.KEY_SEEK_STEP, -5));
        // Never through a backup file:
        for (String k : new String[]{Prefs.KEY_CUSTOM_VLC, Prefs.KEY_VERBOSE, Prefs.KEY_FIRST_RUN,
                Prefs.KEY_HISTORY, "net_identity_nas", "servers_json"})
            assertNull(k, AppBackup.setting(k, "x"));
    }

    /** Found on a phone: a switch turned on after the backup stayed on. */
    @Test public void untouchedSettingsGoBackToTheirDefault() throws Exception {
        java.util.Map<String, Object> phone = new java.util.HashMap<>();
        phone.put(Prefs.KEY_SUB_SIZE, "large");
        phone.put(Prefs.KEY_THEME, "module");
        JSONObject saved = new JSONObject(AppBackup.settingsOut(phone).toString());
        java.util.Map<String, Object> in = AppBackup.settingsIn(saved);
        assertEquals("large", in.get(Prefs.KEY_SUB_SIZE));
        assertTrue(in.containsKey(Prefs.KEY_SUB_BOLD));
        assertNull(in.get(Prefs.KEY_SUB_BOLD));
        assertFalse("a module theme isn't a default", in.containsKey(Prefs.KEY_THEME));
    }

    @Test public void settingsABackupDoesNotKnowAreLeftAlone() throws Exception {
        assertTrue(AppBackup.settingsIn(new JSONObject("{}")).isEmpty());
        assertTrue("only listed settings", AppBackup.settingsIn(
                new JSONObject("{\"defaults\":[\"smb_pass\",5,null]}")).isEmpty());
        assertTrue("a bad value isn't a default", AppBackup.settingsIn(new JSONObject(
                "{\"sub_x\":1,\"" + Prefs.KEY_SUB_BOLD + "\":\"x\",\"defaults\":[\""
                        + Prefs.KEY_SUB_BOLD + "\"]}")).isEmpty());
    }

    @Test public void newerHistoryWinsAndNothingIsLost() throws Exception {
        JSONObject have = new JSONObject("{\"/a\":{\"pos\":5,\"updated\":100},"
                + "\"/b\":{\"pos\":5,\"updated\":100},\"/mine\":{\"pos\":1,\"updated\":1}}");
        JSONObject in = new JSONObject("{\"/a\":{\"pos\":9,\"dur\":20,\"updated\":200,\"x\":1},"
                + "\"/b\":{\"pos\":9,\"updated\":50},\"/new\":{\"pos\":-3,\"updated\":99999},"
                + "\"/bad\":7}");
        JSONObject out = AppBackup.mergeNewest(have, in, 1000, true);
        assertEquals(9, out.getJSONObject("/a").getLong("pos"));
        assertFalse(out.getJSONObject("/a").has("x"));
        assertEquals(5, out.getJSONObject("/b").getLong("pos"));
        assertTrue(out.has("/mine"));
        assertEquals(0, out.getJSONObject("/new").getLong("pos"));
        assertEquals("future time counts as now", 1000, out.getJSONObject("/new").getLong("updated"));
        assertFalse(out.has("/bad"));
    }

    @Test public void favoritesAndFoldersAreAdded() throws Exception {
        assertEquals(Arrays.asList("b", "a", "c"), AppBackup.mergeList(
                Arrays.asList("b", "a"), new JSONArray("[\"a\",\"c\",\"\"]")));
        JSONObject o = AppBackup.mergeMissing(new JSONObject("{\"/f\":\"Mine\"}"),
                new JSONObject("{\"/f\":\"Theirs\",\"/g\":\"English\",\"/h\":4}"));
        assertEquals("Mine", o.getString("/f"));
        assertEquals("English", o.getString("/g"));
        assertFalse(o.has("/h"));
        assertEquals(1, AppBackup.logins(new JSONArray("[{\"host\":\"nas\",\"user\":\"u\",\"pass\":\"p\"},"
                + "{\"host\":\"\",\"user\":\"u\",\"pass\":\"p\"},{\"host\":\"n\",\"user\":\"u\"},3]")).size());
    }

    @Test public void unofficialModulesGetNothing() {
        HostBridge b = new HostBridge("x", Arrays.asList("app-backup"), false);
        Set<String> all = new HashSet<>(Arrays.asList(ModuleHost.BACKUP_LOGINS));
        assertNull(b.createBackup(null, all, null, PASS));
        assertNotNull(b.openBackup(null, new byte[9], null).error);
        assertNotNull(b.restoreBackup(null, new byte[9], null, all));
    }

    @Test public void openSaysWhatIsInside() throws Exception {
        byte[] d = BackupFile.write("{\"created\":5,\"app\":\"7.6.0\",\"modules\":\"{}\","
                + "\"parts\":{\"settings\":{}}}", PASS);
        ModuleHost.BackupInfo shut = AppBackup.open(d, null);
        assertTrue(shut.locked);
        assertNotNull(shut.error);
        ModuleHost.BackupInfo i = AppBackup.open(d, PASS);
        assertNull(i.error);
        assertTrue(i.parts.contains("settings"));
        assertEquals("{}", i.moduleData);
        assertNotNull(AppBackup.open(BackupFile.write("[]", null), null).error);
    }
}
