package neel.nex.player;

import java.util.List;

/** What a module may do, in plain words, for both install screens.
 *  A name this app doesn't know is shown as written, never dropped. */
final class ModulePermissions {
    private ModulePermissions() {}

    static String label(String permission) {
        switch (permission) {
            case "player-events": return "See which videos you play, and when";
            case "player-controls": return "Control the video player";
            case "media-info": return "Read details of your video files";
            case "app-update": return "Offer NexPlayer updates to install";
            case "lan-media": return "Find and browse media servers on your Wi-Fi";
            case "lan-server": return "Share files from this phone on your Wi-Fi";
            case "network-state": return "See your Wi-Fi network details";
            case "smb-login": return "Read your saved server passwords (official modules only)";
            case "profile-lock": return "Lock NexPlayer to a profile, with a PIN (official modules only)";
            case "app-backup": return "Back up and restore your settings, history and saved server logins (official modules only)";
            case "cast": return "Find TVs on your Wi-Fi and play videos on them";
            case "home-actions": return "Add a button on Home";
            case "item-menu": return "Add actions to a file's menu";
            case "foreground-service": return "Keep working in the background, with a notification";
            case "folder-picker": return "Ask you to choose a folder";
            case "file-picker": return "Ask you to choose files";
            case "play-for-me": return "Play its own videos in NexPlayer";
            case "private-storage": return "Keep its own files inside NexPlayer";
            case "biometric": return "Ask for your fingerprint or face";
            case "theme": return "Change how NexPlayer looks";
            default: return permission;
        }
    }

    static String describe(List<String> permissions) {
        if (permissions == null || permissions.isEmpty())
            return "This module asks for no special access.";
        StringBuilder sb = new StringBuilder("This module can:");
        for (String p : permissions) sb.append("\n• ").append(label(p));
        return sb.toString();
    }
}
