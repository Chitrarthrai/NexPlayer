package neel.nex.player.modules.backup;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.text.InputType;
import android.text.format.DateFormat;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import neel.nex.player.modules.host.ModuleHost;

/** The module screen: back up, and restore. */
final class BackupScreen {
    static final int REQ_SAVE = 7201, REQ_OPEN = 7202;
    private static final int MAX_FILE = 8 * 1024 * 1024;

    private interface Work { String run() throws IOException; }

    final FrameLayout view;
    private final Activity a;
    private final ModuleHost host;
    private final BackupModule module;
    private final ModuleHost.Palette p;
    private TextView save, restore, status;

    BackupScreen(Activity a, ModuleHost host, BackupModule module) {
        this.a = a;
        this.host = host;
        this.module = module;
        p = BackupUi.orDefault(host.palette(a));
        view = new FrameLayout(a);
        view.setBackgroundColor(p.background);
        // The module holds this screen weakly; the view keeps it alive.
        view.setTag(this);
        build();
    }

    private void build() {
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        int side = BackupUi.dp(a, 20);
        col.setPadding(side, BackupUi.dp(a, 24), side, BackupUi.dp(a, 48));
        col.addView(BackupUi.text(a, "Backup", 26, p.text, true));
        TextView sub = BackupUi.text(a, "Move to a new phone, or keep a copy", 14, p.secondary, false);
        sub.setPadding(0, BackupUi.dp(a, 3), 0, 0);
        col.addView(sub);
        status = BackupUi.text(a, "", 15, p.text, true);
        status.setPadding(0, BackupUi.dp(a, 14), 0, 0);
        status.setVisibility(TextView.GONE);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        col.addView(status);

        LinearLayout out = BackupUi.card(a, p, col, "Back up");
        final Map<String, CheckBox> boxes = choices(out, Parts.LABELS.keySet());
        save = BackupUi.soft(a, p, "Back up");
        save.setOnClickListener(v -> {
            Set<String> parts = checked(boxes);
            if (parts.isEmpty()) say("Choose at least one thing.");
            else askNewPassword(parts);
        });
        out.addView(save);

        LinearLayout in = BackupUi.card(a, p, col, "Restore");
        in.addView(BackupUi.text(a, "Nothing on this phone is deleted. Settings are replaced; "
                + "the rest is added to what you have.", 14, p.text, false));
        restore = BackupUi.soft(a, p, "Choose a backup");
        restore.setOnClickListener(v -> pick(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_OPEN));
        in.addView(restore);

        LinearLayout not = BackupUi.card(a, p, col, "Not in a backup");
        not.addView(BackupUi.text(a, "Your videos and Vault files, the modules themselves, themes, "
                + "the profile PIN, custom VLC options, and logins you typed into modules.",
                14, p.secondary, false));
        ScrollView scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        scroll.addView(col);
        view.addView(scroll);
    }

    private Map<String, CheckBox> choices(LinearLayout into, Set<String> parts) {
        Map<String, CheckBox> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : Parts.LABELS.entrySet()) {
            if (!parts.contains(e.getKey())) continue;
            CheckBox b = new CheckBox(a);
            b.setText(e.getValue());
            b.setTextSize(15);
            b.setTextColor(p.text);
            b.setButtonTintList(ColorStateList.valueOf(p.focus));
            b.setMinimumHeight(BackupUi.dp(a, 48));
            b.setPadding(BackupUi.dp(a, 8), 0, 0, 0);
            // Logins only when asked for: they need a password.
            b.setChecked(into.getTag() != null || !e.getKey().equals(ModuleHost.BACKUP_LOGINS));
            into.addView(b, BackupUi.full());
            out.put(e.getKey(), b);
        }
        return out;
    }

    private static Set<String> checked(Map<String, CheckBox> boxes) {
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, CheckBox> e : boxes.entrySet())
            if (e.getValue().isChecked()) out.add(e.getKey());
        return out;
    }

    // ---- back up ----
    private void askNewPassword(Set<String> parts) {
        boolean logins = parts.contains(ModuleHost.BACKUP_LOGINS);
        EditText one = password(logins ? "Password" : "Password (optional)");
        EditText two = password("Password again");
        passwordDialog("Protect the backup", (logins ? "" : "Without a password, anyone with the "
                        + "file can read what's in it. ")
                        + "A forgotten password can't be recovered.",
                "Continue", new EditText[]{one, two}, () -> {
                    String problem = Parts.passwordProblem(one.getText().toString(),
                            two.getText().toString(), logins);
                    if (problem == null) make(parts, chars(one));
                    return problem;
                });
    }

    private void make(Set<String> parts, char[] password) {
        run("Making the backup…", () -> {
            Set<String> hostParts = new LinkedHashSet<>(parts);
            String modules = hostParts.remove(Parts.MODULES) ? ModuleData.collect(a) : null;
            byte[] file = host.createBackup(a, hostParts, modules, password);
            java.util.Arrays.fill(password, '\0');
            if (file == null) return "The backup couldn't be made.";
            module.pending = file;
            a.runOnUiThread(() -> pick(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_TITLE, Parts.fileName(System.currentTimeMillis())), REQ_SAVE));
            return "Choose where to save it.";
        });
    }

    private void pick(Intent i, int request) {
        try {
            a.startActivityForResult(i, request);
        } catch (ActivityNotFoundException e) {
            say("This device has no app for choosing files.");
        }
    }

    void onResult(int request, Uri uri) {
        if (request == REQ_SAVE) {
            byte[] file = module.pending;
            module.pending = null;
            if (uri == null || file == null) { say("Backup not saved."); return; }
            run("Saving…", () -> {
                // "wt": a longer file it replaces must not leave its end.
                try (OutputStream o = a.getContentResolver().openOutputStream(uri, "wt")) {
                    if (o == null) throw new IOException("no stream");
                    o.write(file);
                }
                return "Backup saved.";
            });
        } else if (request == REQ_OPEN && uri != null) {
            run("Reading the backup…", () -> {
                byte[] file = read(uri);
                if (file == null) return "That file is too large to be a backup.";
                ModuleHost.BackupInfo info = host.openBackup(a, file, null);
                if (info.locked) a.runOnUiThread(() -> askPassword(file));
                else if (info.error != null) return info.error;
                else a.runOnUiThread(() -> chooseParts(file, null, info));
                return null;
            });
        }
    }

    private byte[] read(Uri uri) throws IOException {
        try (InputStream in = a.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("no stream");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) {
                if (out.size() + n > MAX_FILE) return null;
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    // ---- restore ----
    private void askPassword(byte[] file) {
        EditText one = password("Password");
        passwordDialog("This backup has a password", null, "Open", new EditText[]{one}, () -> {
            char[] pass = chars(one);
            if (pass.length == 0) return "Enter the backup's password.";
            run("Opening the backup…", () -> {
                ModuleHost.BackupInfo info = host.openBackup(a, file, pass);
                if (info.error != null) return info.error;
                a.runOnUiThread(() -> chooseParts(file, pass, info));
                return null;
            });
            return null;
        });
    }

    private void chooseParts(byte[] file, char[] password, ModuleHost.BackupInfo info) {
        if (closed()) return;
        Set<String> there = new LinkedHashSet<>(info.parts);
        if (info.moduleData != null) there.add(Parts.MODULES);
        LinearLayout box = box();
        box.addView(BackupUi.text(a, "Made " + DateFormat.getMediumDateFormat(a)
                .format(new Date(info.createdAt)) + " with NexPlayer " + info.appVersion,
                14, p.secondary, false));
        box.setTag("restore"); // everything ticked
        Map<String, CheckBox> boxes = choices(box, there);
        ScrollView scroll = new ScrollView(a);
        scroll.addView(box);
        new AlertDialog.Builder(a).setTitle("What to restore").setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Restore", (d, w) -> {
                    Set<String> want = checked(boxes);
                    if (want.isEmpty()) { say("Nothing was restored."); return; }
                    run("Restoring…", () -> {
                        boolean modules = want.remove(Parts.MODULES);
                        String problem = host.restoreBackup(a, file, password, want);
                        if (problem != null) return problem;
                        if (modules) ModuleData.restore(a, info.moduleData);
                        return "Restored. Close NexPlayer and open it again to see everything.";
                    });
                }).show();
    }

    // ---- helpers ----
    private boolean closed() { return a.isFinishing() || a.isDestroyed(); }

    /** Off the main thread, one at a time; what it returns is shown. */
    private void run(String busy, Work work) {
        say(busy);
        save.setEnabled(false);
        restore.setEnabled(false);
        new Thread(() -> {
            String result;
            try { result = work.run(); }
            catch (Exception e) { result = "That file couldn't be opened or saved."; }
            final String text = result;
            a.runOnUiThread(() -> {
                save.setEnabled(true);
                restore.setEnabled(true);
                say(text);
            });
        }, "nex-backup").start();
    }

    private void say(String s) {
        status.setText(s == null ? "" : s);
        status.setVisibility(s == null ? TextView.GONE : TextView.VISIBLE);
    }

    private LinearLayout box() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int s = BackupUi.dp(a, 24);
        box.setPadding(s, BackupUi.dp(a, 12), s, 0);
        return box;
    }

    private EditText password(String hint) {
        EditText e = new EditText(a);
        e.setHint(hint);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        return e;
    }

    private static char[] chars(EditText e) {
        char[] out = new char[e.length()];
        e.getText().getChars(0, out.length, out, 0);
        return out;
    }

    private interface Accept { String run(); }

    /** Stays open and shows why while accept returns a problem. */
    private void passwordDialog(String title, String text, String button, EditText[] fields,
                                Accept accept) {
        if (closed()) return;
        LinearLayout box = box();
        if (text != null) box.addView(BackupUi.text(a, text, 14, p.secondary, false));
        for (EditText f : fields) box.addView(f, BackupUi.full());
        TextView problem = BackupUi.text(a, "", 14, p.text, true);
        problem.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        box.addView(problem);
        ScrollView scroll = new ScrollView(a);
        scroll.addView(box);
        AlertDialog d = new AlertDialog.Builder(a).setTitle(title).setView(scroll)
                .setPositiveButton(button, null)
                .setNegativeButton(android.R.string.cancel, null).create();
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        d.getWindow().getDecorView().setFilterTouchesWhenObscured(true);
        d.setOnShowListener(x -> d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String s = accept.run();
            if (s == null) d.dismiss();
            else problem.setText(s);
        }));
        d.show();
    }
}
