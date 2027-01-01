package neel.nex.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * CC watchdog fallback: while Instant Media Control is
 * armed, an inexact allow-while-idle alarm checks every
 * few minutes and revives notification + FGS + session if
 * Android/OEM killed them. Explicit Back/slide/Stop/
 * toggle-off/recents clears persisted armed and cancels
 * this alarm first, so it can never resurrect a stop.
 * No continuous wake/Wi-Fi lock is held between fires.
 */
public class RemoteInstantWatchdogReceiver
        extends BroadcastReceiver {

    static final String ACTION_WATCHDOG =
            "neel.nex.player.action.INSTANT_WATCHDOG";

    @Override public void onReceive(Context context,
                                    Intent intent) {
        if (intent == null
                || !ACTION_WATCHDOG.equals(intent.getAction())) {
            return;
        }
        NexLog.note("remote", "instant watchdog fire"
                + " persistedArmed="
                + RemoteGraceChunk.persistedArmed(context));
        RemoteGraceChunk.reviveIfArmed(context);
    }
}
