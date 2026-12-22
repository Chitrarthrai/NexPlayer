package neel.nex.player.modules.watchstats;

/** Counts one player's playback into the day records. Keeps only time
 *  not written yet and re-reads the day before each write, so a reset or
 *  a removed show stays gone while a video is playing. */
final class Recorder {
    private static final long WRITE_EVERY_MS = 30_000;
    private static final long FINISH_TAIL_MS = 3 * 60_000;

    private final Days days;
    private final WatchClock clock = new WatchClock();
    private VideoId video;
    private long duration, pending;
    private int lastDay;
    private boolean watchedAny;

    Recorder(Days days) {
        this.days = days;
    }

    void start(String uri, long durationMs) {
        write();
        video = VideoId.of(uri);
        duration = durationMs;
        pending = 0;
        watchedAny = false;
        clock.reset();
    }

    void position(long posMs, long elapsedMs, int day) {
        if (video == null) return;
        if (days.paused()) {
            write();
            clock.reset();
            return;
        }
        long add = clock.onPosition(posMs, elapsedMs);
        if (add == 0) return;
        if (day != lastDay) write();
        lastDay = day;
        pending += add;
        watchedAny = true;
        if (pending >= WRITE_EVERY_MS) write();
    }

    /** Finished = played to the end, or stopped in the last 10 % (at
     *  most 3 minutes), the same rule the app uses. Counted on the last
     *  day it was watched, which can be before the player is closed. */
    void stop(long posMs, boolean completed) {
        if (video == null) return;
        write();
        boolean end = completed || (duration > 0
                && posMs >= duration - Math.min(FINISH_TAIL_MS, duration / 10));
        if (end && watchedAny && !days.paused()) {
            DayLog d = days.get(lastDay);
            d.addFinished(video.show, video.file);
            days.put(lastDay, d);
        }
        video = null;
    }

    private void write() {
        if (pending == 0) return;
        DayLog d = days.get(lastDay);
        d.addTime(video.show, video.file, pending);
        days.put(lastDay, d);
        pending = 0;
    }
}
