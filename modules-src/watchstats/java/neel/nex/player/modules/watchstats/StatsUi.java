package neel.nex.player.modules.watchstats;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import neel.nex.player.modules.host.ModuleHost;

/** View factories for the Watch Stats screen (copied from the Skip Intro
 *  module): frosted cards over the host palette, capsule buttons and a
 *  visible focus ring for TV D-pad. Works with a null palette. */
final class StatsUi {
    private StatsUi() {}

    /** Neutral fallback when the host gives no palette. */
    static ModuleHost.Palette orDefault(ModuleHost.Palette p) {
        if (p != null) return p;
        return new ModuleHost.Palette(0xFF121212, 0xFF1E1E1E, 0xFFFFFFFF, 0xFFB0B0B0,
                0xFF3D7BFF, 0xFF6FA0FF, 0xFF444444, 0xFF1F2A44, 0xFFFFFFFF);
    }

    static int dp(Activity a, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                a.getResources().getDisplayMetrics()));
    }

    static int alpha(int color, int a) {
        return (a << 24) | (color & 0x00FFFFFF);
    }

    static LinearLayout.LayoutParams full() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    static TextView text(Activity a, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    /** A frosted card with a small accent heading. */
    static LinearLayout card(Activity a, ModuleHost.Palette p, LinearLayout parent, String title) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(a, 18), dp(a, 16), dp(a, 18), dp(a, 18));
        GradientDrawable g = new GradientDrawable();
        g.setColor(alpha(p.surface, 0xDB));
        g.setCornerRadius(dp(a, 22));
        g.setStroke(Math.max(1, dp(a, 1)), alpha(p.accent, 0x40));
        card.setBackground(g);
        LinearLayout.LayoutParams lp = full();
        lp.topMargin = dp(a, 14);
        card.setLayoutParams(lp);
        if (title != null) {
            TextView head = text(a, title.toUpperCase(java.util.Locale.ROOT), 12, p.focus, true);
            head.setLetterSpacing(0.06f);
            head.setPadding(0, 0, 0, dp(a, 10));
            card.addView(head);
        }
        parent.addView(card);
        return card;
    }

    private static GradientDrawable shape(int fill, float radius, int strokePx, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radius);
        if (strokePx > 0) g.setStroke(strokePx, stroke);
        return g;
    }

    private static StateListDrawable states(Drawable normal, Drawable pressed,
                                            Drawable focused, Drawable disabled) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{-android.R.attr.state_enabled}, disabled);
        s.addState(new int[]{android.R.attr.state_pressed}, pressed);
        s.addState(new int[]{android.R.attr.state_focused}, focused);
        s.addState(new int[]{}, normal);
        return s;
    }

    private static void clickable(TextView t) {
        t.setClickable(true);
        t.setFocusable(true);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
    }

    /** Soft capsule (secondary action, wrap width). */
    static TextView soft(Activity a, ModuleHost.Palette p, String label) {
        TextView t = text(a, label, 14, p.focus, true);
        clickable(t);
        float r = dp(a, 999);
        int line = Math.max(1, dp(a, 1));
        int ring = Math.max(2, dp(a, 2));
        int fill = alpha(p.accentSoft, 0xE6);
        t.setBackground(states(
                shape(fill, r, line, alpha(p.accent, 0x66)),
                shape(alpha(p.accent, 0x40), r, line, alpha(p.accent, 0x99)),
                shape(fill, r, ring, p.focus),
                shape(alpha(p.accentSoft, 0x80), r, line, alpha(p.accent, 0x33))));
        t.setTextColor(new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{alpha(p.focus, 0x99), p.focus}));
        t.setMinHeight(dp(a, 44));
        t.setPadding(dp(a, 18), 0, dp(a, 18), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(a, 12);
        t.setLayoutParams(lp);
        return t;
    }

    /** Period button: a soft capsule, filled with the accent while selected. */
    static TextView choice(Activity a, ModuleHost.Palette p, String label, boolean selected) {
        TextView t = soft(a, p, label);
        t.setPadding(dp(a, 4), 0, dp(a, 4), 0);
        t.setSelected(selected);
        if (selected) {
            float r = dp(a, 999);
            t.setBackground(states(shape(p.accent, r, 0, 0),
                    shape(alpha(p.accent, 0xCC), r, 0, 0),
                    shape(p.accent, r, Math.max(2, dp(a, 2)), p.text),
                    shape(p.accent, r, 0, 0)));
            t.setTextColor(p.onAccent);
        }
        return t;
    }

    /** Plain text link-style button, centred. */
    static TextView link(Activity a, ModuleHost.Palette p, String label) {
        TextView t = text(a, label, 15, p.secondary, false);
        clickable(t);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        float r = dp(a, 999);
        int ring = Math.max(2, dp(a, 2));
        t.setBackground(states(
                shape(Color.TRANSPARENT, r, 0, 0),
                shape(alpha(p.secondary, 0x22), r, 0, 0),
                shape(Color.TRANSPARENT, r, ring, p.focus),
                shape(Color.TRANSPARENT, r, 0, 0)));
        t.setMinHeight(dp(a, 44));
        t.setPadding(dp(a, 16), 0, dp(a, 16), 0);
        LinearLayout.LayoutParams lp = full();
        lp.topMargin = dp(a, 16);
        t.setLayoutParams(lp);
        return t;
    }

    /** Makes a whole row tappable, with pressed and focus states. */
    static void pressable(Activity a, ModuleHost.Palette p, android.view.View row) {
        float r = dp(a, 12);
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackground(states(shape(Color.TRANSPARENT, r, 0, 0),
                shape(alpha(p.secondary, 0x22), r, 0, 0),
                shape(Color.TRANSPARENT, r, Math.max(2, dp(a, 2)), p.focus),
                shape(Color.TRANSPARENT, r, 0, 0)));
    }

    /** Switch tinted with the palette (accent track when on). */
    static Switch toggle(Activity a, ModuleHost.Palette p) {
        Switch sw = new Switch(a);
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states, new int[]{p.onAccent, p.surface}));
        sw.setTrackTintList(new ColorStateList(states,
                new int[]{p.focus, alpha(p.secondary, 0x59)}));
        sw.setMinimumHeight(dp(a, 48));
        return sw;
    }
}
