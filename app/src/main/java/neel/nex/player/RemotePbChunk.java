package neel.nex.player;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * TV Remote protocol logic (Android TV Remote v2), chunk 1 of 5:
 * the minimal protobuf codec the protocol needs — varint fields,
 * length-delimited fields, and varint-length-prefixed frames.
 * No protobuf library.
 *
 * Adapted from Pocket Remote (Ad-free-TV-remote) by Shivu,
 * https://github.com/xway98/Ad-free-TV-remote, upstream commit
 * 64c004ecfeca86fabc8f06015a94417c446a5ab7 — MIT License:
 *
 * Copyright (c) 2026 Shivu
 *
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or
 * sell copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following
 * conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 *
 * NexPlayer hardening vs the source: fixed-width fields are
 * bounds-checked while skipping, field number 0 is rejected, and
 * frame length is capped before allocation. VAPT M3: the frame
 * cap is 64 KiB (real frames are tiny), one message may carry at
 * most MAX_FIELDS fields, and IME text is capped at
 * MAX_TEXT_CHARS both ways, so a hostile or wedged TV cannot
 * flood the main thread or the text box.
 */
final class RemotePbChunk {
    private RemotePbChunk() {}

    /** Largest frame accepted from the TV; real frames are tiny. */
    static final int MAX_FRAME_BYTES = 65_536;

    /** Most fields one (sub)message may carry; real ones use <10. */
    static final int MAX_FIELDS = 256;

    /** Longest IME text kept, either direction (chars). */
    static final int MAX_TEXT_CHARS = 4_096;

    /** Truncates to MAX_TEXT_CHARS without splitting a surrogate
     *  pair. Null becomes "". Pure, guard-tested. */
    static String capText(String text) {
        if (text == null) return "";
        if (text.length() <= MAX_TEXT_CHARS) return text;
        int end = MAX_TEXT_CHARS;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }

    /** Clamp/order a selection into [0, length]. Pure. */
    static int[] clampSelection(int length, int start, int end) {
        int a = Math.max(0, Math.min(start, length));
        int b = Math.max(0, Math.min(end, length));
        return a <= b ? new int[]{a, b} : new int[]{b, a};
    }

    static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Writer varint(int field, long value) {
            rawVarint((long) field << 3);
            rawVarint(value);
            return this;
        }

        Writer bytes(int field, byte[] value) {
            if (value == null) throw new IllegalArgumentException("null bytes");
            rawVarint(((long) field << 3) | 2);
            rawVarint(value.length);
            out.write(value, 0, value.length);
            return this;
        }

        Writer string(int field, String value) {
            return bytes(field, value.getBytes(StandardCharsets.UTF_8));
        }

        Writer message(int field, Writer sub) {
            return bytes(field, sub.toBytes());
        }

        byte[] toBytes() {
            return out.toByteArray();
        }

        private void rawVarint(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }
    }

    static final class Field {
        final int number;
        final int wire;
        final long num;    // wire 0 only
        final byte[] data; // wire 2 only, else null

        Field(int number, int wire, long num, byte[] data) {
            this.number = number;
            this.wire = wire;
            this.num = num;
            this.data = data;
        }

        String str() {
            return data == null ? "" : new String(data, StandardCharsets.UTF_8);
        }

        List<Field> sub() {
            return data == null ? new ArrayList<Field>() : parse(data);
        }
    }

    /** Parses one message. Throws IllegalArgumentException on any
     *  malformed input — callers treat that as a dead connection,
     *  never as data to act on. */
    static List<Field> parse(byte[] b) {
        if (b == null) throw new IllegalArgumentException("null message");
        List<Field> out = new ArrayList<>();
        int[] pos = {0};
        while (pos[0] < b.length) {
            if (out.size() >= MAX_FIELDS) {
                throw new IllegalArgumentException("too many fields");
            }
            long tag = readVarint(b, pos);
            int wire = (int) (tag & 7);
            int number = (int) (tag >>> 3);
            if (number <= 0) throw new IllegalArgumentException("bad field number");
            if (wire == 0) {
                out.add(new Field(number, wire, readVarint(b, pos), null));
            } else if (wire == 2) {
                long len = readVarint(b, pos);
                if (len < 0 || len > b.length - pos[0]) {
                    throw new IllegalArgumentException("bad length");
                }
                byte[] d = new byte[(int) len];
                System.arraycopy(b, pos[0], d, 0, (int) len);
                pos[0] += (int) len;
                out.add(new Field(number, wire, 0, d));
            } else if (wire == 1 || wire == 5) {
                int skip = wire == 1 ? 8 : 4;
                if (skip > b.length - pos[0]) {
                    throw new IllegalArgumentException("truncated fixed field");
                }
                pos[0] += skip;
            } else {
                throw new IllegalArgumentException("unsupported wire type " + wire);
            }
        }
        return out;
    }

    static Field find(List<Field> fields, int number) {
        for (Field f : fields) if (f.number == number) return f;
        return null;
    }

    private static long readVarint(byte[] b, int[] pos) {
        long result = 0;
        int shift = 0;
        while (true) {
            if (pos[0] >= b.length) throw new IllegalArgumentException("truncated varint");
            int c = b[pos[0]++] & 0xFF;
            result |= (long) (c & 0x7F) << shift;
            if ((c & 0x80) == 0) return result;
            shift += 7;
            if (shift > 63) throw new IllegalArgumentException("varint too long");
        }
    }

    /** Wire framing: a varint length, then that many bytes. */
    static void writeFrame(OutputStream out, byte[] msg) throws IOException {
        if (msg == null || msg.length == 0
                || msg.length > MAX_FRAME_BYTES) {
            throw new IOException("bad outbound frame size");
        }
        Writer w = new Writer();
        w.rawVarint(msg.length);
        byte[] len = w.toBytes();
        byte[] all = new byte[len.length + msg.length];
        System.arraycopy(len, 0, all, 0, len.length);
        System.arraycopy(msg, 0, all, len.length, msg.length);
        out.write(all);
        out.flush();
    }

    static byte[] readFrame(InputStream in) throws IOException {
        long len = 0;
        int shift = 0;
        while (true) {
            int c = in.read();
            if (c < 0) throw new EOFException("connection closed");
            len |= (long) (c & 0x7F) << shift;
            if ((c & 0x80) == 0) break;
            shift += 7;
            if (shift > 28) throw new IOException("bad frame length");
        }
        if (len <= 0 || len > MAX_FRAME_BYTES) {
            throw new IOException("frame too large");
        }
        byte[] buf = new byte[(int) len];
        int got = 0;
        while (got < buf.length) {
            int n = in.read(buf, got, buf.length - got);
            if (n < 0) throw new EOFException("connection closed");
            got += n;
        }
        return buf;
    }
}
