package neel.nex.player;

import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import androidx.appcompat.app.AppCompatActivity;

/**
 * 4.1: base for every themed (non-player) screen. Applies the Dimm
 * overlay before the layout is inflated, and recreates itself when the
 * user picks another theme while it sits in the back stack. White, Dark
 * and System switch through night mode, which AppCompat already
 * recreates for; Dimm is a theme overlay, which only this class can.
 */
public abstract class ThemedActivity extends AppCompatActivity {
    private String createdTheme;
    private int createdThemeVersion;

    @Override protected void onCreate(Bundle savedInstanceState) {
        createdTheme = new Prefs(this).theme();
        createdThemeVersion = ThemeEngine.version(this);
        Themes.applyTo(this, createdTheme);
        super.onCreate(savedInstanceState);
        closeIfProfileBlocks();
        // Fixed4: rotation jump-cut on EVERY window, not only the
        // player's. The exit slice was this (browser) window
        // rotating back to portrait with the default crossfade
        // snapshot; entry likewise snapshots this window.
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.rotationAnimation =
                    WindowManager.LayoutParams.ROTATION_ANIMATION_JUMPCUT;
            getWindow().setAttributes(lp);
        } catch (Exception ignored) {}
    }

    /** 7.6: a running profile closes every screen it doesn't allow,
     *  here for the whole app. Checked again on start: an old screen can
     *  sit in another app's task. */
    private void closeIfProfileBlocks() {
        if (isFinishing()) return;
        if (ProfileLock.blocks(this)) {
            android.widget.Toast.makeText(this, R.string.profile_blocked,
                    android.widget.Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        // F Remote Mode: media / modules / Home screens close
        // however they were reached; their data is hidden,
        // never deleted (see RemoteMode.blocks).
        if (RemoteMode.blocks(this)) {
            android.widget.Toast.makeText(this, R.string.remote_mode_blocked,
                    android.widget.Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override protected void onStart() {
        super.onStart();
        closeIfProfileBlocks();
    }

    private View playerVeil;

    /** Black veil over this page, shown instantly before launching
     *  the video player: the rotation snapshot of this window is
     *  then black, never a rotated slice of the page. Faded out
     *  smoothly on return (onResume). Video player only — never
     *  folder/page launches, where it destroys the transition. */
    protected void showPlayerVeil() {
        try {
            if (playerVeil == null) {
                playerVeil = new View(this);
                playerVeil.setBackgroundColor(Color.BLACK);
                playerVeil.setClickable(true);
                ((ViewGroup) getWindow().getDecorView()).addView(playerVeil,
                        new FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.MATCH_PARENT));
            }
            playerVeil.animate().cancel();
            playerVeil.setAlpha(1f);
            playerVeil.setVisibility(View.VISIBLE);
            playerVeil.bringToFront();
        } catch (Exception ignored) {}
    }

    private void fadePlayerVeilOut() {
        if (playerVeil == null
                || playerVeil.getVisibility() != View.VISIBLE) return;
        final View veil = playerVeil;
        veil.postOnAnimation(() -> veil.postOnAnimation(() ->
                veil.animate().alpha(0f).setDuration(200)
                        .withEndAction(() -> {
                            veil.setVisibility(View.GONE);
                            veil.setAlpha(1f);
                        }).start()));
    }

    @Override protected void onPostCreate(Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        ThemeEngine.decorate(this);
    }

    @Override protected void onResume() {
        super.onResume();
        fadePlayerVeilOut();
        String now = new Prefs(this).theme();
        int version = ThemeEngine.version(this);
        if (createdTheme != null && (!createdTheme.equals(now)
                || version != createdThemeVersion)
                && (Themes.DIMM.equals(now) || Themes.DIMM.equals(createdTheme)
                    || Themes.MODULE.equals(now) || Themes.MODULE.equals(createdTheme)
                    || version != createdThemeVersion)) {
            createdTheme = now;
            createdThemeVersion = version;
            recreate();
            return;
        }
        // Dynamic rows (lists, dialogs' hosts) get the frosted pass.
        getWindow().getDecorView().post(() -> ThemeEngine.decorate(this));
    }

    /** Call after the user picks a theme on this screen. */
    protected void onThemeChosen(String theme) {
        // Picking a built-in theme removes any module theme cleanly.
        if (!Themes.MODULE.equals(theme)) ThemeEngine.clear(this, null);
        new Prefs(this).setTheme(theme);
        Themes.applyNightMode(theme);
        if (!theme.equals(createdTheme)
                && (Themes.DIMM.equals(theme) || Themes.DIMM.equals(createdTheme)
                    || Themes.MODULE.equals(createdTheme))) {
            createdTheme = theme;
            createdThemeVersion = ThemeEngine.version(this);
            recreate();
        }
    }
}
