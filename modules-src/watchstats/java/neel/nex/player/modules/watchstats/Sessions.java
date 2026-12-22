package neel.nex.player.modules.watchstats;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** One recorder per player screen. Two can be alive at once: a film left
 *  with Home while a clip opened from another app plays. The host's
 *  position and stop events don't say which screen they come from, so it
 *  is worked out here. */
final class Sessions<P> {
    interface Probe<P> {
        /** Where this player is now, in ms; below 0 when unknown. */
        long position(P player);
        boolean destroyed(P player);
    }

    private static final class Entry<P> {
        final WeakReference<P> player;
        final Recorder recorder;
        boolean active;

        Entry(P player, Recorder recorder) {
            this.player = new WeakReference<>(player);
            this.recorder = recorder;
        }
    }

    private final Days days;
    private final Probe<P> probe;
    /** Latest started last. */
    private final List<Entry<P>> entries = new ArrayList<>();

    Sessions(Days days, Probe<P> probe) {
        this.days = days;
        this.probe = probe;
    }

    void start(P player, String uri, long durationMs) {
        Entry<P> mine = null;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry<P> e = entries.get(i);
            P p = e.player.get();
            if (p == player) {
                mine = e;
                entries.remove(i);
            } else if (p == null || (!e.active && probe.destroyed(p))) {
                entries.remove(i);
            }
        }
        if (mine == null) mine = new Entry<>(player, new Recorder(days));
        entries.add(mine);
        mine.active = true;
        mine.recorder.start(uri, durationMs);
    }

    void position(long posMs, long elapsedMs, int day) {
        Entry<P> e = at(posMs);
        if (e != null) e.recorder.position(posMs, elapsedMs, day);
    }

    /** A closing player sends its stop while it is being destroyed;
     *  otherwise the stop belongs to the player at that position. */
    void stop(long posMs, boolean completed) {
        Entry<P> e = null;
        for (Entry<P> x : entries) {
            P p = x.player.get();
            if (x.active && p != null && probe.destroyed(p)) e = x;
        }
        if (e == null) e = at(posMs);
        if (e == null) return;
        e.active = false;
        e.recorder.stop(posMs, completed);
    }

    /** The active player closest to this position; the latest on a tie. */
    private Entry<P> at(long posMs) {
        Entry<P> best = null;
        long bestOff = Long.MAX_VALUE;
        for (Entry<P> e : entries) {
            P p = e.player.get();
            if (!e.active || p == null) continue;
            long pos = probe.position(p);
            long off = pos < 0 ? Long.MAX_VALUE : Math.abs(pos - posMs);
            if (off <= bestOff) {
                best = e;
                bestOff = off;
            }
        }
        return best;
    }
}
