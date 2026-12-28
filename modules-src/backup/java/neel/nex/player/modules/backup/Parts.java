package neel.nex.player.modules.backup;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import neel.nex.player.modules.host.ModuleHost;

/** The choices on the screen, in order, with their labels. */
final class Parts {
    /** Stored by this module, not a host part. */
    static final String MODULES = "modules";
    static final int MIN_PASSWORD = 8;

    static final Map<String, String> LABELS = new LinkedHashMap<>();
    static {
        LABELS.put(ModuleHost.BACKUP_SETTINGS, "Settings");
        LABELS.put(ModuleHost.BACKUP_FAVORITES, "Favorites");
        LABELS.put(ModuleHost.BACKUP_HISTORY, "Watch history and resume points");
        LABELS.put(ModuleHost.BACKUP_SERVERS, "Server addresses");
        LABELS.put(ModuleHost.BACKUP_LOGINS, "Server logins");
        LABELS.put(ModuleHost.BACKUP_PROFILES, "Profiles, without the PIN");
        LABELS.put(MODULES, "Watch stats, skip times and module switches");
    }

    private Parts() {}

    /** Null when the password can be used, else why not. */
    static String passwordProblem(String a, String b, boolean logins) {
        if (a.isEmpty() && b.isEmpty())
            return logins ? "Server logins need a password." : null;
        if (a.length() < MIN_PASSWORD) return "Use at least " + MIN_PASSWORD + " characters.";
        return a.equals(b) ? null : "The passwords don't match.";
    }

    static String fileName(long now) {
        return "NexPlayer-" + new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(now))
                + ".nxbackup";
    }
}
