package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 7.5.2 persistent Cast error funnel: entry format,
 *  redaction (no IPs/credentials), ring cap. Pure parts
 *  only; the filesDir append/read is Android-side. */
public class CastErrorLogTest {
    @Test public void formatCarriesVersionStageCode() {
        String entry = CastErrorLog.format(0L, "7.5.2 (code 136)",
                "loading", new CastError(
                        CastError.Code.E_RESOLVE_TIMEOUT,
                        "scheme=smb"));
        assertTrue(entry.contains("version=7.5.2 (code 136)"));
        assertTrue(entry.contains("stage=loading"));
        assertTrue(entry.contains("code=E_RESOLVE_TIMEOUT(13)"));
        assertTrue(entry.contains("  scheme=smb"));
    }

    @Test public void redactStripsIpsAndCredentials() {
        String out = CastErrorLog.redact(
                "smb://user:secret@192.168.1.5:445/share"
                        + " host 10.0.0.9 mac AA:BB:CC:DD:EE:FF"
                        + " password=hunter2");
        assertFalse(out.contains("192.168.1.5"));
        assertFalse(out.contains("10.0.0.9"));
        assertFalse(out.contains("AA:BB:CC:DD:EE:FF"));
        assertFalse(out.contains("secret"));
        assertFalse(out.contains("hunter2"));
    }

    @Test public void trimToCapKeepsNewestOnLineBoundary() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4000; i++)
            sb.append("2026-12-29 06:00:00 entry ").append(i)
                    .append('\n');
        String trimmed = CastErrorLog.trimToCap(sb.toString());
        assertTrue(trimmed.getBytes(
                java.nio.charset.StandardCharsets.UTF_8).length
                <= CastErrorLog.MAX_BYTES);
        assertTrue(trimmed.contains("entry 3999"));
        assertFalse(trimmed.contains("entry 0\n"));
        assertTrue(trimmed.startsWith("2026-"));
    }
}
