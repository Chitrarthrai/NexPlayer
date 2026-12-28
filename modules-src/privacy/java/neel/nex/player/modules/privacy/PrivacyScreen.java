package neel.nex.player.modules.privacy;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import neel.nex.player.modules.host.ModuleHost;

/** The module screen: the profiles, or the editor for one of them.
 *  Rebuilt after every change and each time the screen comes back. */
final class PrivacyScreen {
    static final int REQ_FOLDER = 7101;
    private static final int BOTTOM_CLEARANCE_DP = 48;

    final FrameLayout view;
    private final Activity a;
    private final ModuleHost host;
    private final PrivacyModule module;
    private final ScrollView scroll;

    PrivacyScreen(Activity a, ModuleHost host, PrivacyModule module) {
        this.a = a;
        this.host = host;
        this.module = module;
        view = new FrameLayout(a);
        scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        view.addView(scroll);
        // The module holds this screen weakly; the view keeps it alive.
        view.setTag(this);
        refresh();
    }

    void refresh() {
        ModuleHost.Palette p = PrivacyUi.orDefault(host.palette(a));
        view.setBackgroundColor(p.background);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        int side = PrivacyUi.dp(a, 20);
        col.setPadding(side, PrivacyUi.dp(a, 24), side, PrivacyUi.dp(a, BOTTOM_CLEARANCE_DP));
        if (module.draft == null) list(p, col);
        else editor(p, col, module.draft);
        int y = scroll.getScrollY();
        scroll.removeAllViews();
        scroll.addView(col);
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    private void title(ModuleHost.Palette p, LinearLayout col, String title, String sub) {
        col.addView(PrivacyUi.text(a, title, 26, p.text, true));
        TextView t = PrivacyUi.text(a, sub, 14, p.secondary, false);
        t.setPadding(0, PrivacyUi.dp(a, 3), 0, 0);
        col.addView(t);
    }

    // ---- the profiles ----
    private void list(ModuleHost.Palette p, LinearLayout col) {
        title(p, col, "Privacy", "Hand over your phone without handing over everything");
        List<ModuleHost.Profile> all = host.profiles(a);
        boolean pin = host.hasProfilePin(a);
        if (!pin) {
            LinearLayout card = PrivacyUi.card(a, p, col, "First, choose a PIN");
            card.addView(PrivacyUi.text(a, "You'll type it to end a profile. "
                    + "Nobody else should know it.", 14, p.text, false));
            TextView set = PrivacyUi.soft(a, p, "Choose a PIN");
            set.setOnClickListener(v -> host.setProfilePin(a, this::refresh));
            card.addView(set);
        }
        if (Draft.find(all, Draft.KIDS) == null)
            template(p, col, Draft.kids(), "Only the folders you choose. No network.");
        if (Draft.find(all, Draft.GUEST) == null)
            template(p, col, Draft.guest(), "Everything except the folders you hide. "
                    + "Your history isn't shown.");
        for (ModuleHost.Profile q : all) profile(p, col, q, pin);

        TextView add = PrivacyUi.link(a, p, "Add a profile");
        add.setOnClickListener(v -> edit(Draft.blank(host.profiles(a))));
        col.addView(add);

        if (pin) lockCard(p, col);

        LinearLayout about = PrivacyUi.card(a, p, col, "While a profile runs");
        about.addView(PrivacyUi.text(a, "NexPlayer shows only what the profile allows. "
                + "Settings, modules, deleting and sharing are closed, and nothing played is "
                + "saved to your history. Tap the lock on Home and enter the PIN to end it.",
                14, p.text, false));
        TextView limits = PrivacyUi.text(a, "Other apps, like Gallery or Files, can still open "
                + "your files. If you forget the PIN while a profile runs, the only way out is "
                + "clearing NexPlayer's data, which also deletes files in the Vault.",
                14, p.secondary, false);
        limits.setPadding(0, PrivacyUi.dp(a, 10), 0, 0);
        about.addView(limits);
    }

    private void template(ModuleHost.Palette p, LinearLayout col, Draft d, String text) {
        LinearLayout card = PrivacyUi.card(a, p, col, d.name);
        card.addView(PrivacyUi.text(a, text, 14, p.text, false));
        TextView set = PrivacyUi.soft(a, p, "Set up");
        set.setContentDescription("Set up " + d.name);
        set.setOnClickListener(v -> edit(d));
        card.addView(set);
    }

    private void profile(ModuleHost.Palette p, LinearLayout col, ModuleHost.Profile q, boolean pin) {
        LinearLayout card = PrivacyUi.card(a, p, col, q.name);
        card.addView(PrivacyUi.text(a, Draft.summary(q), 14, p.text, false));
        LinearLayout row = new LinearLayout(a);
        TextView start = PrivacyUi.soft(a, p, "Start");
        start.setContentDescription("Start " + q.name);
        start.setEnabled(pin);
        start.setOnClickListener(v -> confirm("Start " + q.name + "? You'll need your PIN to end it.",
                "Start", () -> say(host.startProfile(a, q.id))));
        row.addView(start);
        TextView edit = PrivacyUi.soft(a, p, "Edit");
        edit.setContentDescription("Edit " + q.name);
        edit.setOnClickListener(v -> edit(Draft.of(q)));
        ((LinearLayout.LayoutParams) edit.getLayoutParams()).leftMargin = PrivacyUi.dp(a, 10);
        row.addView(edit);
        card.addView(row);
    }

    private void lockCard(ModuleHost.Palette p, LinearLayout col) {
        LinearLayout card = PrivacyUi.card(a, p, col, "Ending a profile");
        Switch sw = switchRow(p, card, "Use fingerprint too", host.profileFingerprint(a));
        sw.setOnCheckedChangeListener((b, on) -> {
            if (host.setProfileFingerprint(a, on) || !on) return;
            b.setChecked(false);
            say("Add a fingerprint in Android Settings first.");
        });
        TextView hint = PrivacyUi.text(a, "Anyone whose fingerprint opens this phone can then "
                + "end a profile.", 13, p.secondary, false);
        card.addView(hint);
        TextView change = PrivacyUi.soft(a, p, "Change PIN");
        change.setOnClickListener(v -> host.setProfilePin(a, this::refresh));
        card.addView(change);
    }

    // ---- the editor ----
    private void edit(Draft d) {
        module.draft = d;
        scroll.scrollTo(0, 0);
        refresh();
    }

    void closeEditor() {
        module.draft = null;
        hideKeyboard();
        scroll.scrollTo(0, 0);
        refresh();
    }

    private void editor(ModuleHost.Palette p, LinearLayout col, Draft d) {
        title(p, col, d.saved ? "Edit profile" : "New profile", "Changes apply when you save");

        LinearLayout nameCard = PrivacyUi.card(a, p, col, "Name");
        EditText name = new EditText(a);
        name.setText(d.name);
        name.setHint("Kids, Guest, Grandma…");
        name.setContentDescription("Profile name");
        name.setTextColor(p.text);
        name.setHintTextColor(p.secondary);
        name.setBackgroundTintList(ColorStateList.valueOf(p.focus));
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        name.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int n) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { d.name = s.toString(); }
        });
        nameCard.addView(name, PrivacyUi.full());

        LinearLayout card = PrivacyUi.card(a, p, col, "Folders on this phone");
        LinearLayout modes = new LinearLayout(a);
        mode(p, modes, d, "Only these", true);
        mode(p, modes, d, "All except", false);
        card.addView(modes, PrivacyUi.full());
        List<String> folders = new ArrayList<>(d.folders());
        if (folders.isEmpty()) {
            TextView none = PrivacyUi.text(a, d.onlyChosen ? "Add at least one folder."
                    : "Nothing is hidden yet.", 14, p.secondary, false);
            none.setPadding(0, PrivacyUi.dp(a, 12), 0, 0);
            card.addView(none);
        }
        for (String f : folders) folderRow(p, card, d, f);
        TextView add = PrivacyUi.soft(a, p, "Add a folder");
        add.setOnClickListener(v -> host.pickFolder(a, REQ_FOLDER));
        card.addView(add);

        LinearLayout net = PrivacyUi.card(a, p, col, null);
        switchRow(p, net, "Servers and network", d.network)
                .setOnCheckedChangeListener((b, on) -> d.network = on);
        net.addView(PrivacyUi.text(a, "All your servers, with the logins you saved. "
                + "Folder rules don't apply there.", 13, p.secondary, false));

        TextView save = PrivacyUi.choice(a, p, "Save", true);
        save.setLayoutParams(PrivacyUi.full());
        ((LinearLayout.LayoutParams) save.getLayoutParams()).topMargin = PrivacyUi.dp(a, 20);
        save.setOnClickListener(v -> {
            String problem = host.saveProfile(a, d.toProfile());
            if (problem == null) closeEditor();
            else say(problem);
        });
        col.addView(save);
        TextView cancel = PrivacyUi.link(a, p, "Cancel");
        cancel.setOnClickListener(v -> closeEditor());
        col.addView(cancel);
        if (!d.saved) return;
        TextView delete = PrivacyUi.link(a, p, "Delete this profile");
        delete.setOnClickListener(v -> confirm("Delete this profile? Your files stay.",
                "Delete", () -> {
                    if (host.deleteProfile(a, d.id)) closeEditor();
                    else say("The profile couldn't be deleted.");
                }));
        col.addView(delete);
    }

    private void mode(ModuleHost.Palette p, LinearLayout row, Draft d, String label, boolean only) {
        TextView t = PrivacyUi.choice(a, p, label, d.onlyChosen == only);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (row.getChildCount() > 0) lp.leftMargin = PrivacyUi.dp(a, 6);
        t.setOnClickListener(v -> {
            d.onlyChosen = only;
            refresh();
        });
        row.addView(t, lp);
    }

    private void folderRow(ModuleHost.Palette p, LinearLayout card, Draft d, String path) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, PrivacyUi.dp(a, 10), 0, 0);
        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(PrivacyUi.text(a, Draft.folderName(path), 16, p.text, true));
        texts.addView(PrivacyUi.text(a, path, 12, p.secondary, false));
        row.addView(texts, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView remove = PrivacyUi.soft(a, p, "Remove");
        remove.setContentDescription("Remove " + Draft.folderName(path));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) remove.getLayoutParams();
        lp.topMargin = 0;
        lp.leftMargin = PrivacyUi.dp(a, 10);
        remove.setOnClickListener(v -> {
            d.folders().remove(path);
            refresh();
        });
        row.addView(remove);
        card.addView(row, PrivacyUi.full());
    }

    // ---- helpers ----
    private Switch switchRow(ModuleHost.Palette p, LinearLayout card, String label, boolean on) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(PrivacyUi.text(a, label, 15, p.text, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = PrivacyUi.toggle(a, p);
        sw.setContentDescription(label);
        sw.setChecked(on);
        row.addView(sw);
        card.addView(row, PrivacyUi.full());
        return sw;
    }

    private void confirm(String message, String action, Runnable run) {
        new AlertDialog.Builder(a).setMessage(message)
                .setPositiveButton(action, (d, w) -> run.run())
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void say(String s) {
        if (s != null) Toast.makeText(a, s, Toast.LENGTH_LONG).show();
    }

    private void hideKeyboard() {
        android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager)
                a.getSystemService(Activity.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }
}
