package neel.nex.player;

import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

/** Launcher router: first run -> Welcome; Remote Mode (F) ->
 *  the paired-TV list; otherwise -> Home. A running profile
 *  keeps its own rules and lands Home, as before. */
public class MainActivity extends AppCompatActivity {
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Prefs prefs = new Prefs(this);
        // Modules are hidden in Remote Mode: never wake them.
        if (!prefs.remoteMode()) ModuleAppEvents.appStarted(this);
        Class<?> dest;
        if (!prefs.isFirstRunDone()) dest = WelcomeActivity.class;
        else if (prefs.remoteMode() && !ProfileLock.on()) dest = RemoteActivity.class;
        else dest = HomeActivity.class;
        startActivity(new Intent(this, dest));
        finish();
    }
}
