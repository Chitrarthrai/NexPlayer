package neel.nex.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Launcher-icon migration heal on app update.
 *
 *  Pre-7.0.0 a module theme could enable the .LauncherShuriken
 *  or .LauncherCloud alias and explicitly disable
 *  .LauncherDefault; that disabled state persists across an
 *  update, but 7.0.0 deleted the Shuriken/Cloud aliases. Such
 *  an upgrade would leave NO enabled launcher entry, and the
 *  AppIcons.reconcile() in NexPlayerApp could never run
 *  because the user has no icon to launch from. Android sends
 *  MY_PACKAGE_REPLACED to the updated package itself, so this
 *  receiver starts the process once after every update and
 *  reconciles the alias to the saved Settings > Icons choice
 *  (Stock when none). No-op when already correct. The same
 *  heal covers any future alias removal. Exported=false:
 *  MY_PACKAGE_REPLACED is a protected system broadcast, only
 *  the system can send it. */
public class IconReconcileReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent != null
                && Intent.ACTION_MY_PACKAGE_REPLACED.equals(
                        intent.getAction())) {
            AppIcons.reconcile(context);
        }
    }
}
