package neel.nex.player;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/** 7.6: profiles (Kids, Guest...). While one is active NexPlayer shows
 *  only what its rules allow, closes everything that could change them
 *  and records nothing, until the PIN is entered on Home. The host does
 *  all of it, so a missing or broken module cannot open the lock; the
 *  Privacy module only edits the profiles. */
final class ProfileLock {
    /** The Privacy module's id; reserved for official modules. */
    static final String MODULE_ID = "neel.nex.privacy";
    static final String PERMISSION = "profile-lock";
    static final int MIN_PIN = 4, MAX_PIN = 12, MAX_PROFILES = 12;
    private static final String PREFS = "nexplayer_profiles";
    private static final String K_LIST = "profiles", K_ACTIVE = "active", K_SALT = "pin_salt",
            K_HASH = "pin_hash", K_ITER = "pin_iterations", K_FINGER = "fingerprint",
            K_FAILS = "fails", K_FAILED_AT = "failed_at", K_FAILED_BOOT = "failed_boot";
    private static final int ITERATIONS = 60_000;

    /** The running profile, or null. */
    private static volatile ProfileRules active;

    private ProfileLock() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** App start, before any screen: a running profile survives restarts. */
    static void init(Context c) {
        String id = sp(c).getString(K_ACTIVE, "");
        if (id.isEmpty()) { active = null; return; }
        ProfileRules r = byId(c, id);
        // Its rules are gone or unreadable: stay locked, show nothing.
        active = r != null ? r : new ProfileRules(id, "Profile", new ArrayList<>(), null, false);
    }

    static boolean on() { return active != null; }
    static ProfileRules active() { return active; }

    // ---- what a running profile allows (all true without one) ----
    static boolean allowsFile(String uri) {
        ProfileRules r = active;
        return r == null || r.allowsFile(uri);
    }
    static boolean showsFolder(String uri) {
        ProfileRules r = active;
        return r == null || r.showsFolder(uri);
    }
    static boolean network() {
        ProfileRules r = active;
        return r == null || r.network;
    }
    static List<MediaItem> filter(List<MediaItem> items) {
        ProfileRules r = active;
        return r == null ? items : r.filter(items);
    }

    /** Screens a profile may open: Home, the audio player and the folder
     *  browser (no picker, network only if allowed). All others close. */
    static boolean blocks(Activity a) {
        if (!on() || a instanceof HomeActivity || a instanceof AudioPlayerActivity) return false;
        if (!(a instanceof BrowserActivity)) return true;
        Intent i = a.getIntent();
        if (i == null || i.getBooleanExtra(BrowserActivity.EXTRA_PICK_MODE, false)) return true;
        int mode = i.getIntExtra(BrowserActivity.EXTRA_MODE, BrowserActivity.MODE_INTERNAL);
        boolean local = mode == BrowserActivity.MODE_INTERNAL || mode == BrowserActivity.MODE_ALL_VIDEOS;
        return !local && !network();
    }

    /** The video player: false for anything this profile can't play
     *  (Vault videos included). */
    static boolean allowsPlayer(String uri, boolean vault) {
        return !on() || (!vault && allowsFile(uri));
    }

    static void goHome(Activity a) {
        Intent i = new Intent(a, HomeActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        a.startActivity(i);
        a.overridePendingTransition(0, 0);
    }

    // ---- profiles ----
    static List<ProfileRules> list(Context c) {
        return ProfileRules.listFromJson(sp(c).getString(K_LIST, "[]"));
    }

    static ProfileRules byId(Context c, String id) {
        for (ProfileRules r : list(c)) if (r.id.equals(id)) return r;
        return null;
    }

    /** Add or replace. Null when saved, else why not. */
    static synchronized String save(Context c, ProfileRules r) {
        if (on()) return "End the running profile first.";
        String problem = ProfileRules.problem(r.id, r.name, r.only, r.hidden);
        if (problem != null) return problem;
        List<ProfileRules> all = list(c);
        int at = -1;
        for (int i = 0; i < all.size(); i++) if (all.get(i).id.equals(r.id)) at = i;
        if (at >= 0) all.set(at, r);
        else if (all.size() >= MAX_PROFILES) return "That's the most profiles you can have.";
        else all.add(r);
        return sp(c).edit().putString(K_LIST, ProfileRules.listToJson(all)).commit()
                ? null : "The profile couldn't be saved.";
    }

    static synchronized boolean delete(Context c, String id) {
        if (on()) return false;
        List<ProfileRules> kept = new ArrayList<>();
        for (ProfileRules r : list(c)) if (!r.id.equals(id)) kept.add(r);
        return sp(c).edit().putString(K_LIST, ProfileRules.listToJson(kept)).commit();
    }

    /** The module was deleted: its profiles and the PIN go with it. */
    static void wipe(Context c) {
        if (!on()) sp(c).edit().clear().commit();
    }

    // ---- PIN ----
    static boolean hasPin(Context c) { return !sp(c).getString(K_HASH, "").isEmpty(); }

    static boolean validPin(String pin) {
        return pin != null && pin.matches("[0-9]{" + MIN_PIN + "," + MAX_PIN + "}");
    }

    /** Slow (key stretching): call off the main thread. */
    static boolean setPin(Context c, String pin) {
        if (on() || !validPin(pin)) return false;
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        try {
            byte[] hash = PassKey.derive(pin.toCharArray(), salt, ITERATIONS, 32);
            return sp(c).edit().putString(K_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
                    .putString(K_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
                    .putInt(K_ITER, ITERATIONS)
                    .remove(K_FAILS).remove(K_FAILED_AT).remove(K_FAILED_BOOT).commit();
        } catch (GeneralSecurityException e) {
            NexLog.survived("set profile PIN", e);
            return false;
        }
    }

    static long waitLeftMs(Context c) {
        SharedPreferences sp = sp(c);
        return PinWait.left(sp.getInt(K_FAILS, 0), sp.getLong(K_FAILED_AT, 0),
                sp.getInt(K_FAILED_BOOT, 0), SystemClock.elapsedRealtime(), boot(c));
    }

    private static int boot(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, 0);
    }

    /** Slow: call off the main thread. Wrong tries are counted before
     *  the check, so closing the app mid-check doesn't save one. */
    static synchronized boolean checkPin(Context c, String pin) {
        if (waitLeftMs(c) > 0) return false;
        SharedPreferences sp = sp(c);
        int fails = sp.getInt(K_FAILS, 0);
        sp.edit().putInt(K_FAILS, fails + 1).putLong(K_FAILED_AT, SystemClock.elapsedRealtime())
                .putInt(K_FAILED_BOOT, boot(c)).commit();
        try {
            byte[] want = Base64.decode(sp.getString(K_HASH, ""), Base64.NO_WRAP);
            byte[] got = PassKey.derive(pin.toCharArray(),
                    Base64.decode(sp.getString(K_SALT, ""), Base64.NO_WRAP),
                    sp.getInt(K_ITER, ITERATIONS), 32);
            if (want.length != 32 || !MessageDigest.isEqual(want, got)) return false;
        } catch (Exception e) {
            return false;
        }
        clearFails(c);
        return true;
    }

    private static void clearFails(Context c) {
        sp(c).edit().remove(K_FAILS).remove(K_FAILED_AT).remove(K_FAILED_BOOT).commit();
    }

    static boolean fingerprint(Context c) { return sp(c).getBoolean(K_FINGER, false); }

    static boolean setFingerprint(Context c, boolean v) {
        return !on() && sp(c).edit().putBoolean(K_FINGER, v).commit();
    }

    // ---- start / end ----
    /** Null when started, else why not. Stops music and casting, then
     *  opens a fresh Home with nothing behind it. */
    static String start(Activity a, String id) {
        if (on()) return "A profile is already running.";
        if (!hasPin(a)) return "Set a PIN first.";
        ProfileRules r = byId(a, id);
        if (r == null) return "That profile isn't there any more.";
        if (!sp(a).edit().putString(K_ACTIVE, id).commit()) return "The profile couldn't be started.";
        // Stop first: the owner's place in what was playing is still saved.
        stopPlayback();
        active = r;
        stopRemote(a);
        // CE: profile blocks Remote; widget tap -> config gate.
        RemoteWidgetProvider.updateAll(a);
        goHome(a);
        return null;
    }

    /** Only after the PIN or fingerprint was accepted (ProfileUi). */
    static void end(Activity a) {
        clearFails(a);
        // Stop first: what the guest played or cast must not enter the history.
        stopPlayback();
        sp(a).edit().remove(K_ACTIVE).commit();
        active = null;
        // CE: Remote unblocked; widget tap -> direct pad again.
        RemoteWidgetProvider.updateAll(a);
        goHome(a);
    }

    /** The TV Remote keeps its session and notification keys for a
     *  while after its page closes: not into a profile. */
    private static void stopRemote(Context c) {
        try {
            RemoteUiChunk.shutdownActive();
            RemoteGraceChunk.checkAlive(c);
        } catch (Throwable t) { NexLog.survived("stop remote for profile", t); }
    }

    private static void stopPlayback() {
        AudioPlaybackService.stopLive();
        try { if (CastHeader.connected()) CastHostState.get().stopCast(); }
        catch (Throwable t) { NexLog.survived("stop cast for profile", t); }
    }

    /** Tests only. */
    static void setActiveForTest(ProfileRules r) { active = r; }
}
