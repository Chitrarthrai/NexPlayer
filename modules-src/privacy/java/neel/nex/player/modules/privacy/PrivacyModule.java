package neel.nex.player.modules.privacy;

import android.app.Activity;
import android.content.Intent;
import android.view.View;

import java.lang.ref.WeakReference;

import neel.nex.player.modules.host.ModuleHost;
import neel.nex.player.modules.host.NexModule;

/** Privacy: Kids and Guest profiles. This module only edits them; the
 *  host stores them and does all the locking. */
public final class PrivacyModule implements NexModule {
    private ModuleHost host;
    /** Kept here, not in the screen: it survives a rotation. */
    Draft draft;
    private WeakReference<PrivacyScreen> screen = new WeakReference<>(null);

    @Override public void onLoad(ModuleHost h) { host = h; }

    @Override public View createScreen(Activity activity) {
        PrivacyScreen s = new PrivacyScreen(activity, host, this);
        screen = new WeakReference<>(s);
        return s.view;
    }

    @Override public void onScreenResume() {
        PrivacyScreen s = screen.get();
        if (s != null) s.refresh();
    }
    @Override public void onScreenPause() {}

    @Override public boolean onBackPressed() {
        PrivacyScreen s = screen.get();
        if (draft == null || s == null) return false;
        s.closeEditor();
        return true;
    }

    @Override public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != PrivacyScreen.REQ_FOLDER || resultCode != Activity.RESULT_OK
                || data == null || draft == null) return;
        draft.add(data.getStringExtra(ModuleHost.EXTRA_PICKED_FOLDER));
    }

    @Override public String itemMenuLabel() { return null; }
    @Override public void onItemMenu(Activity activity, java.io.File root, boolean isDirectory,
                                     String displayName, Runnable onDone) {}

    @Override public String removalPrompt(Activity activity) {
        return "Your profiles and their PIN will be deleted. Your files stay.";
    }

    /** The host deletes the profiles and PIN itself. */
    @Override public int[] onRemove(Activity activity, ModuleHost.Progress progress,
                                    String[] errorOut) {
        return new int[]{0, 0};
    }

    @Override public void lock() {}
}
