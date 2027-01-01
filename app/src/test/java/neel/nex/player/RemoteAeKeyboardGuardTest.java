package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * AE+AF keyboard guards. AE: Crunchyroll (real
 * InputConnection) dropped every edit while YouTube/Google
 * (no InputConnection, synthesised keys) worked because
 * counters were read from inbound batch_edit (21, stale 1/1)
 * instead of key_inject/show_request (20/22, live).
 * AF: sending the full field every keystroke multiplied
 * text on device (k, then ki inserted) — the TV inserts
 * the batch value at the edit range, so only the inserted
 * diff travels, at start=end=insertion offset in the old
 * field, with DEL/DPAD for deletes and cursor moves.
 */
public class RemoteAeKeyboardGuardTest {

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../app/" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    private static byte[] keyInjectFrame() {
        RemotePbChunk.Writer status = new RemotePbChunk.Writer()
                .varint(1, 42)              // counter_field
                .string(2, "naruto")        // value
                .varint(3, 2)               // selection start
                .varint(4, 5)               // selection end
                .string(6, "Password");     // label
        RemotePbChunk.Writer app = new RemotePbChunk.Writer()
                .varint(1, 7)               // ime counter
                .string(12, "com.crunchyroll.crunchyroid");
        return new RemotePbChunk.Writer()
                .message(20, new RemotePbChunk.Writer()
                        .message(1, app).message(2, status))
                .toBytes();
    }

    @Test public void liveCountersFromKeyInject() {
        List<RemotePbChunk.Field> outer =
                RemotePbChunk.parse(keyInjectFrame());
        RemoteSessionChunk.ImeFieldState st =
                RemoteSessionChunk.parseImeKeyInject(
                        RemotePbChunk.find(outer, 20).sub());
        assertTrue(st.hasImeCounter);
        assertEquals(7, st.imeCounter);
        assertTrue(st.hasFieldCounter);
        assertEquals(42, st.fieldCounter);
        assertEquals("naruto", st.text);
        assertEquals(2, st.selStart);
        assertEquals(5, st.selEnd);
        assertEquals("Password", st.label);
        assertTrue(RemoteSessionChunk.isPasswordLabel(st.label));
    }

    @Test public void fieldCounterZeroIsLive() {
        // YouTube: no InputConnection -> counter_field 0 is a
        // real live value, not "no counters seen".
        RemotePbChunk.Writer status = new RemotePbChunk.Writer()
                .varint(1, 0).string(2, "");
        byte[] frame = new RemotePbChunk.Writer()
                .message(22, new RemotePbChunk.Writer()
                        .message(2, status))
                .toBytes();
        List<RemotePbChunk.Field> outer =
                RemotePbChunk.parse(frame);
        RemoteSessionChunk.ImeFieldState st =
                RemoteSessionChunk.parseImeShowRequest(
                        RemotePbChunk.find(outer, 22).sub());
        assertTrue(st.hasFieldCounter);
        assertEquals(0, st.fieldCounter);
        assertFalse(st.hasImeCounter);
    }

    @Test public void diffInsertAtOldFieldOffset() {
        // Append "i" to "k": value is only "i", range is the
        // insertion point in the OLD field (1,1) — never the
        // full "ki" (that multiplied to "kki" on device).
        byte[] msg = RemoteSessionChunk.textMessage(
                "i", 1, 1, 7, 42);
        List<RemotePbChunk.Field> outer =
                RemotePbChunk.parse(msg);
        List<RemotePbChunk.Field> batch =
                RemotePbChunk.find(outer, 21).sub();
        assertEquals(7, RemotePbChunk.find(batch, 1).num);
        assertEquals(42, RemotePbChunk.find(batch, 2).num);
        List<RemotePbChunk.Field> edit =
                RemotePbChunk.find(batch, 3).sub();
        assertEquals(1, RemotePbChunk.find(edit, 1).num);
        List<RemotePbChunk.Field> field =
                RemotePbChunk.find(edit, 2).sub();
        assertEquals(1, RemotePbChunk.find(field, 1).num);
        assertEquals(1, RemotePbChunk.find(field, 2).num);
        assertEquals("i",
                RemotePbChunk.find(field, 3).str());
        // Offset may exceed the diff length (append to a
        // long field): it must not clamp to diff length.
        byte[] append = RemoteSessionChunk.textMessage(
                "x", 100, 100, 7, 42);
        List<RemotePbChunk.Field> afield = RemotePbChunk.find(
                RemotePbChunk.find(RemotePbChunk.find(
                        RemotePbChunk.parse(append), 21).sub(),
                        3).sub(), 2).sub();
        assertEquals(100, RemotePbChunk.find(afield, 1).num);
        assertEquals(100, RemotePbChunk.find(afield, 2).num);
    }

    @Test public void selectionClampsAndOrders() {
        int[] a = RemoteSessionChunk.clampSelection(6, 99, -1);
        assertEquals(0, a[0]);
        assertEquals(6, a[1]);
        int[] b = RemoteSessionChunk.clampSelection(6, 5, 2);
        assertEquals(2, b[0]);
        assertEquals(5, b[1]);
    }

    @Test public void queuedDiffsCoalesceContiguousAppend() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        // Type k, i, k while down: diffs at 0,1,2 coalesce
        // into one "kik" insert at 0 — never "kkik" style
        // multiplication, never latest-wins dropping keys.
        assertTrue(q.offerText("k", 0, 0, 1_000L, 60_000L));
        assertTrue(q.offerText("i", 1, 1, 1_000L, 60_000L));
        assertTrue(q.offerText("k", 2, 2, 1_000L, 60_000L));
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(1_001L);
        assertEquals(1, out.size());
        assertEquals("kik", out.get(0).payload);
        assertEquals(0, out.get(0).selStart);
        assertEquals(0, out.get(0).selEnd);
        // Non-contiguous diffs stay sequential, in order.
        RemoteInputQueueChunk q2 = new RemoteInputQueueChunk();
        assertTrue(q2.offerText("x", 5, 5, 1_000L, 60_000L));
        assertTrue(q2.offerText("y", 0, 0, 1_000L, 60_000L));
        List<RemoteInputQueueChunk.Entry> out2 =
                q2.drainFresh(1_001L);
        assertEquals(2, out2.size());
        assertEquals("x", out2.get(0).payload);
        assertEquals(5, out2.get(0).selStart);
        assertEquals("y", out2.get(1).payload);
        assertEquals(0, out2.get(1).selStart);
    }

    @Test public void diffBoundsAppendMidDeleteReplace() {
        // Append: insert "i" at 1.
        int[] a = RemotePadChunk.diffBounds("k", "ki");
        assertEquals(1, a[0]); assertEquals(1, a[1]);
        assertEquals(2, a[2]);
        // Mid insert: "x" at 2 in "naruto" -> "naxruto".
        int[] m = RemotePadChunk.diffBounds(
                "naruto", "naxruto");
        assertEquals(2, m[0]); assertEquals(2, m[1]);
        assertEquals(3, m[2]);
        // Backspace at end: remove [5,6), insert nothing.
        int[] d = RemotePadChunk.diffBounds(
                "naruto", "narut");
        assertEquals(5, d[0]); assertEquals(6, d[1]);
        assertEquals(5, d[2]);
        // Forward delete mid: remove [2,3).
        int[] f = RemotePadChunk.diffBounds(
                "naruto", "nauto");
        assertEquals(2, f[0]); assertEquals(3, f[1]);
        assertEquals(2, f[2]);
        // Replace selection: remove [0,6), insert "bleach".
        int[] r = RemotePadChunk.diffBounds(
                "naruto", "bleach");
        assertEquals(0, r[0]); assertEquals(6, r[1]);
        assertEquals(6, r[2]);
        // Delete to empty.
        int[] e = RemotePadChunk.diffBounds("ki", "");
        assertEquals(0, e[0]); assertEquals(2, e[1]);
        assertEquals(0, e[2]);
        // Repeated char append does not over-trim suffix:
        // "k" -> "kk" inserts one k at 1.
        int[] kk = RemotePadChunk.diffBounds("k", "kk");
        assertEquals(1, kk[0]); assertEquals(1, kk[1]);
        assertEquals(2, kk[2]);
    }

    @Test public void absentStatusAndOmittedSelection() {
        // 22 without status: no fabricated empty field.
        RemoteSessionChunk.ImeFieldState none =
                RemoteSessionChunk.parseImeShowRequest(
                        RemotePbChunk.parse(new byte[0]));
        assertFalse(none.hasStatus);
        // Selection omitted with text: seed cursor at end.
        RemotePbChunk.Writer status = new RemotePbChunk.Writer()
                .varint(1, 3).string(2, "abc");
        byte[] frame = new RemotePbChunk.Writer()
                .message(22, new RemotePbChunk.Writer()
                        .message(2, status)).toBytes();
        RemoteSessionChunk.ImeFieldState st =
                RemoteSessionChunk.parseImeShowRequest(
                        RemotePbChunk.find(
                                RemotePbChunk.parse(frame), 22).sub());
        assertTrue(st.hasStatus);
        assertEquals(3, st.selStart);
        assertEquals(3, st.selEnd);
    }

    @Test public void wiringGuards() throws Exception {
        String session = read("src/main/java/neel/nex/player/"
                + "RemoteSessionChunk.java");
        // Live counters only from 20/22; 21 is fallback-only.
        assertTrue(session.contains("parseImeKeyInject"));
        assertTrue(session.contains("parseImeShowRequest"));
        assertTrue(session.contains("!liveImeCounter"));
        String pad = read("src/main/java/neel/nex/player/"
                + "RemotePadChunk.java");
        // CS Pocket prefix diff; space inside batch text.
        assertTrue(pad.contains("sendText("));
        assertTrue(pad.contains("op.text, op.selStart,"));
        assertFalse(pad.contains("sendText(newText"));
        assertTrue(pad.contains("RemoteTextSequencer"));
        assertFalse(pad.contains("KEY_SPACE"));
        assertFalse(pad.contains("moveTvCursor"));
        assertTrue(pad.contains("RemoteUiChunk.KEY_DEL"));
        assertTrue(pad.contains("lastTvTextFresh"));
        assertTrue(pad.contains("onPhoneSelection"));
    }
}
