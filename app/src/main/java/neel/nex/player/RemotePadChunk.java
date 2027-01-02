package neel.nex.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.graphics.Color;
import android.os.Build;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsAnimationCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/**
 * Remote page 2: the full-page remote. Sleep timer top-left
 * (Back closes the pad; no X), theme-accent device pill
 * exact centre (TV name + dropdown: Select device /
 * Disconnect / Swipe control / D-pad control with a check on
 * the active style), power top-right, Open-keyboard pill, big
 * circular D-pad or swipe pad, Back/Home/Apps row (Apps opens
 * the frosted app panel, RemoteAppsChunk), mute/vol-/vol+
 * row. Every control routes
 * through the controller; when disconnected the status line
 * says so and a press kicks a reconnect instead of pretending.
 */
final class RemotePadChunk {

    interface Host {
        RemoteUiChunk.Controller controller();
        /** Back to the TV list (pill fades in, session closes). */
        void closeRemote();
    }

    private final Activity a;
    private final Host host;
    private final TextView deviceName;
    private final TextView status;
    private final View dpad;
    private final View touchpadWrap;
    private final View muteBtn;
    private final View powerBtn;
    private final View sleepBtn;
    private final TextView sleepRemaining;
    private Dialog sleepDialog;
    private final Runnable sleepTicker = new Runnable() {
        @Override public void run() {
            refreshSleepChip();
        }
    };
    private final RemoteAppsChunk appsChunk;
    private RemoteStoreChunk.Tv tv;
    private int mode;

    private final View typingPage;
    private final RemoteKeyboardEditText keyboardInput;
    private final RemoteDpadView dpadView;
    private final RemoteTouchpadView touchView;
    private boolean typingOpen;
    private String keyboardText = "";
    private long lastLocalEditAt;
    private boolean applyingRemoteText;
    private boolean passwordMasked;
    // A13: last text the TV reported (even while the typing
    // page was closed) seeds a manual keyboard open; edits
    // the controller refused are owed, never forgotten.
    private String lastTvText = "";
    // CS: only a fresh TV field report may seed an open;
    // consumed on close, so a previous app's text can
    // never reappear in the next app's field.
    private boolean lastTvTextFresh;
    private boolean lastTvPassword;
    private int lastTvSelStart;
    private int lastTvSelEnd;
    // AF: last phone selection seen + where the TV cursor is
    // believed to sit (UTF-16 offset into keyboardText).
    private int lastPhoneSelStart;
    private int lastPhoneSelEnd;
    private int tvCursor;
    private boolean typingDirty;
    // TextSequencer: Space-as-key transactions, composing
    // exclusion, provisional-space echo reconciliation.
    private final RemoteTextSequencer textSequencer =
            new RemoteTextSequencer();
    // CU: fast typing coalesces into ONE mirror
    // transaction (latest text only, 90ms idle) so
    // punctuation/fast edits never race stale IME
    // counters or interleave DEL/batch frames.
    private Runnable pendingMirror;
    // A16: pad bottom clearance saved on typing open.
    private int savedPadClearance = -1;
    // A17: device-menu dialog, dismissed by closeAll().
    private Dialog deviceDialog;
    // A28: last real connection status, restored after a
    // transient apps-launch failure note. DB: -1 = no
    // status shown yet, so the first setStatus is always
    // a real transition (layout ships no status text).
    private int lastState = -1;
    private String lastMessage;
    // DB: status text currently overridden by a transient
    // label (TV-off / launch-failed) over lastState; a
    // same-state setStatus must still restore the text.
    private boolean statusTextOverridden;
    private final android.os.Handler mainHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable statusRestore;

    RemotePadChunk(Activity activity, Host host) {
        this.a = activity;
        this.host = host;
        deviceName = a.findViewById(R.id.remoteDeviceName);
        status = a.findViewById(R.id.remoteStatus);
        dpad = a.findViewById(R.id.remoteDpad);
        touchpadWrap = a.findViewById(R.id.remoteTouchpadWrap);
        muteBtn = a.findViewById(R.id.remoteMute);
        powerBtn = a.findViewById(R.id.remotePower);
        sleepBtn = a.findViewById(R.id.remoteSleepBtn);
        sleepRemaining =
                a.findViewById(R.id.remoteSleepRemaining);
        applyRemoteAssets();
        mode = RemoteStoreChunk.mode(a);
        applyMode();

        RemoteDpadView pad = (RemoteDpadView) dpad;
        dpadView = pad;
        pad.setOnKeyListener((keyCode, direction) ->
                host.controller().sendKey(keyCode, direction));
        RemoteTouchpadView touch =
                a.findViewById(R.id.remoteTouchpad);
        touchView = touch;
        touch.setOnKeyListener((keyCode, direction) ->
                host.controller().sendKey(keyCode, direction));

        a.findViewById(R.id.remoteDevicePill).setOnClickListener(
                v -> showDeviceMenu());
        keyButton(R.id.remotePower, RemoteUiChunk.KEY_POWER);
        keyButton(R.id.remoteBack, RemoteUiChunk.KEY_BACK);
        keyButton(R.id.remoteHome, RemoteUiChunk.KEY_HOME);
        keyButton(R.id.remoteMute, RemoteUiChunk.KEY_MUTE);
        keyButton(R.id.remoteVolDown, RemoteUiChunk.KEY_VOLUME_DOWN);
        keyButton(R.id.remoteVolUp, RemoteUiChunk.KEY_VOLUME_UP);
        a.findViewById(R.id.remoteKeyboardBtn).setOnClickListener(
                v -> openKeyboard());
        // BL: sleep timer in the old X slot, pill exact centre.
        sleepBtn.setOnClickListener(v -> showSleepDialog());
        typingPage = a.findViewById(R.id.remoteTypingPage);
        keyboardInput = a.findViewById(R.id.remoteKeyboardInput);
        // Typed-text hygiene (VAPT M5): never saved into view
        // state (process-death restore), no personalized
        // learning, private/incognito IME where supported, and
        // capped at the same length the session enforces.
        keyboardInput.setSaveEnabled(false);
        keyboardInput.setPrivateImeOptions("nm");
        keyboardInput.setImeOptions(keyboardInput.getImeOptions()
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        keyboardInput.setFilters(new InputFilter[]{
                new InputFilter.LengthFilter(
                        RemotePbChunk.MAX_TEXT_CHARS)});
        keyboardInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,
                    int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s,
                    int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (applyingRemoteText || !typingOpen) return;
                String now = s.toString();
                lastLocalEditAt = System.currentTimeMillis();
                int compStart = android.view.inputmethod
                        .BaseInputConnection
                        .getComposingSpanStart(s);
                int compEnd = android.view.inputmethod
                        .BaseInputConnection
                        .getComposingSpanEnd(s);
                scheduleMirror();
                typingDirty = !keyboardText.equals(now);
                lastPhoneSelStart =
                        keyboardInput.getSelectionStart();
                lastPhoneSelEnd =
                        keyboardInput.getSelectionEnd();
            }
        });
        keyboardInput.setSelectionListener(
                (selStart, selEnd) ->
                        onPhoneSelection(selStart, selEnd));
        keyboardInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                confirmKeyboard();
                return true;
            }
            return false;
        });
        a.findViewById(R.id.remoteKeyboardDone)
                .setOnClickListener(v -> confirmKeyboard());
        followKeyboard(typingPage);
        appsChunk = new RemoteAppsChunk(a,
                new RemoteAppsChunk.Host() {
            @Override public void onPanelOpen() {
                host.controller().wakeHint();
                a.findViewById(R.id.remoteApps)
                        .performHapticFeedback(
                                HapticFeedbackConstants.VIRTUAL_KEY);
            }
            @Override public boolean launchApp(String pkg) {
            boolean sent = host.controller().launchApp(pkg);
            if (sent) {
                // Immediate confirmation the launch was
                // accepted (system haptic setting honoured:
                // no ignore-global-setting flag).
                a.findViewById(R.id.remoteApps)
                        .performHapticFeedback(
                                HapticFeedbackConstants.VIRTUAL_KEY);
            } else {
                // Transient note (A28): never overwrite the
                // real connection status permanently.
                statusTextOverridden = true;
                status.setText(R.string.remote_app_launch_failed);
                if (statusRestore != null) {
                    mainHandler.removeCallbacks(statusRestore);
                }
                statusRestore = () -> setStatus(lastState, lastMessage);
                mainHandler.postDelayed(statusRestore, 2_500L);
            }
            return sent;
            }
        });
    }

    boolean appsOpen() { return appsChunk.isOpen(); }

    void closeApps() { appsChunk.close(); }

    /**
     * Stadium/pad/circle assets ship in light, dark and Dimm
     * sets, FLAT solid fills (no gradient, no glossy depth).
     * The layout defaults to the light set; pick the set
     * matching the resolved page background: near-black = dark,
     * warm ivory = Dimm (ivory r-b is exactly 12, so the
     * warm test is >= 8 — the old > 12 missed Dimm entirely
     * and loaded the light set on ivory), else light. Module themes land
     * in whichever set their background resembles.
     */
    private void applyRemoteAssets() {
        int bg = Themes.color(a, R.attr.nexBg);
        int r = (bg >> 16) & 0xFF, g = (bg >> 8) & 0xFF, b = bg & 0xFF;
        int lum = (r * 299 + g * 587 + b * 114) / 1000;
        int circle, btn54, btn77, padBg;
        if (lum < 90) {
            circle = R.drawable.remote_circlebtn_dark;
            btn54 = R.drawable.remote_btn54_dark;
            btn77 = R.drawable.remote_btn77_dark;
            padBg = R.drawable.remote_pad_dark;
        } else if (r - b >= 8) {
            circle = R.drawable.remote_circlebtn_dimm;
            btn54 = R.drawable.remote_btn54_dimm;
            btn77 = R.drawable.remote_btn77_dimm;
            padBg = R.drawable.remote_pad_dimm;
        } else {
            circle = R.drawable.remote_circlebtn_light;
            btn54 = R.drawable.remote_btn54_light;
            btn77 = R.drawable.remote_btn77_light;
            padBg = R.drawable.remote_pad_light;
        }
        a.findViewById(R.id.remotePower).setBackgroundResource(circle);
        a.findViewById(R.id.remoteBack).setBackgroundResource(btn77);
        a.findViewById(R.id.remoteHome).setBackgroundResource(btn77);
        a.findViewById(R.id.remoteApps).setBackgroundResource(btn77);
        a.findViewById(R.id.remoteAppsClose)
                .setBackgroundResource(circle);
        a.findViewById(R.id.remoteMute).setBackgroundResource(btn54);
        a.findViewById(R.id.remoteVolDown).setBackgroundResource(btn54);
        a.findViewById(R.id.remoteVolUp).setBackgroundResource(btn54);
        a.findViewById(R.id.remoteTouchpad)
                .setBackgroundResource(padBg);
        // Background swaps can overwrite view padding with the
        // drawable's content padding, crushing the icons tiny
        // (power glyph did this). Re-apply the layout's icon
        // padding in dp so glyphs stay properly scaled.
        float d = a.getResources().getDisplayMetrics().density;
        pad(R.id.remotePower, d, 11, 11);
        pad(R.id.remoteBack, d, 30, 29);
        pad(R.id.remoteHome, d, 54, 29);
        pad(R.id.remoteApps, d, 29, 28);
        pad(R.id.remoteAppsClose, d, 11, 11);
        pad(R.id.remoteMute, d, 18, 18);
        pad(R.id.remoteVolDown, d, 18, 18);
        pad(R.id.remoteVolUp, d, 18, 18);
    }

    private void pad(int id, float density, int dpX, int dpY) {
        int x = Math.round(dpX * density);
        int y = Math.round(dpY * density);
        a.findViewById(id).setPadding(x, y, x, y);
    }

    private void keyButton(int id, final int keyCode) {
        // Power / Back / Home / Mute / Volume: tick only when
        // the controller accepted the key (sent or queued),
        // never for a refused press. VIRTUAL_KEY is the
        // subtle system key-press feel; performHapticFeedback
        // honours the system haptic setting by default.
        a.findViewById(id).setOnClickListener(v -> {
            // BR: pad Power uses the same evidence-based
            // toggle as notification Power (fast first tap
            // screen-off, no stale-report relock); other
            // keys unchanged.
            boolean accepted = keyCode
                    == RemoteUiChunk.KEY_POWER
                    ? host.controller().sendPowerToggle()
                    : host.controller().sendKey(
                            keyCode, RemoteUiChunk.DIR_SHORT);
            if (accepted) {
                v.performHapticFeedback(
                        HapticFeedbackConstants.VIRTUAL_KEY);
            }
        });
    }

    /** Page opened for this TV; connection starts via the host. */
    void open(RemoteStoreChunk.Tv tv) {
        appsChunk.closeInstant();
        stopPadRepeats();
        clearTypedText();
        lastTvText = "";
        lastTvTextFresh = false;
        lastTvPassword = false;
        lastTvSelStart = lastTvSelEnd = 0;
        typingDirty = false;
        resetMute();
        if (powerBtn != null) powerBtn.setAlpha(1f);
        this.tv = tv;
        deviceName.setText(tv.label());
        refreshSleepChip();
        mode = RemoteStoreChunk.mode(a);
        applyMode();
        setStatus(RemoteUiChunk.STATE_CONNECTING, null);
    }

    RemoteStoreChunk.Tv currentTv() { return tv; }

    /** Saved TV proven at a new address: follow it. */
    void onTvAddressChanged(RemoteStoreChunk.Tv updated) {
        if (tv != null && updated != null) tv = updated;
    }

    void setStatus(int state, String message) {
        // DB transition-only: a same-state resync (return/
        // tick revalidation, repeated listener events)
        // must not re-run DISCONNECTED side effects —
        // closing the typing page and clearing typed
        // text — nor flicker the label. Owed typing
        // replay on Connected still runs, and a
        // transient overridden label still restores.
        boolean same = state == lastState
                && (message == null
                        ? lastMessage == null
                        : message.equals(lastMessage));
        if (same && !statusTextOverridden) {
            if (state == RemoteUiChunk.STATE_CONNECTED) {
                resyncTyping();
            }
            return;
        }
        statusTextOverridden = false;
        lastState = state;
        lastMessage = message;
        if (statusRestore != null) {
            mainHandler.removeCallbacks(statusRestore);
            statusRestore = null;
        }
        if (state == RemoteUiChunk.STATE_DISCONNECTED) {
            resetMute();
            // Disconnect: typed text (possibly a password) does
            // not linger on screen or in memory (VAPT M5). The
            // typing page closes with it; a reconnect plus the
            // TV's keyboard request reopens it fresh.
            closeKeyboard();
            clearTypedText();
        }
        switch (state) {
            case RemoteUiChunk.STATE_CONNECTED:
                status.setText(R.string.remote_connected);
                break;
            case RemoteUiChunk.STATE_CONNECTING:
                // A note here is real state ("Waking…"), not
                // decoration: show it over the generic text.
                if (message != null) status.setText(message);
                else status.setText(R.string.remote_connecting);
                break;
            default:
                status.setText(message != null ? message
                        : a.getString(R.string.remote_not_connected));
                break;
        }
        if (state == RemoteUiChunk.STATE_CONNECTED) {
            resyncTyping();
        }
    }

    /** Owed typing replay (A13): edits refused pre-ready /
     *  on a full queue land once the session is ready. */
    private void resyncTyping() {
        if (!typingDirty || !typingOpen) return;
        String now = keyboardInput.getText().toString();
        String reached = mirrorEdit(keyboardText, now,
                keyboardInput.getSelectionStart(),
                keyboardInput.getSelectionEnd());
        keyboardText = reached;
        typingDirty = !reached.equals(now);
        lastPhoneSelStart = keyboardInput.getSelectionStart();
        lastPhoneSelEnd = keyboardInput.getSelectionEnd();
    }

    void resetMute() {
        if (muteBtn != null) muteBtn.setAlpha(1f);
    }

    /** Real power state (A28): off dims Power and says so;
     *  on restores the connection status line. */
    void onPower(boolean on) {
        if (powerBtn != null) powerBtn.setAlpha(on ? 1f : 0.45f);
        if (!on) {
            statusTextOverridden = true;
            status.setText(R.string.remote_tv_off);
            // TV field is gone with the TV: typing page must
            // not keep mirroring into a dead field (A15).
            onKeyboardHidden();
        } else if (lastState
                == RemoteUiChunk.STATE_CONNECTED) {
            statusTextOverridden = false;
            status.setText(R.string.remote_connected);
        }
    }

    /** Real muted state from the TV dims the mute button. */
    void onVolume(int level, int max, boolean muted) {
        muteBtn.setAlpha(muted ? 0.45f : 1f);
    }

    private void applyMode() {
        // Mode switch (VAPT L11): a held repeat/long-OK must
        // not survive into the other control style — the old
        // view only goes GONE, it is never detached.
        stopPadRepeats();
        boolean swipe = mode == RemoteStoreChunk.MODE_SWIPE;
        dpad.setVisibility(swipe ? View.GONE : View.VISIBLE);
        touchpadWrap.setVisibility(swipe ? View.VISIBLE : View.GONE);
    }

    private void stopPadRepeats() {
        if (dpadView != null) dpadView.stopRepeatAndRelease();
        if (touchView != null) touchView.stopRepeatAndRelease();
    }

    private void setMode(int newMode) {
        mode = newMode;
        RemoteStoreChunk.setMode(a, newMode);
        applyMode();
    }

    // ---- BH sleep timer ----------------------------------------

    /** BK pure: live chip text. Whole minutes above a
     *  minute; m:ss inside the final minute so the last
     *  minute visibly counts down instead of sitting on
     *  "1 min" until it vanishes. */
    static String sleepChipText(long remainingMs,
                                String minuteText) {
        if (remainingMs > 60_000L) return minuteText;
        long secs = Math.max(0L,
                (remainingMs + 999L) / 1_000L);
        return (secs / 60L) + ":"
                + String.format(java.util.Locale.US,
                        "%02d", secs % 60L);
    }

    /** Chip state: round moon only when idle; moon +
     *  remaining (accent) while armed. BK: live ticker —
     *  every second in the final minute, at each minute
     *  boundary above it — and RemoteActivity re-calls
     *  this on resume, so lock/leave/return never shows a
     *  stale countdown. BM: fixed equal side slots reserve
     *  the timer-pill width, so arming animates only the
     *  timer pill inside its slot — TV pill never moves. */
    void refreshSleepChip() {
        mainHandler.removeCallbacks(sleepTicker);
        long at = RemoteSleepChunk.triggerAtFor(a, tv);
        ImageView icon = a.findViewById(R.id.remoteSleepIcon);
        boolean armed = at > 0L;
        if (!armed) {
            sleepRemaining.setVisibility(View.GONE);
            sleepBtn.setContentDescription(
                    a.getString(R.string.remote_sleep_desc));
            if (icon != null) {
                icon.setColorFilter(
                        Themes.color(a, R.attr.nexText));
            }
            return;
        }
        long now = System.currentTimeMillis();
        long leftMs = at - now;
        long mins = RemoteSleepChunk.remainingMinutes(at, now);
        sleepRemaining.setText(sleepChipText(leftMs,
                a.getString(R.string.remote_sleep_chip, mins)));
        sleepRemaining.setVisibility(View.VISIBLE);
        sleepBtn.setContentDescription(a.getString(
                R.string.remote_sleep_desc_on, mins));
        if (icon != null) {
            icon.setColorFilter(
                    Themes.color(a, R.attr.nexAccentFg));
        }
        // Next tick: 1s in the final minute (live m:ss),
        // otherwise just past the next minute boundary,
        // and always just past the deadline so the chip
        // clears promptly when the timer fires on the pad.
        long delay = leftMs <= 60_000L ? 1_000L
                : Math.min(15_000L,
                        (leftMs % 60_000L) + 500L);
        mainHandler.postDelayed(sleepTicker, Math.min(delay,
                Math.max(500L, leftMs + 500L)));
    }

    /** BN pure: absolute slider mapping. The thumb sits
     *  exactly under the finger (native SeekBar): progress
     *  0-479 is minutes 1-480, clamped. */
    static int sleepSliderMinutes(int progress) {
        return Math.max(1, Math.min(480, progress + 1));
    }

    /** BO dialog: slider 1-480 minutes, OLD low
     *  sensitivity restored (BN finger-follow was too
     *  hard for small numbers): relative drag, full
     *  swipe = 240 minutes, no tap-to-jump, CLOCK_TICK
     *  haptic per minute, big number live. Keyboard /
     *  accessibility stepping stays 1 minute. Apply
     *  always valid; armed prefill is remaining, idle
     *  is the last applied value (BM, default 1). */
    private void showSleepDialog() {
        if (tv == null || sleepDialog != null) return;
        View root = LayoutInflater.from(a)
                .inflate(R.layout.dialog_remote_sleep, null);
        final AlertDialog d = new AlertDialog.Builder(a)
                .setView(root).create();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(
                    android.R.color.transparent);
            int screen = a.getResources()
                    .getDisplayMetrics().widthPixels;
            float density = a.getResources()
                    .getDisplayMetrics().density;
            w.setLayout(Math.min(
                    screen - Math.round(32f * density),
                    Math.round(420f * density)),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
        final long at = RemoteSleepChunk.triggerAtFor(a, tv);
        final boolean armed = at > 0L;
        long remaining = armed
                ? RemoteSleepChunk.remainingMinutes(
                        at, System.currentTimeMillis())
                : 0L;
        ((TextView) root.findViewById(R.id.remoteSleepNote))
                .setText(armed
                        ? a.getString(
                                R.string.remote_sleep_note_on,
                                remaining)
                        : a.getString(
                                R.string.remote_sleep_note));
        final TextView value =
                root.findViewById(R.id.remoteSleepValue);
        final SeekBar slider =
                root.findViewById(R.id.remoteSleepSlider);
        final int[] minutes = {armed
                ? (int) Math.max(1L, Math.min(480L, remaining))
                : RemoteSleepChunk.lastMinutes(a)};
        final Runnable showValue = () -> {
            value.setText(a.getString(
                    R.string.remote_sleep_chip, minutes[0]));
            slider.setProgress(minutes[0] - 1);
            slider.setContentDescription(a.getString(
                    R.string.remote_sleep_chip, minutes[0]));
        };
        slider.setKeyProgressIncrement(1);
        showValue.run();
        // BO relative drag: finger travel maps at half
        // gain (240 min per full track width) from the
        // value at touch-down, so small numbers are
        // easy to land; a tap alone changes nothing.
        final float[] dragX = {0f};
        final int[] dragStart = {minutes[0]};
        slider.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    dragX[0] = ev.getX();
                    dragStart[0] = minutes[0];
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float trackPx = Math.max(1f, v.getWidth()
                            - v.getPaddingLeft()
                            - v.getPaddingRight());
                    float dx = ev.getX() - dragX[0];
                    if (v.getLayoutDirection()
                            == View.LAYOUT_DIRECTION_RTL) {
                        dx = -dx;
                    }
                    int next = Math.max(1, Math.min(480,
                            dragStart[0] + Math.round(
                                    dx * 240f / trackPx)));
                    if (next != minutes[0]) {
                        minutes[0] = next;
                        showValue.run();
                        v.performHapticFeedback(
                                HapticFeedbackConstants.CLOCK_TICK);
                    }
                    return true;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    v.performClick();
                    return true;
                default:
                    return true;
            }
        });
        // Keyboard / accessibility stepping: 1 minute, tick.
        slider.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(
                    SeekBar bar, int progress,
                    boolean fromUser) {
                if (!fromUser) return;
                int next = sleepSliderMinutes(progress);
                if (next != minutes[0]) {
                    minutes[0] = next;
                    value.setText(a.getString(
                            R.string.remote_sleep_chip, next));
                    bar.performHapticFeedback(
                            HapticFeedbackConstants.CLOCK_TICK);
                }
            }
            @Override public void onStartTrackingTouch(
                    SeekBar bar) {}
            @Override public void onStopTrackingTouch(
                    SeekBar bar) {}
        });
        final TextView error =
                root.findViewById(R.id.remoteSleepError);
        final TextView apply =
                root.findViewById(R.id.remoteSleepApply);
        View off = root.findViewById(R.id.remoteSleepOff);
        off.setVisibility(armed ? View.VISIBLE : View.GONE);
        off.setOnClickListener(v -> {
            RemoteSleepChunk.cancel(a);
            refreshSleepChip();
            Toast.makeText(a, R.string.remote_sleep_off_done,
                    Toast.LENGTH_SHORT).show();
            d.dismiss();
        });
        root.findViewById(R.id.remoteSleepCancel)
                .setOnClickListener(v -> d.dismiss());
        apply.setOnClickListener(v -> {
            int mins = minutes[0];
            if (!RemoteSleepChunk.validMinutes(mins)) return;
            if (RemoteSleepChunk.schedule(a, tv, mins)) {
                refreshSleepChip();
                Toast.makeText(a, a.getString(
                        R.string.remote_sleep_set_done, mins),
                        Toast.LENGTH_SHORT).show();
                d.dismiss();
            } else {
                error.setText(R.string.remote_sleep_failed);
                error.setVisibility(View.VISIBLE);
            }
        });
        sleepDialog = d;
        d.setOnDismissListener(dialog -> {
            if (sleepDialog == d) sleepDialog = null;
        });
        d.show();
    }

    // ---- device pill menu --------------------------------------

    /** J: sheet content padding = its own base padding plus
     *  the system-bar inset, applied INSIDE the sheet whose
     *  background extends to the bottom edge — no grey strip
     *  between sheet and gesture bar, last row still clear
     *  of the gesture area. Pure, guard-tested. */
    static int sheetPadding(int base, int inset) {
        return base + Math.max(0, inset);
    }

    private void showDeviceMenu() {
        final Dialog d = new Dialog(a, R.style.NexSheet);
        View root = LayoutInflater.from(d.getContext())
                .inflate(R.layout.sheet_remote_device, null);
        d.setContentView(root);
        Window w = d.getWindow();
        if (w != null) {
            // J seamless bottom: the sheet window itself goes
            // edge-to-edge (transparent bars, no contrast
            // scrim) so the sheet background — not a grey
            // dim strip — reaches the bottom edge, exactly
            // like the app UI behind it. The nav inset moves
            // INSIDE as root padding (below), so rows keep
            // their clearance above the gesture bar.
            androidx.core.view.WindowCompat
                    .setDecorFitsSystemWindows(w, false);
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                w.setNavigationBarContrastEnforced(false);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode = WindowManager
                        .LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(lp);
            }
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
        }
        // Inset padding inside the sheet (base captured once,
        // insets added on top — idempotent, never accumulates).
        final int baseL = root.getPaddingLeft();
        final int baseT = root.getPaddingTop();
        final int baseR = root.getPaddingRight();
        final int baseB = root.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root,
                (v, insets) -> {
                    Insets bars = insets
                            .getInsetsIgnoringVisibility(
                                    WindowInsetsCompat.Type
                                            .systemBars());
                    Insets cutout = insets.getInsets(
                            WindowInsetsCompat.Type
                                    .displayCutout());
                    v.setPadding(
                            sheetPadding(baseL, Math.max(
                                    bars.left, cutout.left)),
                            baseT,
                            sheetPadding(baseR, Math.max(
                                    bars.right, cutout.right)),
                            sheetPadding(baseB, bars.bottom));
                    return WindowInsetsCompat.CONSUMED;
                });
        ViewCompat.requestApplyInsets(root);
        ((TextView) root.findViewById(R.id.remoteMenuTitle))
                .setText(tv == null ? "" : tv.label());
        root.findViewById(R.id.remoteMenuSwipeCheck).setVisibility(
                mode == RemoteStoreChunk.MODE_SWIPE
                        ? View.VISIBLE : View.GONE);
        root.findViewById(R.id.remoteMenuDpadCheck).setVisibility(
                mode == RemoteStoreChunk.MODE_DPAD
                        ? View.VISIBLE : View.GONE);
        root.findViewById(R.id.remoteMenuSelect).setOnClickListener(v -> {
            d.dismiss();
            host.closeRemote();
        });
        root.findViewById(R.id.remoteMenuDisconnect)
                .setOnClickListener(v -> {
                    d.dismiss();
                    host.closeRemote();
                });
        root.findViewById(R.id.remoteMenuSwipe).setOnClickListener(v -> {
            setMode(RemoteStoreChunk.MODE_SWIPE);
            d.dismiss();
        });
        root.findViewById(R.id.remoteMenuDpad).setOnClickListener(v -> {
            setMode(RemoteStoreChunk.MODE_DPAD);
            d.dismiss();
        });
        deviceDialog = d;
        d.setOnDismissListener(dialog -> {
            if (deviceDialog == d) deviceDialog = null;
        });
        d.show();
    }

    // ---- keyboard ----------------------------------------------

    /**
     * TV asked for keyboard input, or the pill was tapped: the
     * in-page typing page swaps in (header stays, pad + bottom
     * rows swap out, like the Google TV remote) and the soft
     * keyboard auto-pops. Done sits bottom-right and rides just
     * above the keyboard; dismissing the keyboard by hand keeps
     * the page, Done gliding down with it. Done/Back returns to
     * the pad. (The old dialog version rendered as a floating
     * white box mid-screen — deleted.)
     */
    void openKeyboard() {
        host.controller().wakeHint();
        appsChunk.closeInstant();
        stopPadRepeats();
        if (typingOpen) { showKeyboard(); return; }
        typingOpen = true;
        // Seed from the TV's last reported field text (A13)
        // instead of assuming an empty field and appending
        // to unseen text. No report = empty, as before.
        clearTypedText();
        lastLocalEditAt = 0L;
        if (lastTvTextFresh && !lastTvText.isEmpty()) {
            applyingRemoteText = true;
            keyboardText = lastTvText;
            keyboardInput.setText(lastTvText);
            int[] sel = RemotePbChunk.clampSelection(
                    lastTvText.length(), lastTvSelStart,
                    lastTvSelEnd);
            keyboardInput.setSelection(sel[0], sel[1]);
            lastPhoneSelStart = sel[0];
            lastPhoneSelEnd = sel[1];
            tvCursor = sel[1];
            textSequencer.reset(lastTvText);
            setPasswordMasked(lastTvPassword);
            applyingRemoteText = false;
        }
        typingDirty = false;
        if (!lastTvTextFresh || lastTvText.isEmpty()) {
            textSequencer.reset("");
            keyboardText = "";
        }
        setTypingVisibility(true);
        // Insets may already be settled (keyboard pre-open):
        // request a fresh pass so Done lands correctly (A16).
        ViewCompat.requestApplyInsets(typingPage);
        showKeyboard();
    }

    /** TV-side keyboard went away (A15): close the typing
     *  page, send nothing. Wired from power-off/disconnect;
     *  the protocol has no explicit hide field to parse. */
    void onKeyboardHidden() {
        lastTvText = "";
        lastTvTextFresh = false;
        lastTvPassword = false;
        lastTvSelStart = lastTvSelEnd = 0;
        typingDirty = false;
        if (typingOpen) closeKeyboard();
        else clearTypedText();
    }

    /**
     * Wipes the typing field and its mirror state, and drops
     * password masking back to plain until the TV's next field
     * report says otherwise (VAPT M5). Called on close, Done,
     * disconnect, page close and TV switch.
     */
    private void clearTypedText() {
        applyingRemoteText = true;
        textSequencer.reset("");
        keyboardText = "";
        lastPhoneSelStart = lastPhoneSelEnd = 0;
        tvCursor = 0;
        lastLocalEditAt = 0L;
        if (keyboardInput != null) {
            keyboardInput.setText("");
            setPasswordMasked(false);
        }
        applyingRemoteText = false;
    }

    private void setPasswordMasked(boolean masked) {
        if (passwordMasked == masked) return;
        passwordMasked = masked;
        int selection = keyboardInput.getSelectionStart();
        keyboardInput.setInputType(masked
                ? InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_NORMAL);
        int len = keyboardInput.getText().length();
        keyboardInput.setSelection(
                Math.max(0, Math.min(selection, len)));
    }

    boolean typingOpen() { return typingOpen; }

    /** Done: Enter on the TV, then back to the pad. When
     *  disconnected the controller queues Enter for ready
     *  (bounded expiry) or refuses; a refusal is shown, not
     *  silently dropped (A15). */
    private void confirmKeyboard() {
        if (!typingOpen) return;
        flushMirror();
        boolean accepted = host.controller().sendKey(
                RemoteUiChunk.KEY_ENTER, RemoteUiChunk.DIR_SHORT);
        if (accepted) {
            a.findViewById(R.id.remoteKeyboardDone)
                    .performHapticFeedback(
                            HapticFeedbackConstants.VIRTUAL_KEY);
        }
        lastTvText = "";
        lastTvTextFresh = false;
        lastTvPassword = false;
        lastTvSelStart = lastTvSelEnd = 0;
        typingDirty = false;
        closeKeyboard();
        if (!accepted) {
            setStatus(RemoteUiChunk.STATE_DISCONNECTED, null);
        }
    }

    /** Back / close: back to the pad, keyboard down, no Enter.
     *  Typed text is cleared either way (VAPT M5). */
    void closeKeyboard() {
        if (pendingMirror != null) {
            mainHandler.removeCallbacks(pendingMirror);
            pendingMirror = null;
        }
        lastTvText = "";
        lastTvTextFresh = false;
        clearTypedText();
        if (!typingOpen) return;
        typingOpen = false;
        setTypingVisibility(false);
        hideKeyboard();
    }

    private void setTypingVisibility(boolean typing) {
        int padVis = typing ? View.GONE : View.VISIBLE;
        a.findViewById(R.id.remoteStatus).setVisibility(padVis);
        a.findViewById(R.id.remoteKeyboardRow).setVisibility(padVis);
        a.findViewById(R.id.remotePadArea).setVisibility(padVis);
        a.findViewById(R.id.remoteBackRow).setVisibility(padVis);
        a.findViewById(R.id.remoteVolRow).setVisibility(padVis);
        typingPage.setVisibility(typing ? View.VISIBLE : View.GONE);
        // The pad page's 40dp bottom clearance is for the volume
        // row; the typing page manages its own bottom (Done rides
        // the IME inset), so drop it while typing.
        View pagePad = a.findViewById(R.id.remotePagePad);
        float d = a.getResources().getDisplayMetrics().density;
        if (typing) {
            // Save the insets-derived clearance BottomNav set
            // (A16); restoring a hardcoded 40dp lost the
            // nav-bar part on 3-button devices.
            savedPadClearance = pagePad.getPaddingBottom();
        }
        pagePad.setPadding(pagePad.getPaddingLeft(),
                pagePad.getPaddingTop(), pagePad.getPaddingRight(),
                typing ? 0 : (savedPadClearance >= 0
                        ? savedPadClearance
                        : Math.round(40 * d)));
        if (!typing) {
            typingPage.setPadding(0, 0, 0, 0);
            savedPadClearance = -1;
            // Nav may have changed while typing: recompute.
            ViewCompat.requestApplyInsets(pagePad);
        }
    }

    private void showKeyboard() {
        keyboardInput.requestFocus();
        // Auto-pop: insets controller first (reliable modern
        // route), IMM fallback, after the page is laid out.
        typingPage.post(() -> {
            if (!typingOpen) return;
            keyboardInput.requestFocus();
            WindowInsetsControllerCompat ctl =
                    ViewCompat.getWindowInsetsController(typingPage);
            if (ctl != null) ctl.show(WindowInsetsCompat.Type.ime());
            InputMethodManager imm = (InputMethodManager)
                    a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(keyboardInput,
                        InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void hideKeyboard() {
        WindowInsetsControllerCompat ctl =
                ViewCompat.getWindowInsetsController(typingPage);
        if (ctl != null) ctl.hide(WindowInsetsCompat.Type.ime());
        InputMethodManager imm = (InputMethodManager)
                a.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(
                    keyboardInput.getWindowToken(), 0);
        }
    }

    /**
     * Done rides the keyboard: typing-page bottom padding puts
     * Done (16dp margin) 12dp above the keyboard top, or above
     * the gesture/nav bar when the keyboard is down, driven
     * per-frame by the IME insets animation so the motion is the
     * keyboard's own, slick in both directions. The activity
     * window is adjustNothing, so nothing else resizes under it.
     */
    private void followKeyboard(final View root) {
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            applyKeyboardInset(root, insets);
            return insets;
        });
        ViewCompat.setWindowInsetsAnimationCallback(root,
                new WindowInsetsAnimationCompat.Callback(
                        WindowInsetsAnimationCompat.Callback
                                .DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                    @Override public WindowInsetsCompat onProgress(
                            WindowInsetsCompat insets,
                            java.util.List<
                                    WindowInsetsAnimationCompat> running) {
                        applyKeyboardInset(root, insets);
                        return insets;
                    }
                });
    }

    private void applyKeyboardInset(View root,
            WindowInsetsCompat insets) {
        if (!typingOpen) return;
        Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
        Insets bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars());
        float d = a.getResources().getDisplayMetrics().density;
        // Done bottom should sit 12dp above keyboard/nav top;
        // Done carries a 16dp bottom margin inside the page.
        int bottom = Math.max(0, Math.max(ime.bottom, bars.bottom)
                + Math.round(12 * d) - Math.round(16 * d));
        if (root.getPaddingBottom() != bottom) {
            root.setPadding(root.getPaddingLeft(),
                    root.getPaddingTop(), root.getPaddingRight(),
                    bottom);
        }
    }

    /**
     * Local typing mirrors to the TV as a DIFF edit (AF).
     * Device proof (7.8.8, Crunchyroll + YouTube): the TV
     * INSERTS the batch-edit value at the edit range, it
     * does not replace the field with it — sending the full
     * field every keystroke multiplied the text
     * (k, then ki inserted -> kki...). So only the inserted
     * diff travels, with start=end=the insertion offset in
     * the OLD field (append: old length; mid-edit: the
     * common-prefix length). The live ime/field counters
     * from AE stay — they are what let Crunchyroll accept
     * edits at all.
     *
     * Removed text (backspace, forward-delete, selection
     * replace, autocorrect rewrite) goes as DEL keys after
     * positioning the TV cursor at the end of the removed
     * range with DPAD left/right, so mid-field deletes and
     * cursor placement actually take effect; then the
     * inserted diff lands at the prefix offset. Emptying
     * the field is the same DEL path (an empty edit value
     * is ignored by the TV).
     *
     * @return the text actually known to be on the TV after
     *         the sends that were accepted (A13) — the caller
     *         owes the rest and replays on ready. A refused
     *         insert after accepted deletes owes only the
     *         insert; refused deletes owe the un-deleted
     *         tail plus the insert.
     */
    private void scheduleMirror() {
        if (pendingMirror != null) {
            mainHandler.removeCallbacks(pendingMirror);
        }
        pendingMirror = () -> {
            pendingMirror = null;
            flushMirror();
        };
        mainHandler.postDelayed(pendingMirror, 90L);
    }

    private void flushMirror() {
        if (pendingMirror != null) {
            mainHandler.removeCallbacks(pendingMirror);
            pendingMirror = null;
        }
        if (!typingOpen || applyingRemoteText) return;
        String now = keyboardInput.getText().toString();
        int compStart = android.view.inputmethod
                .BaseInputConnection
                .getComposingSpanStart(
                        keyboardInput.getText());
        int compEnd = android.view.inputmethod
                .BaseInputConnection
                .getComposingSpanEnd(
                        keyboardInput.getText());
        String reached = mirrorEdit(keyboardText, now,
                keyboardInput.getSelectionStart(),
                keyboardInput.getSelectionEnd(),
                compStart, compEnd);
        keyboardText = reached;
        typingDirty = !reached.equals(now);
    }

    private String mirrorEdit(String oldText, String newText,
                              int selStart, int selEnd) {
        return mirrorEdit(oldText, newText, selStart,
                selEnd, -1, -1);
    }

    /**
     * Sequencer route: committed text only (composing
     * span excluded), one transaction in flight, added suffix (spaces inside)
     * as one batch edit, Pocket exact. Returns mirror text actually
     * accepted; refused ops owe the remainder (caller
     * typingDirty resync replays on ready).
     */
    private String mirrorEdit(String oldText, String newText,
                              int selStart, int selEnd,
                              int composingStart,
                              int composingEnd) {
        newText = RemotePbChunk.capText(newText);
        String committed = RemoteTextSequencer
                .committedText(newText, composingStart,
                        composingEnd);
        if (committed.equals(oldText)) return oldText;
        // Keep sequencer base in sync with the pad mirror
        // when they diverge outside transactions (echo
        // adoption, seed, resync).
        if (!textSequencer.busy()
                && !textSequencer.ackedBase()
                        .equals(oldText)
                && !textSequencer.provisional()
                        .equals(oldText)) {
            textSequencer.reset(oldText);
        }
        RemoteTextSequencer.Transaction tx =
                textSequencer.submit(newText, composingStart,
                        composingEnd);
        if (tx == null) {
            // In flight (held as pending target) or
            // composing-only change: mirror unchanged,
            // completion/echo replans against acked base.
            return oldText;
        }
        String reached = executeTextTransaction(tx, oldText);
        if (reached.equals(tx.targetText)) {
            RemoteTextSequencer.Transaction next =
                    textSequencer.completeWritten(tx.id);
            if (next != null) {
                String nextReached =
                        executeTextTransaction(next, reached);
                if (nextReached.equals(next.targetText)) {
                    textSequencer.completeWritten(next.id);
                    return nextReached;
                }
                textSequencer.failWritten(next.id);
                return nextReached;
            }
            return reached;
        }
        textSequencer.failWritten(tx.id);
        return reached;
    }

    private String executeTextTransaction(
            RemoteTextSequencer.Transaction tx,
            String oldText) {
        String reached = oldText;
        for (RemoteTextSequencer.Op op : tx.ops) {
            switch (op.kind) {
                case DEL:
                    // CS: never DEL past the known mirror
                    // (empty-field DEL goes Back in TV apps).
                    int dels = Math.min(op.count,
                            deleteCount(reached.substring(
                                    Math.min(op.cursorTarget,
                                            reached.length()))));
                    for (int i = 0; i < dels; i++) {
                        if (!host.controller().sendKey(
                                RemoteUiChunk.KEY_DEL,
                                RemoteUiChunk.DIR_SHORT)) {
                            return reached;
                        }
                        tvCursor = Math.max(0, tvCursor - 1);
                    }
                    reached = op.resultingText;
                    tvCursor = op.cursorTarget;
                    break;
                case TEXT:
                default:
                    if (!host.controller().sendText(
                            op.text, op.selStart,
                            op.selStart)) {
                        return reached;
                    }
                    reached = op.resultingText;
                    tvCursor = op.cursorTarget;
                    break;
            }
        }
        return reached;
    }

    /** Diff bounds {prefix, oldEnd, newEnd}: common prefix
     *  and common suffix, both backed off to grapheme
     *  boundaries and never overlapping, so removed =
     *  old[prefix, oldEnd) and inserted =
     *  new[prefix, newEnd). Pure, guard-tested. */
    static int[] diffBounds(String oldText, String newText) {
        int prefix = commonPrefix(oldText, newText);
        int suffix = 0;
        int maxSuffix = Math.min(oldText.length(),
                newText.length()) - prefix;
        while (suffix < maxSuffix
                && oldText.charAt(oldText.length() - 1 - suffix)
                        == newText.charAt(
                                newText.length() - 1 - suffix)) {
            suffix++;
        }
        while (suffix > 0
                && (!isGraphemeBoundary(oldText,
                        oldText.length() - suffix)
                    || !isGraphemeBoundary(newText,
                            newText.length() - suffix))) {
            suffix--;
        }
        return new int[]{prefix, oldText.length() - suffix,
                newText.length() - suffix};
    }

    /** Pure phone cursor move (AF): mirror it on the TV
     *  with DPAD left/right so the next typed diff lands
     *  where the user put the cursor. Selection ranges are
     *  not mirrored as ranges — the following edit's diff
     *  deletes/inserts the right span anyway. Moves that
     *  arrive as part of a text edit are ignored here; the
     *  edit itself already placed the TV cursor. */
    private void onPhoneSelection(int selStart, int selEnd) {
        if (applyingRemoteText || !typingOpen) return;
        if (selStart == lastPhoneSelStart
                && selEnd == lastPhoneSelEnd) {
            return;
        }
        lastPhoneSelStart = selStart;
        lastPhoneSelEnd = selEnd;
        if (selStart != selEnd) return;
        if (System.currentTimeMillis() - lastLocalEditAt
                < 300L) {
            return;
        }
        // CS: cursor moves send nothing (Pocket). The
        // next edit's prefix diff deletes/re-adds the
        // suffix; DPAD walks moved TV focus / went Back.
        tvCursor = selStart;
    }

    /** Common prefix length, backed off to a grapheme
     *  boundary in both strings. Pure, guard-tested. */
    static int commonPrefix(String a, String b) {
        int max = Math.min(a.length(), b.length());
        int prefix = 0;
        while (prefix < max
                && a.charAt(prefix) == b.charAt(prefix)) {
            prefix++;
        }
        while (prefix > 0 && (!isGraphemeBoundary(a, prefix)
                || !isGraphemeBoundary(b, prefix))) {
            prefix--;
        }
        return prefix;
    }

    private static boolean isGraphemeBoundary(String s, int at) {
        if (at <= 0 || at >= s.length()) return true;
        java.text.BreakIterator it =
                java.text.BreakIterator.getCharacterInstance();
        it.setText(s);
        return it.isBoundary(at);
    }

    /** Grapheme clusters of {@code s}. Pure, guard-tested. */
    static java.util.List<String> graphemes(String s) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        java.text.BreakIterator it =
                java.text.BreakIterator.getCharacterInstance();
        it.setText(s);
        int start = it.first();
        for (int end = it.next();
                end != java.text.BreakIterator.DONE;
                start = end, end = it.next()) {
            String g = s.substring(start, end);
            // ZWJ sequences are one grapheme (JDK iterator
            // splits them; Android ICU does not).
            if (!out.isEmpty() && (g.equals("\u200D")
                    || out.get(out.size() - 1).endsWith("\u200D"))) {
                out.set(out.size() - 1, out.get(out.size() - 1) + g);
            } else out.add(g);
        }
        return out;
    }

    /** DEL count to erase {@code s}: graphemes, not UTF-16
     *  units or code points. Pure, guard-tested. */
    static int deleteCount(String s) {
        return graphemes(s).size();
    }

    /** TV field text echo; local typing wins for a beat. The
     *  password hint applies even while local typing wins, so
     *  masking is never delayed by the echo guard. Reports
     *  are recorded even while the page is closed (A13 seed). */
    void onImeText(String text, boolean passwordLikely) {
        onImeText(text, passwordLikely,
                RemotePbChunk.capText(text).length(),
                RemotePbChunk.capText(text).length());
    }

    void onImeText(String text, boolean passwordLikely,
                   int selStart, int selEnd) {
        text = RemotePbChunk.capText(text);
        lastTvText = text;
        lastTvTextFresh = true;
        lastTvPassword = passwordLikely;
        int[] tvSel = RemotePbChunk.clampSelection(
                text.length(), selStart, selEnd);
        lastTvSelStart = tvSel[0];
        lastTvSelEnd = tvSel[1];
        if (!typingOpen) return;
        setPasswordMasked(passwordLikely);
        if (typingDirty) {
            // Converge the TV base to the echo without
            // overwriting local text; resync diffs from here.
            keyboardText = text;
            tvCursor = tvSel[1];
            if (text.equals(keyboardInput.getText().toString())) {
                typingDirty = false;
            }
            return;
        }
        if (lastLocalEditAt != 0L
                && System.currentTimeMillis()
                        - lastLocalEditAt < 800L) return;
        if (text.equals(keyboardText)) {
            tvCursor = tvSel[1];
            return;
        }
        applyingRemoteText = true;
        keyboardText = text;
        keyboardInput.setText(text);
        keyboardInput.setSelection(tvSel[0], tvSel[1]);
        lastPhoneSelStart = tvSel[0];
        lastPhoneSelEnd = tvSel[1];
        tvCursor = tvSel[1];
        applyingRemoteText = false;
    }

    void closeAll() {
        appsChunk.closeInstant();
        stopPadRepeats();
        mainHandler.removeCallbacks(sleepTicker);
        if (sleepDialog != null) sleepDialog.dismiss();
        if (deviceDialog != null) deviceDialog.dismiss();
        if (statusRestore != null) {
            mainHandler.removeCallbacks(statusRestore);
            statusRestore = null;
        }
        closeKeyboard();
        clearTypedText();
        lastTvText = "";
        lastTvTextFresh = false;
        lastTvPassword = false;
        typingDirty = false;
        resetMute();
    }
}
