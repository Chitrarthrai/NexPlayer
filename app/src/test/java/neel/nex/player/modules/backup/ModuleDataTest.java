package neel.nex.player.modules.backup;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

public class ModuleDataTest {
    private static final String DAY = "{\"s\":{\"show\":{\"n\":\"Show\",\"t\":100,\"e\":[\"1\"],\"f\":[]}}}";

    @Test public void secretsAndUnknownEntriesStayOut() {
        assertTrue(ModuleData.accepts(ModuleData.SUBTITLES, "language", "en"));
        for (String k : new String[]{"api_key_sealed", "password_sealed", "token_sealed", "username"})
            assertFalse(k, ModuleData.accepts(ModuleData.SUBTITLES, k, "en"));
        assertFalse(ModuleData.accepts("nexplayer_logins", "servers_json", "[]"));
        assertTrue(ModuleData.accepts(ModuleData.FEATURES, "module_features_neel.nex.dlna", "a=1;b=0"));
        assertFalse(ModuleData.accepts(ModuleData.FEATURES, "module_features_x.y", "a=2"));
        assertTrue(ModuleData.accepts(ModuleData.STATS, "d20000", DAY));
        assertFalse(ModuleData.accepts(ModuleData.STATS, "d20000", "{}"));
    }

    @Test public void restoringTwiceCountsNothingTwice() throws Exception {
        assertEquals(new JSONObject(DAY).toString(),
                new JSONObject(ModuleData.joinDay(DAY, DAY)).toString());
        String other = "{\"s\":{\"show\":{\"n\":\"Show\",\"t\":300,\"e\":[\"2\"],\"f\":[\"2\"]},"
                + "\"b\":{\"n\":\"B\",\"t\":5,\"e\":[],\"f\":[]}}}";
        JSONObject s = new JSONObject(ModuleData.joinDay(DAY, other)).getJSONObject("s");
        assertEquals(300, s.getJSONObject("show").getLong("t"));
        assertEquals(2, s.getJSONObject("show").getJSONArray("e").length());
        assertTrue(s.has("b"));
    }

    @Test public void skipTimesAlreadySetStay() throws Exception {
        Map<String, String> have = new HashMap<>(Collections.singletonMap("k", "{\"mine\":1}"));
        JSONObject in = new JSONObject().put("k", "{\"theirs\":1}").put("n", "{\"new\":1}").put("x", "no json");
        Map<String, String> out = ModuleData.changes(ModuleData.SKIP, have, in);
        assertEquals(Collections.singletonMap("n", "{\"new\":1}"), out);
    }

    @Test public void passwords() {
        assertNull(Parts.passwordProblem("", "", false));
        assertNotNull(Parts.passwordProblem("", "", true));
        assertNotNull(Parts.passwordProblem("short", "short", false));
        assertNotNull(Parts.passwordProblem("long enough", "long enougH", true));
        assertNull(Parts.passwordProblem("long enough", "long enough", true));
        assertTrue(Parts.fileName(0).matches("NexPlayer-\\d{4}-\\d\\d-\\d\\d\\.nxbackup"));
    }
}
