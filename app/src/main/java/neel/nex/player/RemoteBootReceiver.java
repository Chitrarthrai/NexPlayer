package neel.nex.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Boot / app-update preparation for TV Remote — deliberately
 * almost nothing:
 *
 *  - No TV wake (no Wake-on-LAN, no connect): the user has
 *    not asked for the remote, and waking a TV at boot would
 *    be a surprise.
 *  - No foreground service: BOOT_COMPLETED is an FGS-start
 *    exemption on Android 12+, but after a reboot there is no
 *    live pad session to protect, so a connectedDevice FGS
 *    would only post a notification for a session nobody
 *    opened. Grace starts from the pad, in the foreground.
 *  - No network callback registration: this process is
 *    transient and the callback would die with it. The
 *    callback is registered when RemoteActivity next opens
 *    (RemoteGraceChunk.ensureNetworkCallback).
 *
 * All it does is persist RemoteGraceChunk's "prepared" flag
 * when Remote is enabled and a TV is paired, so the next
 * Remote open knows preparation was pending (and clears it).
 * Toggle off or nothing paired clears any stale flag.
 *
 * Manifest: exported=false. BOOT_COMPLETED and
 * MY_PACKAGE_REPLACED are protected broadcasts — only the
 * system can send them, and the system delivers them to
 * non-exported receivers (the existing IconReconcileReceiver
 * already relies on this for MY_PACKAGE_REPLACED). Exporting
 * would add attack surface for no benefit.
 */
public class RemoteBootReceiver extends BroadcastReceiver {

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        boolean prepared = BottomNav.remoteTabShown(context)
                && !RemoteStoreChunk.list(context).isEmpty();
        RemoteGraceChunk.markPrepared(context, prepared);
        // CC: armed before reboot/update revives (quiet,
        // never wakes TV). Not armed = nothing starts.
        // Force-stopped apps receive no boot broadcast.
        if (RemoteGraceChunk.persistedArmed(context)) {
            RemoteGraceChunk.reviveIfArmed(context);
        }
        // BH: alarms die on reboot/update — re-arm a
        // still-future sleep timer, drop a passed one.
        // Still no TV wake: this only re-registers the alarm.
        RemoteSleepChunk.rearmAfterBoot(context);
    }
}
