package neel.nex.player.modules.watchstats;

import android.app.Activity;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;

import java.lang.ref.WeakReference;
import java.util.TimeZone;

import neel.nex.player.modules.host.ModuleHost;
import neel.nex.player.modules.host.NexModule;

/** Watch Stats: counts how long videos really play, per show and day,
 *  and shows hours, top shows and streaks. All on this phone. */
public final class WatchStatsModule implements NexModule,
        ModuleHost.PlayerEvents, ModuleHost.PlayerScreenEvents {

    private ModuleHost host;
    private DayStore store;
    private Sessions<Activity> sessions;
    private long duration;
    private WeakReference<StatsScreen> screen = new WeakReference<>(null);

    @Override public void onLoad(ModuleHost h) {
        host = h;
        h.registerPlayerEvents(this);
    }

    private DayStore store(Activity a) {
        if (store == null) store = new DayStore(a);
        return store;
    }

    static int today() {
        return Stats.epochDay(System.currentTimeMillis(), TimeZone.getDefault());
    }

    // ---- player events ----
    @Override public void onStart(String uri, String title, long durationMs) {
        duration = durationMs;
    }

    /** Counting starts here, not in onStart: the host skips this call
     *  while Modules are switched off. */
    @Override public void onPlayerScreenStart(Activity player, String uri, String title) {
        if (sessions == null) {
            sessions = new Sessions<>(store(player), new Sessions.Probe<Activity>() {
                @Override public long position(Activity p) { return host.playerPosition(p); }
                @Override public boolean destroyed(Activity p) { return p.isDestroyed(); }
            });
        }
        sessions.start(player, uri, duration);
    }

    @Override public void onPosition(long posMs) {
        if (sessions != null) sessions.position(posMs, SystemClock.elapsedRealtime(), today());
    }

    @Override public void onStop(long posMs, boolean completed) {
        if (sessions != null) sessions.stop(posMs, completed);
    }

    // ---- screen ----
    @Override public View createScreen(Activity activity) {
        StatsScreen s = StatsScreen.create(activity, host, store(activity));
        screen = new WeakReference<>(s);
        return s.view;
    }

    @Override public void onScreenResume() {
        StatsScreen s = screen.get();
        if (s != null) s.refresh();
    }
    @Override public void onScreenPause() {}
    @Override public boolean onBackPressed() { return false; }
    @Override public void onActivityResult(int requestCode, int resultCode, Intent data) {}

    @Override public String itemMenuLabel() { return null; }
    @Override public void onItemMenu(Activity activity, java.io.File root, boolean isDirectory,
                                     String displayName, Runnable onDone) {}

    @Override public String removalPrompt(Activity activity) {
        return "Your watch stats will be deleted.";
    }

    @Override public int[] onRemove(Activity activity, ModuleHost.Progress progress,
                                    String[] errorOut) {
        store(activity).wipe();
        return new int[]{0, 0};
    }

    @Override public void lock() {}
}
