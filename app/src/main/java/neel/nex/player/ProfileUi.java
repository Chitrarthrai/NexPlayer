package neel.nex.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;

/** Host-drawn PIN dialogs and Home's lock button. The PIN is typed here
 *  only; no module ever sees it. */
final class ProfileUi {
    private interface PinCheck { boolean run(String pin); }

    private ProfileUi() {}

    /** Home while a profile runs: the header's module spot becomes the
     *  lock, and what the profile can't open is gone. */
    static void applyHome(final Activity a) {
        ProfileRules r = ProfileLock.active();
        if (r == null) return;
        TextView sub = a.findViewById(R.id.tvHomeSubtitle);
        if (sub != null) sub.setText(a.getString(R.string.profile_running, r.name));
        boolean usb = r.only == null;
        show(a, R.id.btnLocal, r.network);
        show(a, R.id.homeGapLocal, r.network);
        show(a, R.id.btnAddServer, false);
        show(a, R.id.btnNetworkStream, r.network);
        show(a, R.id.homeGapStream, false);
        show(a, R.id.btnUsb, usb);
        show(a, R.id.sectionStreams, usb);
    }

    private static void show(Activity a, int id, boolean on) {
        View v = a.findViewById(id);
        if (v != null) v.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    static void bindLock(final Activity a, ImageButton button) {
        button.setImageResource(R.drawable.ic_lock);
        button.setColorFilter(Themes.color(a, R.attr.nexAccentFg));
        button.setContentDescription(a.getString(R.string.profile_end_desc));
        button.setVisibility(View.VISIBLE);
        button.setOnClickListener(v -> askToEnd(a));
    }

    static void askToEnd(final Activity a) {
        if (ProfileLock.fingerprint(a) && fingerprintReady(a) && a instanceof FragmentActivity) {
            new BiometricPrompt((FragmentActivity) a, ContextCompat.getMainExecutor(a),
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(
                                BiometricPrompt.AuthenticationResult result) {
                            ProfileLock.end(a);
                        }
                        @Override public void onAuthenticationError(int code, CharSequence msg) {
                            if (code == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                                    || code == BiometricPrompt.ERROR_LOCKOUT
                                    || code == BiometricPrompt.ERROR_LOCKOUT_PERMANENT) askPinToEnd(a);
                        }
                    }).authenticate(new BiometricPrompt.PromptInfo.Builder()
                    .setTitle(a.getString(R.string.profile_end_title))
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .setNegativeButtonText(a.getString(R.string.profile_use_pin))
                    .build());
            return;
        }
        askPinToEnd(a);
    }

    static boolean fingerprintReady(Activity a) {
        return BiometricManager.from(a).canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS;
    }

    private static void askPinToEnd(Activity a) {
        pinDialog(a, R.string.profile_end_title, R.string.profile_end_button, null,
                pin -> ProfileLock.checkPin(a, pin), pin -> ProfileLock.end(a));
    }

    private interface Done { void run(String pin); }

    /** First PIN: type it twice. Changing it asks for the old one first. */
    static void setPin(final Activity a, final Runnable done) {
        if (ProfileLock.on()) return;
        Runnable choose = () -> pinDialog(a, R.string.profile_pin_new, R.string.profile_next,
                a.getString(R.string.profile_pin_warning), ProfileLock::validPin,
                first -> pinDialog(a, R.string.profile_pin_repeat, R.string.profile_save, null,
                        first::equals, same -> new Thread(() -> {
                            boolean ok = ProfileLock.setPin(a, same);
                            a.runOnUiThread(() -> {
                                if (!ok) toast(a, R.string.profile_pin_failed);
                                if (done != null && !a.isDestroyed()) done.run();
                            });
                        }, "nex-pin").start()));
        if (!ProfileLock.hasPin(a)) { choose.run(); return; }
        pinDialog(a, R.string.profile_pin_current, R.string.profile_next, null,
                pin -> ProfileLock.checkPin(a, pin), pin -> choose.run());
    }

    private static void toast(Activity a, int text) {
        android.widget.Toast.makeText(a, text, android.widget.Toast.LENGTH_LONG).show();
    }

    /** One PIN field. The check runs off the main thread; a wrong PIN
     *  keeps the dialog open and says why. */
    private static void pinDialog(final Activity a, int title, int button, String note,
                                  final PinCheck check, final Done done) {
        if (a.isFinishing() || a.isDestroyed()) return;
        // Never saved to or offered by a password manager: whoever holds
        // the phone could end the profile with it. importantForAutofill
        // isn't enough, newer Android versions ask about such fields too.
        final EditText et = new EditText(a) {
            @Override public int getAutofillType() { return View.AUTOFILL_TYPE_NONE; }
        };
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(ProfileLock.MAX_PIN)});
        et.setHint(a.getString(R.string.profile_pin_hint, ProfileLock.MIN_PIN, ProfileLock.MAX_PIN));
        DialogInputs.style(et);
        final TextView message = new TextView(a);
        message.setTextSize(14);
        message.setTextColor(Themes.color(a, R.attr.nexText2));
        message.setText(note == null ? "" : note);
        message.setVisibility(note == null ? View.GONE : View.VISIBLE);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        DialogInputs.padDialog(box);
        box.addView(et);
        box.addView(message);
        DialogInputs.topMargin(message, 12);
        final AlertDialog d = new AlertDialog.Builder(a).setTitle(title).setView(box)
                .setPositiveButton(button, null)
                .setNegativeButton(R.string.browser_cancel, null).create();
        SecUtil.guardSensitiveWindow(d.getWindow());
        if (d.getWindow() != null) d.getWindow().setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.setOnShowListener(x -> {
            final Button ok = d.getButton(DialogInterface.BUTTON_POSITIVE);
            et.requestFocus();
            ok.setOnClickListener(v -> {
                final String pin = et.getText().toString();
                long wait = ProfileLock.waitLeftMs(a);
                if (wait > 0) { say(message, waitText(a, wait)); return; }
                if (!ProfileLock.validPin(pin)) {
                    say(message, a.getString(R.string.profile_pin_hint,
                            ProfileLock.MIN_PIN, ProfileLock.MAX_PIN));
                    return;
                }
                ok.setEnabled(false);
                new Thread(() -> {
                    final boolean right = check.run(pin);
                    a.runOnUiThread(() -> {
                        if (a.isDestroyed() || !d.isShowing()) return;
                        ok.setEnabled(true);
                        if (right) { d.dismiss(); done.run(pin); return; }
                        et.setText("");
                        long left = ProfileLock.waitLeftMs(a);
                        say(message, left > 0 ? waitText(a, left) : a.getString(R.string.profile_pin_wrong));
                    });
                }, "nex-pin").start();
            });
        });
        d.show();
    }

    private static void say(TextView v, String s) {
        v.setText(s);
        v.setVisibility(View.VISIBLE);
    }

    private static String waitText(Activity a, long ms) {
        int s = (int) ((ms + 999) / 1000);
        return s < 60 ? a.getResources().getQuantityString(R.plurals.profile_wait_s, s, s)
                : a.getResources().getQuantityString(R.plurals.profile_wait_m, (s + 59) / 60, (s + 59) / 60);
    }
}
