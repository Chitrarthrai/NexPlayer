package neel.nex.player;

/** How long the profile PIN is refused after wrong tries. Counted with
 *  time since boot, so changing the phone's clock doesn't help; after a
 *  restart the current wait starts again. */
final class PinWait {
    static final int FREE_TRIES = 5;
    private static final long[] WAIT_S = {30, 60, 300, 900, 1800};

    private PinWait() {}

    static long waitMs(int fails) {
        if (fails < FREE_TRIES) return 0;
        return WAIT_S[Math.min(fails - FREE_TRIES, WAIT_S.length - 1)] * 1000;
    }

    /** ms left before the next try. */
    static long left(int fails, long failedAt, int failedBoot, long now, int boot) {
        long wait = waitMs(fails);
        if (wait == 0) return 0;
        if (boot != failedBoot || now < failedAt) return Math.max(0, wait - now);
        return Math.max(0, wait - (now - failedAt));
    }
}
