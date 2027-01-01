package neel.nex.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * BH: sleep-timer alarm. Non-exported; only our own
 * immutable alarm PendingIntent reaches it. goAsync keeps
 * the process for the bounded verified-power-off probe
 * (RemoteSleepChunk): reachable + TV-reported on, or no
 * key is sent at all.
 */
public class RemoteSleepReceiver extends BroadcastReceiver {

    @Override public void onReceive(Context context,
                                    Intent intent) {
        if (intent == null) return;
        long token = intent.getLongExtra(
                RemoteSleepChunk.EXTRA_TOKEN, 0L);
        if (RemoteSleepChunk.ACTION_PRE.equals(
                intent.getAction())) {
            // BQ: widget pill final-seconds swap + fade.
            final PendingResult pending = goAsync();
            RemoteSleepChunk.onPreExpiry(context, token,
                    intent.getLongExtra(
                            RemoteSleepChunk.EXTRA_TRIGGER_AT,
                            0L),
                    pending::finish);
            return;
        }
        if (!RemoteSleepChunk.ACTION_FIRE.equals(
                intent.getAction())) {
            return;
        }
        final PendingResult pending = goAsync();
        RemoteSleepChunk.onFire(context, token,
                pending::finish);
    }
}
