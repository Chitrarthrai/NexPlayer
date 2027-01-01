package neel.nex.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * CA/CB: Instant Media Control notification buttons.
 * Non-exported; only our own immutable PendingIntents
 * reach it. Every tap enqueues synchronously with its
 * own sequence (fast/double taps exactly once, in
 * order; no debounce, no fade repost eating a burst),
 * then goAsync finishes immediately — the armed FGS
 * keeps the process, not a held broadcast.
 */
public class RemoteActionReceiver extends BroadcastReceiver {

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (RemoteNotifyChunk.ACTION_DISMISS.equals(action)) {
            // CA/CB slide-dismiss: disarm (Grace, pairing
            // kept), FGS stops, no resurrection on
            // minimize. Over a live pad the local pad
            // session stays; minimise then disconnects.
            RemoteNotifyChunk.onDismissed(context);
            RemoteInstantService.stop(context, false);
            return;
        }
        if (RemoteNotifyChunk.ACTION_STOP_INSTANT
                .equals(action)) {
            // CA/CB Stop: Instant Media Control off and
            // everything goes — FGS, notification and
            // session. Pairing kept.
            new Prefs(context).setInstantMediaControl(false);
            RemoteInstantService.stop(context, false);
            RemoteGraceChunk.onInstantOff(context);
            return;
        }
        if (!RemoteNotifyChunk.ACTION_KEY.equals(action)) return;
        int key = intent.getIntExtra(
                RemoteNotifyChunk.EXTRA_KEY, 0);
        if (!RemoteNotifyChunk.allowedKey(key)) return;
        RemoteStoreChunk.Tv tv = RemoteNotifyChunk.lastTv(context);
        if (tv == null) {
            RemoteNotifyChunk.cancel(context);
            return;
        }
        final PendingResult pending = goAsync();
        boolean accepted = RemoteNotifyChunk.sendKeyCommand(
                context, tv, key, pending::finish);
        if (!accepted) pending.finish();
    }
}
