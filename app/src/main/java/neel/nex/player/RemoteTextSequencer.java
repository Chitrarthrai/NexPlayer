package neel.nex.player;

import java.util.ArrayList;
import java.util.List;

/**
 * RemoteTextSequencer: keyboard mirror transactions.
 *
 * Pure Java, Pocket Remote mirror exact: common-prefix
 * diff, DEL keys for the removed suffix, then the added
 * suffix as ONE batch edit — spaces travel inside that
 * text. CT: a replacement edit (suggestion/autocorrect:
 * removed AND added both non-empty) full-resyncs instead
 * — DEL the whole known TV mirror, then batch the full
 * phone text — because the suffix diff left extra TV
 * letters (bhsi -> bhai wrote bhsiai) that no later
 * delete could reach. Append/backspace stay diffs.
 * text (KEY_SPACE is ignored / activates focus in TV
 * search fields like YouTube). No DPAD cursor walks:
 * a mid-field / cursor edit deletes and re-adds the
 * suffix, so it can never move focus, go Back, or crash
 * the TV app. Composing text is never mirrored until
 * committed; one edit in flight at a time.
 */
final class RemoteTextSequencer {

    static final int KEY_DEL = 67;

    enum OpKind { TEXT, DEL }

    static final class Op {
        final OpKind kind;
        final String text;      // TEXT only
        final int selStart;     // TEXT insertion offset
        final int count;        // DEL / CURSOR steps
        final int cursorTarget; // CURSOR absolute offset
        /** Mirror text after this op lands. */
        final String resultingText;

        Op(OpKind kind, String text, int selStart,
           int count, int cursorTarget,
           String resultingText) {
            this.kind = kind;
            this.text = text;
            this.selStart = selStart;
            this.count = count;
            this.cursorTarget = cursorTarget;
            this.resultingText = resultingText;
        }

        int keyCode() {
            return kind == OpKind.DEL ? KEY_DEL : 0;
        }
    }

    static final class Transaction {
        final long id;
        final String baseText;
        final String targetText;
        final List<Op> ops;
        int imeCounter;
        int fieldCounter;
        boolean countersStamped;

        Transaction(long id, String baseText,
                    String targetText, List<Op> ops) {
            this.id = id;
            this.baseText = baseText;
            this.targetText = targetText;
            this.ops = ops;
        }

        /** Counters are read at write time, not plan
         *  time: the TV advances them on inbound 20/22,
         *  and a queued edit stamped early replays with
         *  a stale pair the field silently discards. */
        void stampCountersAtWrite(int ime, int field) {
            imeCounter = ime;
            fieldCounter = field;
            countersStamped = true;
        }
    }

    enum EchoAction {
        /** Echo matches provisional mirror. */
        CONFIRMED,
        /** Echo diverges: adopt echo as base. */
        ADOPT_ECHO
    }

    static final class EchoResult {
        final EchoAction action;
        final int missingSpaces;
        final String ackedBase;

        EchoResult(EchoAction action, int missingSpaces,
                   String ackedBase) {
            this.action = action;
            this.missingSpaces = missingSpaces;
            this.ackedBase = ackedBase;
        }
    }

    private String ackedBase = "";
    private String provisional = "";
    private Transaction inFlight;
    private String pendingTarget;
    private int pendingComposingStart = -1;
    private int pendingComposingEnd = -1;
    private long nextTxId = 1L;

    synchronized void reset(String acked) {
        ackedBase = acked == null ? "" : acked;
        provisional = ackedBase;
        inFlight = null;
        pendingTarget = null;
        pendingComposingStart = -1;
        pendingComposingEnd = -1;
    }

    synchronized String ackedBase() { return ackedBase; }
    synchronized String provisional() { return provisional; }
    synchronized boolean busy() { return inFlight != null; }

    /**
     * Submit the phone field's current text. Composing
     * span [composingStart, composingEnd) is excluded:
     * only committed text is mirrored. Returns the
     * transaction to execute now, or null when one is
     * already in flight (latest target is held and
     * planned against the acknowledged base on
     * completion) or nothing committed changed.
     */
    synchronized Transaction submit(String phoneText,
            int composingStart, int composingEnd) {
        String committed = committedText(phoneText,
                composingStart, composingEnd);
        if (inFlight != null) {
            pendingTarget = phoneText;
            pendingComposingStart = composingStart;
            pendingComposingEnd = composingEnd;
            return null;
        }
        return planLocked(committed);
    }

    private Transaction planLocked(String committed) {
        if (committed.equals(ackedBase)) {
            provisional = committed;
            return null;
        }
        List<Op> ops = planEdit(ackedBase, committed);
        if (ops.isEmpty()) {
            provisional = committed;
            return null;
        }
        Transaction tx = new Transaction(nextTxId++,
                ackedBase, committed, ops);
        inFlight = tx;
        provisional = committed;
        return tx;
    }

    /** Writer confirmed every op of tx; base advances
     *  to target. Returns next held transaction. */
    synchronized Transaction completeWritten(long txId) {
        if (inFlight == null || inFlight.id != txId) {
            return null;
        }
        ackedBase = inFlight.targetText;
        inFlight = null;
        if (pendingTarget != null) {
            String target = pendingTarget;
            int cs = pendingComposingStart;
            int ce = pendingComposingEnd;
            pendingTarget = null;
            pendingComposingStart = -1;
            pendingComposingEnd = -1;
            return submit(target, cs, ce);
        }
        return null;
    }

    /** Transaction refused/unwritten: mirror falls back
     *  to the acknowledged base, intent is owed. */
    synchronized void failWritten(long txId) {
        if (inFlight != null && inFlight.id == txId) {
            inFlight = null;
            provisional = ackedBase;
        }
    }

    /** Reconcile a TV field echo: confirm or adopt. */
    synchronized EchoResult onEcho(String echo) {
        String e = echo == null ? "" : echo;
        if (e.equals(provisional)) {
            ackedBase = e;
            return new EchoResult(EchoAction.CONFIRMED,
                    0, ackedBase);
        }
        ackedBase = e;
        if (inFlight == null) provisional = e;
        return new EchoResult(EchoAction.ADOPT_ECHO,
                0, ackedBase);
    }

    static String committedText(String text,
            int composingStart, int composingEnd) {
        if (text == null) return "";
        if (composingStart < 0 || composingEnd <= composingStart
                || composingStart >= text.length()) {
            return text;
        }
        int end = Math.min(composingEnd, text.length());
        return text.substring(0, composingStart)
                + text.substring(end);
    }

    /**
     * Pocket pushText exact: common prefix, DEL per
     * grapheme of the removed suffix (never more than
     * the known mirror holds, never at empty), then the
     * added suffix as one TEXT batch edit at the prefix
     * offset — including any spaces.
     */
    static List<Op> planEdit(String acked, String target) {
        List<Op> ops = new ArrayList<>();
        if (acked.equals(target)) return ops;
        int prefix = 0;
        int max = Math.min(acked.length(), target.length());
        while (prefix < max
                && acked.charAt(prefix)
                        == target.charAt(prefix)) {
            prefix++;
        }
        if (prefix > 0 && Character.isHighSurrogate(
                acked.charAt(prefix - 1))) {
            prefix--;
        }
        String removed = acked.substring(prefix);
        String added = target.substring(prefix);
        if (!removed.isEmpty() && !added.isEmpty()) {
            // CT full resync (suggestion/autocorrect/
            // mid-field replacement): delete the WHOLE
            // known TV mirror (capped at its grapheme
            // count, never empty-field DEL), then batch
            // the full target at offset 0. Mirror ends
            // exactly at target; no extra letters.
            ops.add(new Op(OpKind.DEL, null, 0,
                    graphemeCount(acked), 0, ""));
            ops.add(new Op(OpKind.TEXT, target, 0, 0,
                    target.length(), target));
            return ops;
        }
        if (!removed.isEmpty()) {
            ops.add(new Op(OpKind.DEL, null, 0,
                    graphemeCount(removed), prefix,
                    acked.substring(0, prefix)));
        }
        if (!added.isEmpty()) {
            ops.add(new Op(OpKind.TEXT, added, prefix, 0,
                    target.length(), target));
        }
        return ops;
    }

    static int[] diffBounds(String a, String b) {
        int prefix = 0;
        int maxPrefix = Math.min(a.length(), b.length());
        while (prefix < maxPrefix
                && a.charAt(prefix) == b.charAt(prefix)) {
            prefix++;
        }
        prefix = backOffSurrogate(a, b, prefix);
        int suffix = 0;
        int maxSuffix = Math.min(a.length(), b.length())
                - prefix;
        while (suffix < maxSuffix
                && a.charAt(a.length() - 1 - suffix)
                        == b.charAt(b.length() - 1 - suffix)) {
            suffix++;
        }
        while (suffix > 0
                && (isLowSurrogate(a.charAt(
                            a.length() - suffix))
                        || isLowSurrogate(b.charAt(
                            b.length() - suffix)))) {
            suffix--;
        }
        return new int[]{prefix, a.length() - suffix,
                b.length() - suffix};
    }

    private static int backOffSurrogate(String a, String b,
                                        int prefix) {
        while (prefix > 0
                && (isLowSurrogate(a.charAt(prefix - 1))
                        || isLowSurrogate(
                                b.charAt(prefix - 1))
                        || isHighSurrogate(
                                a.charAt(prefix - 1)))) {
            // Never split a surrogate pair at the bound.
            if (prefix < a.length()
                    && isLowSurrogate(a.charAt(prefix))) {
                prefix--;
                continue;
            }
            break;
        }
        return prefix;
    }

    private static boolean isHighSurrogate(char c) {
        return c >= 0xD800 && c <= 0xDBFF;
    }

    private static boolean isLowSurrogate(char c) {
        return c >= 0xDC00 && c <= 0xDFFF;
    }

    /** Grapheme-ish count: code points, combining marks
     *  and ZWJ sequences count with their base. */
    static int graphemeCount(String s) {
        int count = 0;
        boolean joinNext = false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (type == Character.NON_SPACING_MARK
                    || type == Character.ENCLOSING_MARK
                    || type == Character.COMBINING_SPACING_MARK
                    || cp == 0x200D) {
                if (cp == 0x200D) joinNext = true;
                continue;
            }
            if (joinNext) {
                joinNext = false;
                continue;
            }
            count++;
        }
        return count;
    }
}
