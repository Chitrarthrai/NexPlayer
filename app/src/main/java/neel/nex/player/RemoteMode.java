package neel.nex.player;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

/**
 * F Remote Mode: NexPlayer as a TV remote only.
 *
 * Two whole app modes, persisted in Prefs (KEY_APP_MODE):
 *  - regular (default): Home / media / modules / Settings,
 *    exactly as before this feature existed.
 *  - remote: the paired-TV list is the main page and Settings
 *    is the only other tab. No Home, Modules or media, and no
 *    storage permission is ever asked for.
 *
 * Rules (Neel, via the alphabet ideas):
 *  - The mode is persisted and a switch is a clean restart
 *    (the AppIcons restart-task pattern), so no screen, static
 *    nav state or service can survive half in one mode and
 *    half in the other.
 *  - Nothing is wiped in either direction. Media, servers,
 *    favourites, history, Cast and module data are hidden in
 *    Remote Mode, never deleted, and paired TVs carry across
 *    both ways untouched.
 *  - Returning to Regular, the TV Remote toggle ends up
 *    enabled exactly when a paired TV exists: a TV added in
 *    Remote Mode turns the Regular Remote tab on, and with
 *    no TV paired it stays off. Entering Remote Mode always
 *    enables Remote itself (it is the whole app there).
 *  - The grace notification and the Quick Settings tile work
 *    in both modes: they already gate on
 *    BottomNav.remoteTabShown(), which is mode-aware.
 *  - Switching back to Regular asks for no permission. The
 *    regular layout simply opens; storage access can be
 *    granted later from Settings, as with a skipped setup.
 */
final class RemoteMode {
    static final String REGULAR = "regular";
    static final String REMOTE = "remote";

    private RemoteMode() {}

    /** Unknown / null stored values are Regular, never a
     *  half-mode. Pure, for the guard tests. */
    static String normalize(String mode) {
        return REMOTE.equals(mode) ? REMOTE : REGULAR;
    }

    static boolean isRemote(Context ctx) {
        return ctx != null && new Prefs(ctx).remoteMode();
    }

    /** The Regular-mode TV Remote toggle after a switch back:
     *  on exactly when a paired TV exists. Pure. */
    static boolean regularRemoteToggle(boolean hasPairedTv) {
        return hasPairedTv;
    }

    /** Bottom-pill tabs in Remote Mode: Remote + Settings
     *  only. Pure; BottomNav.tabShown is the one caller. */
    static boolean tabVisibleInRemoteMode(int tab) {
        return tab == BottomNav.REMOTE || tab == BottomNav.SETTINGS;
    }

    /**
     * Screens Remote Mode may open: the Remote page, the
     * minimal Settings and About (credits + logs). Welcome /
     * Permissions stay reachable only while first-run setup
     * is unfinished, so the setup choice itself can never be
     * locked out. Everything else — Home, Browser, player,
     * Modules, module screens, SMB setup, .nx install, icons,
     * details — closes, however it was reached (back stack,
     * notification, another app). Data behind those screens
     * is untouched; it is hidden, not deleted.
     */
    static boolean blocks(Activity a) {
        if (a == null || !isRemote(a)) return false;
        if (a instanceof RemoteActivity
                || a instanceof RemoteWidgetConfigActivity
                || a instanceof SettingsActivity
                || a instanceof AboutActivity) return false;
        if ((a instanceof WelcomeActivity
                || a instanceof PermissionsActivity)
                && !new Prefs(a).isFirstRunDone()) return false;
        return true;
    }

    /** Warning first, then the switch. Used by both Settings
     *  variants; cancelling changes nothing at all. */
    static void confirmSwitch(final Activity a, final boolean toRemote) {
        new AlertDialog.Builder(a)
                .setTitle(toRemote
                        ? R.string.remote_mode_to_remote_title
                        : R.string.remote_mode_to_regular_title)
                .setMessage(toRemote
                        ? R.string.remote_mode_to_remote_msg
                        : R.string.remote_mode_to_regular_msg)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(toRemote
                        ? R.string.remote_mode_to_remote_confirm
                        : R.string.remote_mode_to_regular_confirm,
                        (d, w) -> switchAndRestart(a, toRemote))
                .show();
    }

    /**
     * Persist the new mode (one commit, with the Regular
     * toggle rule applied), then restart clean into it.
     * Paired TVs are only READ here, to apply that rule —
     * never written, wiped or re-paired by a mode switch.
     * On a failed commit nothing changes and no restart
     * happens, so the app can never wake in a mode that was
     * not durably chosen.
     */
    static void switchAndRestart(Activity a, boolean toRemote) {
        // CF breadcrumb: distinguishes the intentional mode-switch
        // process restart from a crash in a bug report. Mode name
        // only — no paths, labels or identifiers.
        NexLog.note("mode switch start to="
                + (toRemote ? REMOTE : REGULAR));
        boolean hasTv = !RemoteStoreChunk.list(a).isEmpty();
        boolean remoteTab = toRemote || regularRemoteToggle(hasTv);
        boolean saved = new Prefs(a).setAppModeAndRemoteTab(
                toRemote ? REMOTE : REGULAR, remoteTab);
        if (!saved) {
            Toast.makeText(a, R.string.remote_mode_switch_failed,
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (remoteTab) {
            // Lift the remote store's post-wipe block, exactly
            // like enabling the tab in Regular Settings does.
            RemoteStoreChunk.noteEnabled();
        }
        // M: launcher identity follows the mode just saved
        // (Remote -> coral NexRemote, Regular -> picked/stock
        // NexPlayer); reconcile on next start heals drift.
        AppIcons.setAlias(a, AppIcons.current(a));
        NexLog.note("mode switch saved, restarting");
        restart(a);
    }

    /** Clean restart into MainActivity, which routes by the
     *  persisted mode — the proven AppIcons pattern: restart
     *  task + finishAffinity + process exit, so no activity,
     *  static or foreground service outlives the switch. */
    static void restart(Activity a) {
        Intent restart = Intent.makeRestartActivityTask(
                new ComponentName(a, MainActivity.class));
        a.startActivity(restart);
        a.finishAffinity();
        Runtime.getRuntime().exit(0);
    }
}
