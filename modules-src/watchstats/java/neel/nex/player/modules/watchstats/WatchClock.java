package neel.nex.player.modules.watchstats;

/** Turns the player's position events (about one a second, none while
 *  paused) into real viewing time. */
final class WatchClock {
    /** A longer silence is a pause or a stall, not viewing. */
    private static final long MAX_GAP_MS = 5000;
    /** The player goes up to 2x; anything faster is a seek. */
    private static final double MAX_SPEED = 2.2;
    private static final long SLACK_MS = 1500;

    private boolean running;
    private long lastPos, lastAt;

    void reset() {
        running = false;
    }

    /** Milliseconds to add for the time since the last event. */
    long onPosition(long posMs, long elapsedMs) {
        long moved = posMs - lastPos, real = elapsedMs - lastAt;
        boolean first = !running;
        running = true;
        lastPos = posMs;
        lastAt = elapsedMs;
        if (first || moved <= 0 || real <= 0 || real > MAX_GAP_MS) return 0;
        if (moved > MAX_SPEED * real + SLACK_MS) return 0;
        // Slowest speed is 0.5x, so the position bounds the time played:
        // a short pause between two events isn't counted in full.
        return Math.min(real, 2 * moved);
    }
}
