package neel.nex.player.modules.privacy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import neel.nex.player.modules.host.ModuleHost;

/** A profile being edited, and the wording for one. */
final class Draft {
    static final String KIDS = "kids", GUEST = "guest";

    final String id;
    /** Already saved once (it can be deleted). */
    final boolean saved;
    String name;
    /** true: only {@link #only}; false: everything except {@link #hidden}. */
    boolean onlyChosen;
    final List<String> only = new ArrayList<>(), hidden = new ArrayList<>();
    boolean network;

    private Draft(String id, String name, boolean saved) {
        this.id = id;
        this.name = name;
        this.saved = saved;
    }

    static Draft kids() {
        Draft d = new Draft(KIDS, "Kids", false);
        d.onlyChosen = true;
        return d;
    }

    static Draft guest() { return new Draft(GUEST, "Guest", false); }

    /** A new profile, with an id no saved one has. */
    static Draft blank(List<ModuleHost.Profile> all) {
        int n = 1;
        while (find(all, "profile-" + n) != null) n++;
        Draft d = new Draft("profile-" + n, "", false);
        d.onlyChosen = true;
        return d;
    }

    static Draft of(ModuleHost.Profile p) {
        Draft d = new Draft(p.id, p.name, true);
        d.onlyChosen = p.onlyFolders != null;
        if (p.onlyFolders != null) d.only.addAll(p.onlyFolders);
        d.hidden.addAll(p.hiddenFolders);
        d.network = p.network;
        return d;
    }

    static ModuleHost.Profile find(List<ModuleHost.Profile> all, String id) {
        for (ModuleHost.Profile p : all) if (p.id.equals(id)) return p;
        return null;
    }

    List<String> folders() { return onlyChosen ? only : hidden; }

    void add(String folder) {
        if (folder != null && !folder.isEmpty() && !folders().contains(folder)) folders().add(folder);
    }

    ModuleHost.Profile toProfile() {
        return new ModuleHost.Profile(id, name.trim(), onlyChosen ? only : null,
                onlyChosen ? null : hidden, network);
    }

    static String folderName(String path) {
        String p = path;
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if (p.equals("/storage/emulated/0")) return "Internal storage";
        return p.substring(p.lastIndexOf('/') + 1);
    }

    /** "Only Cartoons and Songs. No network." */
    static String summary(ModuleHost.Profile p) {
        String folders;
        if (p.onlyFolders != null) folders = "Only " + names(p.onlyFolders);
        else if (p.hiddenFolders.isEmpty()) folders = "All folders";
        else folders = "Everything except " + names(p.hiddenFolders);
        return folders + (p.network ? ". Network on." : ". No network.");
    }

    static String names(List<String> paths) {
        int n = paths.size();
        if (n == 0) return "nothing";
        if (n == 1) return folderName(paths.get(0));
        if (n == 2) return folderName(paths.get(0)) + " and " + folderName(paths.get(1));
        return String.format(Locale.ROOT, "%s, %s and %d more",
                folderName(paths.get(0)), folderName(paths.get(1)), n - 2);
    }
}
