package neel.nex.player.modules.backup;

import android.app.Activity;
import android.content.Intent;
import android.view.View;

import java.lang.ref.WeakReference;

import neel.nex.player.modules.host.ModuleHost;
import neel.nex.player.modules.host.NexModule;

/** Backup: saves NexPlayer's settings, favorites, history and servers to
 *  one file the user keeps, and brings them back. The host makes and reads
 *  the file. */
public final class BackupModule implements NexModule {
    private ModuleHost host;
    private WeakReference<BackupScreen> screen = new WeakReference<>(null);
    /** Made, waiting for the user to choose where it goes. Kept here so it
     *  survives the file picker recreating the screen. */
    byte[] pending;

    @Override public void onLoad(ModuleHost h) { host = h; }

    @Override public View createScreen(Activity activity) {
        BackupScreen s = new BackupScreen(activity, host, this);
        screen = new WeakReference<>(s);
        return s.view;
    }

    @Override public void onScreenResume() {}
    @Override public void onScreenPause() {}
    @Override public boolean onBackPressed() { return false; }

    @Override public void onActivityResult(int requestCode, int resultCode, Intent data) {
        BackupScreen s = screen.get();
        if (s != null) s.onResult(requestCode,
                resultCode == Activity.RESULT_OK && data != null ? data.getData() : null);
    }

    @Override public String itemMenuLabel() { return null; }
    @Override public void onItemMenu(Activity activity, java.io.File root, boolean isDirectory,
                                     String displayName, Runnable onDone) {}

    @Override public String removalPrompt(Activity activity) {
        return "Backup files you saved stay where they are.";
    }

    @Override public int[] onRemove(Activity activity, ModuleHost.Progress progress,
                                    String[] errorOut) {
        pending = null;
        return new int[]{0, 0};
    }

    @Override public void lock() {}
}
