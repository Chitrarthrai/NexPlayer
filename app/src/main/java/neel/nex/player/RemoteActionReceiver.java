package neel.nex.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * A/G: TV Remote notification buttons. Non-exported; only
 * our own immutable PendingIntents reach it. A tap fades the
 * button (RemoteNotifyChunk), then wakes + reconnects +
 * sends the toggle key + pauses. goAsync keeps the process
 * for the bounded one-shot; the key itself is queued with
 * the pad's wake/replay rule, so a slow wake still lands
 * while the process lives.
 */
public class RemoteActionReceiver extends BroadcastReceiver {

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (RemoteNotifyChunk.ACTION_DISMISS.equals(action)) {
            RemoteNotifyChunk.onDismissed(context);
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
        // AI: reconnect starts before the fade repost, so
        // notification rendering never delays the key path.
        boolean accepted = RemoteNotifyChunk.sendOneShot(
                context, tv, key, pending::finish);
        if (!accepted) pending.finish();
        else RemoteNotifyChunk.fadeTap(context, key);
    }
}
