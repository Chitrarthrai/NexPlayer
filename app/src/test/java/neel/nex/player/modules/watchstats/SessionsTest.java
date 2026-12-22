package neel.nex.player.modules.watchstats;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.TreeMap;

/** Two player screens alive at once: a film left with Home, then a clip
 *  opened from another app. */
public class SessionsTest {
    private static final class Player {
        long pos;
        boolean destroyed;
    }

    private final TreeMap<Integer, DayLog> saved = new TreeMap<>();
    private final Days days = new Days() {
        @Override public DayLog get(int day) {
            return saved.containsKey(day) ? saved.get(day) : new DayLog();
        }
        @Override public void put(int day, DayLog log) { saved.put(day, log); }
        @Override public boolean paused() { return false; }
    };
    private final Sessions<Player> s = new Sessions<>(days, new Sessions.Probe<Player>() {
        @Override public long position(Player p) { return p.pos; }
        @Override public boolean destroyed(Player p) { return p.destroyed; }
    });
    private final Player film = new Player(), clip = new Player();
    private long at;

    private void play(Player p, int seconds) {
        for (int i = 0; i <= seconds; i++) {
            s.position(p.pos, at, 1);
            at += 1000;
            if (i < seconds) p.pos += 1000;
        }
        at += 60_000;
    }

    private long ms(String show) {
        DayLog.Show x = saved.get(1).shows.get(show);
        return x == null ? 0 : x.ms;
    }

    private void startBoth() {
        film.pos = 600_000;
        s.start(film, "/s/Film/a.mkv", 7_200_000);
        play(film, 10);
        s.start(clip, "/s/Clip/b.mp4", 60_000);
        play(clip, 5);
    }

    @Test public void filmGoesOnAfterTheClipCloses() {
        startBoth();
        clip.destroyed = true;
        s.stop(clip.pos, false);
        play(film, 20);
        film.destroyed = true;
        s.stop(film.pos, false);
        assertEquals(30_000, ms("film"));
        assertEquals(5_000, ms("clip"));
    }

    @Test public void filmGoesOnWhileTheClipIsStillOpen() {
        startBoth();
        play(film, 20);
        play(clip, 5);
        clip.destroyed = true;
        s.stop(clip.pos, false);
        film.destroyed = true;
        s.stop(film.pos, false);
        assertEquals(30_000, ms("film"));
        assertEquals(10_000, ms("clip"));
    }

    @Test public void oldPlayerClosingLateLeavesTheNewOneCounting() {
        startBoth();
        film.destroyed = true;
        s.stop(film.pos, false);
        play(clip, 5);
        clip.destroyed = true;
        s.stop(clip.pos, true);
        assertEquals(10_000, ms("film"));
        assertEquals(10_000, ms("clip"));
        assertEquals(1, saved.get(1).finished());
        assertTrue(saved.get(1).shows.get("film").finished.isEmpty());
    }

    @Test public void clipFromTheVaultDoesNotStopTheFilm() {
        film.pos = 600_000;
        s.start(film, "/s/Film/a.mkv", 7_200_000);
        play(film, 10);
        s.start(clip, "http://127.0.0.1:4000/token", 60_000);
        play(clip, 40);
        clip.destroyed = true;
        s.stop(clip.pos, true);
        play(film, 20);
        film.destroyed = true;
        s.stop(film.pos, false);
        assertEquals(30_000, ms("film"));
        assertEquals(30_000, saved.get(1).totalMs());
        assertEquals(0, saved.get(1).finished());
    }

    @Test public void nextFileInTheSamePlayer() {
        s.start(film, "/s/Film/a.mkv", 60_000);
        play(film, 5);
        s.stop(film.pos, true);
        film.pos = 0;
        s.start(film, "/s/Film/b.mkv", 60_000);
        play(film, 5);
        film.destroyed = true;
        s.stop(film.pos, false);
        assertEquals(10_000, ms("film"));
        assertEquals(2, saved.get(1).shows.get("film").files.size());
        assertEquals(1, saved.get(1).finished());
    }
}
