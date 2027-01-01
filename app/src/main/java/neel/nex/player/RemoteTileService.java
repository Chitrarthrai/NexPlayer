package neel.nex.player;

import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile for the TV Remote: one tap opens
 * RemoteActivity (paired-TV list, or straight back to the
 * pad if it is already open). minSdk is 24, exactly the
 * TileService floor, so no API guard is needed.
 *
 * State is honest, refreshed whenever the panel binds
 * (onStartListening / onTileAdded / onClick):
 *  - Remote toggle off  -> STATE_UNAVAILABLE (the feature
 *    does not exist until it is switched on in Settings;
 *    RemoteActivity would finish immediately).
 *  - Toggle on, no paired TV -> STATE_INACTIVE, still
 *    tappable: it opens the list so a TV can be paired.
 *  - Toggle on + a paired TV -> STATE_ACTIVE.
 * No TV name or address is ever put on the tile.
 *
 * Manifest declaration (parent-owned): exported service,
 * BIND_QUICK_SETTINGS_TILE permission, QS_TILE intent
 * filter, ic_remote icon, remote_title label.
 */
public class RemoteTileService extends TileService {

    @Override public void onTileAdded() {
        super.onTileAdded();
        refreshTile();
    }

    @Override public void onStartListening() {
        super.onStartListening();
        refreshTile();
    }

    @Override public void onClick() {
        super.onClick();
        refreshTile();
        Tile tile = getQsTile();
        if (tile != null
                && tile.getState() == Tile.STATE_UNAVAILABLE) {
            return;
        }
        if (isLocked()) {
            unlockAndRun(this::openRemote);
        } else {
            openRemote();
        }
    }

    private void refreshTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_remote));
        tile.setLabel(getString(R.string.remote_title));
        tile.setContentDescription(getString(R.string.remote_title));
        if (!BottomNav.remoteTabShown(this)) {
            tile.setState(Tile.STATE_UNAVAILABLE);
        } else if (RemoteStoreChunk.list(this).isEmpty()) {
            tile.setState(Tile.STATE_INACTIVE);
        } else {
            tile.setState(Tile.STATE_ACTIVE);
        }
        tile.updateTile();
    }

    @SuppressWarnings("deprecation") // pre-34 Intent overload
    private void openRemote() {
        Intent intent = new Intent(this, RemoteActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        if (Build.VERSION.SDK_INT >= 34) {
            // Android 14+: the Intent overload is deprecated
            // and throws for targetSdk 34; PendingIntent is
            // the required route.
            PendingIntent pending = PendingIntent.getActivity(
                    this, 0, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            startActivityAndCollapse(pending);
        } else {
            startActivityAndCollapse(intent);
        }
    }
}
