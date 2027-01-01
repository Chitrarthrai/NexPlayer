package neel.nex.player;

import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** AJ widget placement + tap redirect. Placement asks for a
 *  saved TV (one selection per widget). Regular mode with
 *  the Remote toggle off asks to enable it first; Remote
 *  Mode / toggle-on go direct. A widget tap with a valid
 *  selection redirects straight to the existing Remote pad,
 *  cold app included — no duplicate page. */
public class RemoteWidgetConfigActivity extends ThemedActivity {
    private int widgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
    private boolean openMode;
    private boolean handledOpen;
    private boolean returningFromRemote;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setResult(RESULT_CANCELED);
        Intent intent = getIntent();
        widgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                intent.getIntExtra(RemoteWidgetProvider.EXTRA_WIDGET_ID,
                        AppWidgetManager.INVALID_APPWIDGET_ID));
        openMode = intent.getBooleanExtra(
                RemoteWidgetProvider.EXTRA_OPEN, false);
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish(); return;
        }
        showFlow();
    }
    @Override protected void onResume() {
        super.onResume();
        // Returning from pairing a first TV: refresh the list.
        if (returningFromRemote && !handledOpen && !isFinishing()) {
            returningFromRemote = false;
            showFlow();
        }
    }
    private void showFlow() {
        if (ProfileLock.on()) {
            Toast.makeText(this, R.string.profile_blocked,
                    Toast.LENGTH_SHORT).show();
            finish(); return;
        }
        if (!BottomNav.remoteTabShown(this)) {
            askEnable(); return;
        }
        if (openMode) {
            RemoteStoreChunk.Tv tv =
                    RemoteWidgetProvider.selectedTv(this, widgetId);
            if (tv != null) { openPad(tv); return; }
        }
        showTvList();
    }
    private void askEnable() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.widget_nexremote_enable_title)
                .setMessage(R.string.widget_nexremote_enable_msg)
                .setNegativeButton(android.R.string.cancel,
                        (d, w) -> finish())
                .setPositiveButton(R.string.widget_nexremote_enable,
                        (d, w) -> {
                            RemoteStoreChunk.noteEnabled();
                            new Prefs(this).setRemoteTabShown(true);
                            showFlow();
                        })
                .setOnCancelListener(d -> finish())
                .show();
    }
    private void showTvList() {
        List<RemoteStoreChunk.Tv> tvs = RemoteStoreChunk.list(this);
        if (tvs.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.app_name_nexremote)
                    .setMessage(R.string.widget_nexremote_no_tv)
                    .setNegativeButton(android.R.string.cancel,
                            (d, w) -> finish())
                    .setPositiveButton(R.string.widget_nexremote_open_remote,
                            (d, w) -> {
                                returningFromRemote = true;
                                // CD: NEW_TASK so the pad lands
                                // in the normal app task, never
                                // this excluded trampoline task.
                                startActivity(new Intent(
                                        this, RemoteActivity.class)
                                        .addFlags(Intent
                                                .FLAG_ACTIVITY_NEW_TASK
                                                | Intent
                                                .FLAG_ACTIVITY_SINGLE_TOP
                                                | Intent
                                                .FLAG_ACTIVITY_REORDER_TO_FRONT));
                            })
                    .setOnCancelListener(d -> finish())
                    .show();
            return;
        }
        String[] labels = new String[tvs.size()];
        for (int i = 0; i < tvs.size(); i++) labels[i] = tvs.get(i).label();
        ListView list = new ListView(this);
        list.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, labels));
        TextView title = new TextView(this);
        title.setText(R.string.widget_nexremote_pick_tv);
        title.setTextSize(20); title.setPadding(48, 36, 48, 12);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setCustomTitle(title).setView(list)
                .setNegativeButton(android.R.string.cancel,
                        (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .create();
        list.setOnItemClickListener((p, v, pos, id) -> {
            RemoteStoreChunk.Tv tv = tvs.get(pos);
            RemoteWidgetProvider.saveSelection(this, widgetId, tv);
            RemoteWidgetProvider.updateOne(this,
                    AppWidgetManager.getInstance(this), widgetId);
            dialog.dismiss();
            if (openMode) { openPad(tv); return; }
            Intent result = new Intent();
            result.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
            setResult(RESULT_OK, result);
            finish();
        });
        dialog.show();
    }
    private void openPad(RemoteStoreChunk.Tv tv) {
        handledOpen = true;
        Intent pad = new Intent(this, RemoteActivity.class);
        pad.putExtra(RemoteActivity.EXTRA_WIDGET_TV_TAG,
                RemoteIdentityChunk.hostTag(tv.host));
        pad.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        startActivity(pad);
        finish();
    }
}
