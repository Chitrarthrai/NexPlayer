package neel.nex.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;

/**
 * Audio focus + becoming-noisy for the VIDEO player, mirroring
 * the audio service (AudioNotifyChunk): without it a call or
 * another app taking focus never paused the video, and a
 * Bluetooth/wired disconnect could blast audio from the phone
 * speaker. Policy matches the player's never-auto-resume rule:
 * LOSS / TRANSIENT / CAN_DUCK / noisy all pause via the
 * callback and nothing resumes on GAIN — Play is the user's
 * call. Ducking by volume is deliberately not used: in-app
 * volume is always 100 and a stuck duck volume is its own bug.
 * Main-thread confined (player activity lifecycle).
 */
final class PlayerAudioFocus {
    interface PauseCallback {
        /** Focus lost / output became noisy: pause if playing. */
        void onFocusPause();
    }

    private final Context app;
    private final PauseCallback callback;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean held;
    private boolean noisyRegistered;

    private final AudioManager.OnAudioFocusChangeListener listener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override public void onAudioFocusChange(int change) {
                    if (change == AudioManager.AUDIOFOCUS_LOSS
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                        held = false;
                        callback.onFocusPause();
                    }
                    // GAIN: never auto-resume (player rule).
                }
            };

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                callback.onFocusPause();
            }
        }
    };

    PlayerAudioFocus(Context context, PauseCallback callback) {
        this.app = context.getApplicationContext();
        this.callback = callback;
    }

    /** Request focus before playback starts/resumes. Idempotent.
     *  The result is not used to block playback (a delayed/failed
     *  grant during e.g. a call still ends with the LOSS pause
     *  above when the system arbitrates); requesting is what
     *  makes other apps pause and makes loss events arrive. */
    void request() {
        try {
            if (audioManager == null) {
                audioManager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            }
            if (audioManager == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (focusRequest == null) {
                    AudioAttributes attrs = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build();
                    focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(attrs)
                            .setOnAudioFocusChangeListener(listener)
                            .build();
                }
                audioManager.requestAudioFocus(focusRequest);
            } else {
                audioManager.requestAudioFocus(listener,
                        AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
            held = true;
            registerNoisy();
        } catch (Exception ignored) {}
    }

    /** Abandon focus + noisy receiver (user pause, background,
     *  destroy). Idempotent; a later request() re-arms both. */
    void abandon() {
        try {
            if (audioManager != null && held) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                    audioManager.abandonAudioFocusRequest(focusRequest);
                } else {
                    audioManager.abandonAudioFocus(listener);
                }
            }
        } catch (Exception ignored) {}
        held = false;
        unregisterNoisy();
    }

    private void registerNoisy() {
        if (noisyRegistered) return;
        try {
            IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(noisyReceiver, filter);
            }
            noisyRegistered = true;
        } catch (Exception ignored) {}
    }

    private void unregisterNoisy() {
        if (!noisyRegistered) return;
        noisyRegistered = false;
        try { app.unregisterReceiver(noisyReceiver); } catch (Exception ignored) {}
    }
}
