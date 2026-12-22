package neel.nex.player.modules.watchstats;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.List;

import neel.nex.player.modules.host.ModuleHost;

/** The module screen: hours and bars for the chosen period, top shows,
 *  all-time totals, and the controls. Rebuilt after every change and each
 *  time the screen comes back. */
final class StatsScreen {
    /** Clears a bottom nav (~64dp) plus breathing room. */
    private static final int BOTTOM_CLEARANCE_DP = 136;
    private static final int TOP_SHOWS = 10;

    static final String EMPTY = "Play a video and your stats start here. "
            + "Music, Vault and hidden folders aren't counted.";

    final FrameLayout view;
    private final Activity a;
    private final ModuleHost host;
    private final DayStore store;
    private final ScrollView scroll;
    private Period period = Period.WEEK;
    private TextView selected;

    private StatsScreen(Activity a, ModuleHost host, DayStore store) {
        this.a = a;
        this.host = host;
        this.store = store;
        view = new FrameLayout(a);
        scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        view.addView(scroll);
        // The module holds this screen weakly; the view keeps it alive.
        view.setTag(this);
        refresh();
    }

    static StatsScreen create(Activity a, ModuleHost host, DayStore store) {
        return new StatsScreen(a, host, store);
    }

    void refresh() {
        ModuleHost.Palette p = StatsUi.orDefault(host == null ? null : host.palette(a));
        view.setBackgroundColor(p.background);
        Stats stats = new Stats(store.all());
        int today = WatchStatsModule.today();

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        int side = StatsUi.dp(a, 20);
        col.setPadding(side, StatsUi.dp(a, 24), side, StatsUi.dp(a, BOTTOM_CLEARANCE_DP));
        col.addView(StatsUi.text(a, "Watch Stats", 26, p.text, true));
        TextView sub = StatsUi.text(a, "Counted on this phone only", 14, p.secondary, false);
        sub.setPadding(0, StatsUi.dp(a, 3), 0, 0);
        col.addView(sub);

        if (stats.days.isEmpty()) {
            LinearLayout card = StatsUi.card(a, p, col, "Nothing watched yet");
            card.addView(StatsUi.text(a, EMPTY, 14, p.text, false));
        } else {
            addPeriodCard(p, col, stats, today);
            addTopShows(p, col, stats, today);
            addAllTime(p, col, stats);
        }
        addControls(p, col, stats);

        int y = scroll.getScrollY();
        scroll.removeAllViews();
        scroll.addView(col);
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    private void addPeriodCard(ModuleHost.Palette p, LinearLayout col, Stats stats, int today) {
        LinearLayout card = StatsUi.card(a, p, col, period.title);
        String total = Stats.hours(stats.total(period.from(today), today));
        card.addView(StatsUi.text(a, total, 32, p.text, true));
        TextView streak = StatsUi.text(a, streakText(stats.currentStreak(today),
                stats.bestStreak()), 14, p.secondary, false);
        streak.setPadding(0, StatsUi.dp(a, 2), 0, StatsUi.dp(a, 12));
        card.addView(streak);

        BarsView bars = new BarsView(a, period.bars(stats, today), p.accent,
                StatsUi.alpha(p.secondary, 0x33), p.secondary);
        bars.setContentDescription(period.title + ": " + total);
        card.addView(bars, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, StatsUi.dp(a, 130)));

        LinearLayout row = new LinearLayout(a);
        for (Period q : Period.values()) {
            TextView t = StatsUi.choice(a, p, q.button, q == period);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.topMargin = StatsUi.dp(a, 12);
            if (row.getChildCount() > 0) lp.leftMargin = StatsUi.dp(a, 6);
            if (q == period) selected = t;
            t.setOnClickListener(v -> {
                period = q;
                boolean dpad = !v.isInTouchMode();
                refresh();
                if (dpad) selected.requestFocus();
            });
            row.addView(t, lp);
        }
        card.addView(row, StatsUi.full());
    }

    private void addTopShows(ModuleHost.Palette p, LinearLayout col, Stats stats, int today) {
        List<Stats.ShowRow> top = stats.top(period.from(today), today, TOP_SHOWS);
        if (top.isEmpty()) return;
        LinearLayout card = StatsUi.card(a, p, col, "Top shows");
        int n = 0;
        for (Stats.ShowRow s : top) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, StatsUi.dp(a, 8), 0, StatsUi.dp(a, 8));
            TextView rank = StatsUi.text(a, String.valueOf(++n), 15, p.focus, true);
            row.addView(rank, new LinearLayout.LayoutParams(StatsUi.dp(a, 32),
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            LinearLayout texts = new LinearLayout(a);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView name = StatsUi.text(a, s.name, 16, p.text, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(name);
            texts.addView(StatsUi.text(a, Stats.hours(s.ms) + " \u00B7 "
                    + count(s.episodes, "episode"), 13, p.secondary, false));
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            StatsUi.pressable(a, p, row);
            row.setOnClickListener(v -> confirm("Remove " + s.name
                            + " from your stats? Its hours are removed too.", "Remove",
                    () -> store.removeShow(s.name)));
            card.addView(row, StatsUi.full());
        }
    }

    private void addAllTime(ModuleHost.Palette p, LinearLayout col, Stats stats) {
        LinearLayout card = StatsUi.card(a, p, col, "All time");
        int last = stats.days.lastKey();
        card.addView(StatsUi.text(a, Stats.hours(stats.total(Integer.MIN_VALUE, last)) + " \u00B7 "
                + count(stats.finished(Integer.MIN_VALUE, last), "video") + " finished",
                16, p.text, true));
    }

    private void addControls(ModuleHost.Palette p, LinearLayout col, Stats stats) {
        LinearLayout card = StatsUi.card(a, p, col, null);
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(StatsUi.text(a, "Count what I watch", 15, p.text, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = StatsUi.toggle(a, p);
        sw.setContentDescription("Count what I watch");
        sw.setChecked(!store.paused());
        sw.setOnCheckedChangeListener((b, on) -> store.setPaused(!on));
        row.addView(sw);
        card.addView(row, StatsUi.full());
        if (stats.days.isEmpty()) return;
        TextView reset = StatsUi.link(a, p, "Reset all stats");
        reset.setOnClickListener(v -> confirm("Reset all stats? This can't be undone.",
                "Reset", store::clearDays));
        col.addView(reset);
    }

    private void confirm(String message, String action, Runnable run) {
        new AlertDialog.Builder(a)
                .setMessage(message)
                .setPositiveButton(action, (d, w) -> {
                    run.run();
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    static String streakText(int now, int best) {
        if (best == 0) return "Watch 10 minutes a day to start a streak";
        return (now == 0 ? "No streak now" : now + "-day streak") + " \u00B7 best " + best;
    }

    static String count(int n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }
}
