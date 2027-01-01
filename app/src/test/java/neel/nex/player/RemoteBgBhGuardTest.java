package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** BG notification slowdown + BH sleep timer guards. */
public class RemoteBgBhGuardTest {

    private static String read(String rel) throws Exception {
        for (String c : new String[]{rel, "app/" + rel,
                "../app/" + rel}) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    private static String chunk(String name) throws Exception {
        return read("src/main/java/neel/nex/player/" + name);
    }

    // ---- BG pure: idle settle from last tap, bounded ----

    @Test public void bgSettleRunsFromLastTapBounded() {
        // Tap at 10s, key sent 10.2s, checked at 10.2s:
        // idle window is 4s from the tap.
        assertEquals(3_800L, RemoteNotifyChunk.settleDelayMs(
                10_200L, 10_000L, 10_200L));
        // Joining tap at 13s extends: checked then, full
        // idle window again (old code paused at 11.1s).
        assertEquals(4_000L, RemoteNotifyChunk.settleDelayMs(
                13_000L, 13_000L, 10_200L));
        // No tap for a while: at least the 900ms landing
        // settle, never negative.
        assertEquals(900L, RemoteNotifyChunk.settleDelayMs(
                30_000L, 10_000L, 29_500L));
        // Hold cap: first sent 10.2s + 20s cap wins over a
        // fresh tap at 29.9s (bounded, not keep-connected).
        assertEquals(300L, RemoteNotifyChunk.settleDelayMs(
                29_900L, 29_900L, 10_200L));
        assertEquals(0L, RemoteNotifyChunk.settleDelayMs(
                31_000L, 31_000L, 10_200L));
    }

    @Test public void bgOneShotDeadlineCapped() {
        assertEquals(45_000L,
                RemoteNotifyChunk.oneShotDeadlineMs(0L, 0L));
        // Joining tap at 60s cannot push past first+75s.
        assertEquals(75_000L,
                RemoteNotifyChunk.oneShotDeadlineMs(
                        60_000L, 0L));
    }

    @Test public void bgPendingPlayPauseParityAndCap() {
        List<Integer> p = new ArrayList<>();
        int play = RemoteUiChunk.KEY_PLAY_PAUSE;
        int mute = RemoteUiChunk.KEY_MUTE;
        assertTrue(RemoteNotifyChunk.offerPending(p, play));
        // Second held toggle parity-cancels: net nothing.
        assertTrue(RemoteNotifyChunk.offerPending(p, play));
        assertTrue(p.isEmpty());
        assertTrue(RemoteNotifyChunk.offerPending(p, play));
        assertTrue(RemoteNotifyChunk.offerPending(p, mute));
        assertTrue(RemoteNotifyChunk.offerPending(p, play));
        assertTrue(RemoteNotifyChunk.offerPending(p, mute));
        assertEquals(RemoteNotifyChunk.MAX_PENDING_KEYS,
                p.size());
        // Cap: further held keys dropped, never stacked.
        assertFalse(RemoteNotifyChunk.offerPending(p, play));
        assertEquals(RemoteNotifyChunk.MAX_PENDING_KEYS,
                p.size());
    }

    @Test public void bgQueuedPlayPauseParity() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        long now = 1_000_000L;
        assertTrue(q.offerKey(RemoteUiChunk.KEY_PLAY_PAUSE,
                now, 60_000L));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_PLAY_PAUSE,
                now, 60_000L));
        assertEquals(0, q.size());
        assertTrue(q.offerKey(RemoteUiChunk.KEY_PLAY_PAUSE,
                now, 60_000L));
        assertEquals(1, q.size());
    }

    // ---- BG source: closes off DEADLINES, serialized ----

    @Test public void bgClosesDedupedOffDeadlinesSerialized()
            throws Exception {
        String id = chunk("RemoteIdentityChunk.java");
        assertTrue(id.contains("CLOSES"));
        assertTrue(id.contains("nexplayer-tv-remote-close"));
        assertTrue(id.contains("CLOSE_WAITERS"));
        // BL: bounded close pool, no global drain wait.
        assertTrue(id.contains("newFixedThreadPool(4"));
        assertTrue(id.contains("setSoTimeout(250)"));
        // cancelAsync/expire no longer close on DEADLINES.
        assertFalse(id.contains(
                "DEADLINES.execute(new Runnable() {\n"
                + "                    @Override public void run() "
                + "{ closeQuietly(s); }"));
        String session = chunk("RemoteSessionChunk.java");
        assertTrue(session.contains("queueSocketClose()"));
        assertTrue(session.contains("awaitSocketClosed"));
        assertTrue(session.contains("forceCloseFuture"));
        String ui = chunk("RemoteUiChunk.java");
        int awaitAt = ui.indexOf("prev.awaitSocketClosed");
        int connectAt = ui.indexOf("s.connect()");
        assertTrue(awaitAt > 0 && connectAt > awaitAt);
        assertTrue(ui.contains("prev.awaitSocketClosed(300L)"));
        assertFalse(ui.contains("awaitCloses("));
        assertTrue(ui.contains("lastClosedSession"));
        String n = chunk("RemoteNotifyChunk.java");
        assertTrue(n.contains("scheduleSettle"));
        assertTrue(n.contains(
                "main.removeCallbacks(oneShotSettle)"));
        assertTrue(n.contains("IDLE_SETTLE_MS = 4_000L"));
        assertTrue(n.contains("MAX_HOLD_MS = 20_000L"));
    }

    // ---- BH pure ----

    @Test public void boSliderOldSensitivity() throws Exception {
        // BO: progress mapping kept; drag is relative.
        assertEquals(1, RemotePadChunk.sleepSliderMinutes(0));
        assertEquals(30, RemotePadChunk.sleepSliderMinutes(29));
        assertEquals(480, RemotePadChunk.sleepSliderMinutes(479));
        assertEquals(1, RemotePadChunk.sleepSliderMinutes(-5));
        assertEquals(480, RemotePadChunk.sleepSliderMinutes(999));
        assertTrue(RemoteSleepChunk.validMinutes(1));
        assertTrue(RemoteSleepChunk.validMinutes(480));
        assertFalse(RemoteSleepChunk.validMinutes(0));
        assertFalse(RemoteSleepChunk.validMinutes(481));
        String pad = chunk("RemotePadChunk.java");
        assertTrue(pad.contains("relative drag"));
        assertTrue(pad.contains("240f / trackPx"));
    }

    @Test public void bnScreenOffAutoWakeNoDoubleTap() throws Exception {
        String ui = chunk("RemoteUiChunk.java");
        // Connecting itself wakes (probe/quiet excluded).
        assertTrue(ui.contains("if (!probeOnly && !quiet) wake(tv);"));
        assertTrue(ui.contains("connectQuiet"));
        // Known-off queued/live Power toggles on, verified.
        assertTrue(ui.contains("powerQueued && knownOff"));
        assertTrue(ui.contains("scheduleWakeVerify(s);"));
        assertTrue(ui.contains("sessionLive(s) && screenOff()"));
        String sleep = chunk("RemoteSleepChunk.java");
        assertTrue(sleep.contains("retained.connectQuiet(tv);"));
        assertFalse(sleep.contains("retained.connect(tv);"));
    }

    @Test public void bhRemainingRoundsUp() {
        assertEquals(0L, RemoteSleepChunk.remainingMinutes(
                1_000L, 1_000L));
        assertEquals(1L, RemoteSleepChunk.remainingMinutes(
                61_000L, 1_000L));
        assertEquals(2L, RemoteSleepChunk.remainingMinutes(
                61_001L, 1_000L));
    }

    @Test public void bhNeverBlindToggle() {
        assertTrue(RemoteSleepChunk.mayPowerOff(
                true, Boolean.TRUE));
        assertFalse(RemoteSleepChunk.mayPowerOff(
                true, Boolean.FALSE));
        assertFalse(RemoteSleepChunk.mayPowerOff(true, null));
        assertFalse(RemoteSleepChunk.mayPowerOff(
                false, Boolean.TRUE));
    }

    // ---- BH source ----

    @Test public void bhExactAlarmVerifiedPowerOff()
            throws Exception {
        String sleep = chunk("RemoteSleepChunk.java");
        assertTrue(sleep.contains("setAlarmClock"));
        assertTrue(sleep.contains("AlarmClockInfo"));
        assertTrue(sleep.contains("connectDirectProbe(probeTv)"));
        assertTrue(sleep.contains("sendKeyLiveOnly("));
        assertTrue(sleep.contains("RemoteUiChunk.KEY_POWER"));
        // No queued/waking send path in the sleep chunk.
        assertFalse(sleep.contains(".sendKey("));
        assertFalse(sleep.contains("wakeHint"));
        assertTrue(sleep.contains("hostTag(tv.host)"));
        assertTrue(sleep.contains("rearmAfterBoot"));
        String ui = chunk("RemoteUiChunk.java");
        assertTrue(ui.contains("sendKeyLiveOnly"));
        assertTrue(ui.contains("powerState()"));
        assertTrue(ui.contains("lastPowerOn"));
        // Cast/Remote IDs preserved: wake stimulus still
        // gated on no Cast session, sender-nexwake intact.
        assertTrue(ui.contains(
                "CastHostState.get().hasSession()"));
        assertTrue(chunk("RemoteWakeChunk.java")
                .contains("sender-nexwake"));
        String manifest = read("src/main/AndroidManifest.xml");
        assertTrue(manifest.contains(".RemoteSleepReceiver"));
        String layout = read(
                "src/main/res/layout/activity_remote.xml");
        assertTrue(layout.contains("remoteSleepBtn"));
        assertTrue(layout.contains("remoteSleepRemaining"));
        String pad = chunk("RemotePadChunk.java");
        assertTrue(pad.contains("showSleepDialog"));
        // BL slider dialog, no number entry.
        assertTrue(pad.contains("remoteSleepSlider"));
        assertTrue(pad.contains("CLOCK_TICK"));
        assertFalse(pad.contains("remoteSleepInput"));
        assertTrue(pad.contains("RemoteSleepChunk.cancel(a)"));
    }

    @Test public void bhStringsAllNineLocales()
            throws Exception {
        String[] locales = {"values", "values-ru",
                "values-in", "values-bn", "values-hi",
                "values-es", "values-pt-rBR", "values-tr",
                "values-ar"};
        String[] keys = {"remote_sleep_desc",
                "remote_sleep_desc_on", "remote_sleep_chip",
                "remote_sleep_title", "remote_sleep_note",
                "remote_sleep_note_on", "remote_sleep_apply",
                "remote_sleep_turn_off",
                "remote_sleep_set_done",
                "remote_sleep_off_done",
                "remote_sleep_failed"};
        for (String loc : locales) {
            String xml = read("src/main/res/" + loc
                    + "/strings_remote.xml");
            for (String k : keys) {
                assertTrue(loc + " missing " + k,
                        xml.contains("name=\"" + k + "\""));
            }
        }
    }

    @Test public void blSleepLeftExactAlarmNoPhantom()
            throws Exception {
        // BJ: USE_EXACT_ALARM auto-granted, never prompts;
        // setAlarmClock crash on Apply must not return.
        String manifest = read("src/main/AndroidManifest.xml");
        assertTrue(manifest.contains(
                "android.permission.USE_EXACT_ALARM"));
        String sleep = chunk("RemoteSleepChunk.java");
        assertTrue(sleep.contains(
                "catch (RuntimeException e)"));
        // Arm first, store state only after success: no
        // phantom countdown with no alarm behind it.
        int arm = sleep.indexOf("armAlarm(app, triggerAt, token)");
        int store = sleep.indexOf("putString(KEY_TV_TAG");
        assertTrue(arm >= 0 && store > arm);
        // BL: Sleep in old X slot, pill centre, Power right.
        String layout = read(
                "src/main/res/layout/activity_remote.xml");
        int chip = layout.indexOf("remoteSleepBtn");
        int pill = layout.indexOf("remoteDevicePill");
        int power = layout.indexOf("remotePower");
        int padArea = layout.indexOf("remotePadArea");
        assertTrue(chip >= 0 && pill > chip && power > pill
                && chip < padArea);
        assertFalse(layout.contains("@+id/remoteClose"));
        String dialog = read(
                "src/main/res/layout/dialog_remote_sleep.xml");
        assertTrue(dialog.contains("remoteSleepSlider"));
        assertTrue(dialog.contains("android:max=\"479\""));
        assertFalse(dialog.contains("EditText"));
    }

    // ---- BK pure: retry / resend gates ----

    @Test public void bkRetryAndResendGates() {
        // BL: 12s attempts, up to 3, overall budget left.
        assertTrue(RemoteSleepChunk.shouldRetryAttempt(
                1, 12_000L, 20_000L));
        assertFalse(RemoteSleepChunk.shouldRetryAttempt(
                1, 11_999L, 20_000L));
        assertTrue(RemoteSleepChunk.shouldRetryAttempt(
                2, 12_000L, 10_000L));
        assertFalse(RemoteSleepChunk.shouldRetryAttempt(
                3, 12_000L, 10_000L));
        assertFalse(RemoteSleepChunk.shouldRetryAttempt(
                1, 12_000L, 3_000L));
        // Second press only while TV still reports ON
        // well after the first verified send.
        assertTrue(RemoteSleepChunk.mayResend(
                1, 2_500L, Boolean.TRUE));
        assertFalse(RemoteSleepChunk.mayResend(
                1, 2_499L, Boolean.TRUE));
        assertFalse(RemoteSleepChunk.mayResend(
                1, 9_000L, Boolean.FALSE));
        assertFalse(RemoteSleepChunk.mayResend(
                1, 9_000L, null));
        assertTrue(RemoteSleepChunk.mayResend(
                2, 9_000L, Boolean.TRUE));
        assertFalse(RemoteSleepChunk.mayResend(
                3, 9_000L, Boolean.TRUE));
        assertFalse(RemoteSleepChunk.mayResend(
                0, 9_000L, Boolean.TRUE));
    }

    @Test public void bkLiveChipFinalMinute() {
        assertEquals("2 min",
                RemotePadChunk.sleepChipText(61_000L, "2 min"));
        assertEquals("1:00",
                RemotePadChunk.sleepChipText(60_000L, "1 min"));
        assertEquals("0:42",
                RemotePadChunk.sleepChipText(41_200L, "1 min"));
        assertEquals("0:01",
                RemotePadChunk.sleepChipText(400L, "1 min"));
        assertEquals("0:00",
                RemotePadChunk.sleepChipText(0L, "1 min"));
    }

    @Test public void bkHeaderGapsAnimatedLiveResume()
            throws Exception {
        String layout = read(
                "src/main/res/layout/activity_remote.xml");
        assertTrue(layout.contains("remotePadHeader"));
        assertTrue(layout.contains(
                "android:layout_weight=\"1\""));
        int chip = layout.indexOf("remoteSleepBtn");
        String around = layout.substring(
                Math.max(0, chip - 500),
                Math.min(layout.length(), chip + 700));
        assertTrue(around.contains(
                "android:minWidth=\"40dp\""));
        String pad = chunk("RemotePadChunk.java");
        assertTrue(pad.contains("sleepChipText"));
        assertTrue(pad.contains("void refreshSleepChip()"));
        String activity = chunk("RemoteActivity.java");
        assertTrue(activity.contains(
                "padChunk.refreshSleepChip()"));
    }

    @Test public void bmFixedSlotsSliderRemembered()
            throws Exception {
        // Default 1, remembered value clamped 1-480.
        assertEquals(1, RemoteSleepChunk.clampLastMinutes(0));
        assertEquals(20, RemoteSleepChunk.clampLastMinutes(20));
        assertEquals(480,
                RemoteSleepChunk.clampLastMinutes(999));
        String layout = read(
                "src/main/res/layout/activity_remote.xml");
        // Equal fixed slots: timer expands inside its slot,
        // TV pill geometry identical idle/armed.
        assertTrue(layout.contains("remoteSleepSlot"));
        assertTrue(layout.contains("remotePowerSlot"));
        assertEquals(2, layout.split(
                "android:layout_width=\"86dp\"", -1).length - 1);
        String pad = chunk("RemotePadChunk.java");
        assertFalse(pad.contains("animateDeviceNameWidth"));
        assertTrue(pad.contains(
                "RemoteSleepChunk.lastMinutes(a)"));
        String sleep = chunk("RemoteSleepChunk.java");
        assertTrue(sleep.contains("KEY_LAST_MINUTES"));
        assertTrue(sleep.contains(
                ".putInt(KEY_LAST_MINUTES, minutes)"));
        // Slider 15% shorter (26dp side margins), thicker
        // 6dp track, starts at 1.
        String dialog = read(
                "src/main/res/layout/dialog_remote_sleep.xml");
        assertTrue(dialog.contains(
                "android:layout_marginStart=\"26dp\""));
        assertTrue(dialog.contains("@drawable/seek_track"));
        assertTrue(dialog.contains(
                "android:progress=\"0\""));
        String track = read(
                "src/main/res/drawable/seek_track.xml");
        assertTrue(track.contains("android:height=\"6dp\""));
    }

    @Test public void bkDedicatedVerifiedFireIdentity()
            throws Exception {
        String sleep = chunk("RemoteSleepChunk.java");
        // Own controller/session identity + locks, waits
        // out a notification one-shot, checks send result,
        // verifies off, retries fresh, logs outcome.
        assertTrue(sleep.contains(
                "RemoteUiChunk.create(probeApp)"));
        assertTrue(sleep.contains("PARTIAL_WAKE_LOCK"));
        assertTrue(sleep.contains("createWifiLock"));
        assertTrue(sleep.contains("oneShotActive()"));
        assertTrue(sleep.contains(
                "boolean sent = c.sendKeyLiveOnly("));
        assertTrue(sleep.contains("retryAttempt()"));
        assertTrue(sleep.contains("sleep-fire outcome="));
        assertTrue(sleep.contains("mayResend("));
        // Still never queued/waking/Cast: no sendKey queue
        // path, no wake hint, no Cast wake stimulus.
        assertFalse(sleep.contains(".sendKey("));
        assertFalse(sleep.contains("wakeHint"));
        assertFalse(sleep.contains("castConnectWake"));
        assertFalse(sleep.contains("sender-nexwake"));
        String manifest = read("src/main/AndroidManifest.xml");
        assertTrue(manifest.contains(
                "android.permission.CHANGE_WIFI_STATE"));
        assertTrue(manifest.contains(
                "android.permission.WAKE_LOCK"));
        String notify = chunk("RemoteNotifyChunk.java");
        assertTrue(notify.contains("oneShotActive()"));
    }

    @Test public void blRetryAlarmBounded() {
        long t = 1_000_000L;
        assertTrue(RemoteSleepChunk.shouldRetryAlarm(
                "unreachable", 0, t, t + 40_000L));
        assertTrue(RemoteSleepChunk.shouldRetryAlarm(
                "still-on", 1, t, t + 140_000L));
        assertFalse(RemoteSleepChunk.shouldRetryAlarm(
                "unreachable", 2, t, t + 40_000L));
        assertFalse(RemoteSleepChunk.shouldRetryAlarm(
                "already-off", 0, t, t + 40_000L));
        assertFalse(RemoteSleepChunk.shouldRetryAlarm(
                "sent-off", 0, t, t + 40_000L));
        assertFalse(RemoteSleepChunk.shouldRetryAlarm(
                "unreachable", 0, t, t + 200_000L));
    }

    @Test public void blFastReconnectAndProbeMode()
            throws Exception {
        String ui = chunk("RemoteUiChunk.java");
        // Probe-only sleep: no retry/discovery/wake.
        assertTrue(ui.contains("connectDirectProbe"));
        assertTrue(ui.contains("probeOnly"));
        assertTrue(ui.contains("if (probeOnly) return;"));
        // Parallel Cast stimulus, immediate burst/WoL.
        assertTrue(ui.contains("nexplayer-tv-remote-castwake"));
        assertTrue(ui.indexOf("cast.start()")
                < ui.indexOf("RemoteWakeChunk.wakeBurst(",
                        ui.indexOf("cast.start()")));
        // Restart stuck attempt at probe expiry, fast retry.
        assertTrue(ui.contains("> 1_500L"));
        String notify = chunk("RemoteNotifyChunk.java");
        assertTrue(notify.contains("acquireOneShotLocks"));
        assertTrue(notify.contains("releaseOneShotLocks"));
        assertTrue(notify.contains("PARTIAL_WAKE_LOCK"));
        String wake = chunk("RemoteWakeChunk.java");
        assertTrue(wake.contains("sender-nexwake"));
    }

    @Test public void boNotificationPowerInstant() throws Exception {
        // Decision (BQ evidence-based): known-off POWER;
        // reports ON + no failed attempt = real toggle
        // however slow (lock-screen cold connect tapped
        // twice, nothing — the elapsed-only misread);
        // failed attempt first = stimulus woke it,
        // WAKEUP only; unknown slow = WAKEUP + verify.
        assertEquals(RemoteUiChunk.KEY_POWER,
                RemoteUiChunk.powerToggleKey(
                        false, 9_000L, 0L, true));
        assertEquals(RemoteUiChunk.KEY_POWER,
                RemoteUiChunk.powerToggleKey(
                        true, 500L, 300L, false));
        assertEquals(RemoteUiChunk.KEY_POWER,
                RemoteUiChunk.powerToggleKey(
                        true, 9_000L, 4_000L, false));
        assertEquals(RemoteUiChunk.KEY_WAKEUP,
                RemoteUiChunk.powerToggleKey(
                        true, 9_000L, 4_000L, true));
        assertEquals(RemoteUiChunk.KEY_POWER,
                RemoteUiChunk.powerToggleKey(
                        null, 500L, 300L, false));
        assertEquals(RemoteUiChunk.KEY_POWER,
                RemoteUiChunk.powerToggleKey(
                        null, 9_000L, 2_000L, false));
        assertEquals(RemoteUiChunk.KEY_WAKEUP,
                RemoteUiChunk.powerToggleKey(
                        null, 9_000L, 0L, false));
        assertEquals(RemoteUiChunk.KEY_WAKEUP,
                RemoteUiChunk.powerToggleKey(
                        null, 9_000L, 4_000L, true));
        String n = chunk("RemoteNotifyChunk.java");
        assertTrue(n.contains("c.sendPowerToggle();"));
        assertTrue(n.contains("oneShot.sendPowerToggle();"));
        String ui = chunk("RemoteUiChunk.java");
        assertTrue(ui.contains("powerTogglePending"));
        assertTrue(ui.contains("powerToggleAttemptFailed"));
        assertTrue(ui.contains("attemptTransportUp"));
        assertTrue(ui.contains("silentBeyond(30_000L)"));
        assertTrue(ui.contains("}, 900L);"));
    }

    @Test public void boWidgetTimerPill() throws Exception {
        assertEquals("00:03", RemoteWidgetProvider.timerText(3_000L));
        assertEquals("20:00",
                RemoteWidgetProvider.timerText(20 * 60_000L));
        assertEquals("1:00:00",
                RemoteWidgetProvider.timerText(3600_000L));
        String w = chunk("RemoteWidgetProvider.java");
        assertTrue(w.contains("setCountDown"));
        assertTrue(w.contains("timerAppeared"));
        assertTrue(w.contains("timerEnded"));
        String sleep = chunk("RemoteSleepChunk.java");
        assertTrue(sleep.contains("timerAppeared(app)"));
        assertTrue(sleep.contains("timerEnded(app"));
    }

    @Test public void bpWidgetTimerPillPositionSolidSmooth()
            throws Exception {
        String w = chunk("RemoteWidgetProvider.java");
        // Smooth: partial frames only, ~16ms, ease-out.
        assertTrue(w.contains("partiallyUpdateAppWidget"));
        assertTrue(w.contains("PILL_FRAME_MS = 16L"));
        // Direction: appear right->left (+shift settling
        // to 0), fade left->right (+shift growing).
        assertTrue(w.contains(
                "pillShiftDp = PILL_SHIFT_DP * (1f - e)"));
        assertTrue(w.contains(
                "pillShiftDp = PILL_SHIFT_DP * e"));
        // No negative count: final-seconds static swap +
        // immediate deadline fade (BQ superseded the
        // 0:00 hold).
        assertTrue(w.contains("timerFinalSeconds"));
        assertTrue(w.contains("scheduleExpiryHold"));
        String sleep = chunk("RemoteSleepChunk.java");
        assertTrue(sleep.contains("timerDeadline(app,"));
        // All 8 designs: pill is a centred overlay (title
        // row full width, NexRemote never ellipsised by
        // it) with a solid combo-colour background.
        String[] styles = {"warm_arcs", "warm_dots",
                "warm_blob", "coral", "sage", "ocean",
                "lavender", "charcoal"};
        for (String st : styles) {
            String l = read("src/main/res/layout/"
                    + "widget_nexremote_" + st
                    + "_compact.xml");
            assertTrue(st, l.contains(
                    "center_vertical|end"));
            assertTrue(st, l.contains(
                    "@drawable/widget_timer_pill_" + st));
            // Pill after the content column = overlay.
            assertTrue(st, l.indexOf("widgetNexRemoteTimer")
                    > l.indexOf("widgetNexRemoteTv"));
            String d = read("src/main/res/drawable/"
                    + "widget_timer_pill_" + st + ".xml");
            // Solid fill (BR soft alpha rim is fine).
            assertTrue(st, d.contains("<solid"));
            assertTrue(st, d.contains("<solid"));
        }
    }

    @Test public void bqWidgetPillColourMinusFluid()
            throws Exception {
        String w = chunk("RemoteWidgetProvider.java");
        // Fluid: partial frames only, cached targets, no
        // full updateAll inside the animation path.
        assertTrue(w.contains("PILL_ANIM_MS = 520L"));
        assertTrue(w.contains("cachedIds"));
        assertTrue(w.contains("refreshTargets"));
        int anim = w.indexOf("private static void animatePill");
        int animEnd = w.indexOf("private static void partialPill");
        assertFalse(w.substring(anim, animEnd)
                .contains("updateAll"));
        // Appear/cancel-fade replay when leaving the app.
        assertTrue(w.contains("appBackgrounded"));
        assertTrue(w.contains("pendingAppear"));
        assertTrue(w.contains("pendingFadeMs"));
        String act = chunk("RemoteActivity.java");
        assertTrue(act.contains(
                "RemoteWidgetProvider.appBackgrounded(this)"));
        // No minus, no hold: pre-deadline alarm swaps to
        // static final-seconds text, fade at deadline,
        // already-faded timer never replays.
        assertTrue(w.contains("FINAL_SWAP_MS = 2_500L"));
        assertTrue(w.contains("fadedForTrigger"));
        assertTrue(w.contains("timerDeadline"));
        String sleep = chunk("RemoteSleepChunk.java");
        assertTrue(sleep.contains("ACTION_PRE"));
        assertTrue(sleep.contains("armPreExpiry"));
        assertTrue(sleep.contains("onPreExpiry"));
        String recv = chunk("RemoteSleepReceiver.java");
        assertTrue(recv.contains("ACTION_PRE"));
        // Compact/lock notification: no TV name text.
        String compact = read("src/main/res/layout/"
                + "remote_notification_compact.xml");
        assertFalse(compact.contains("remoteNotifTitle"));
        assertFalse(compact.contains("TextView"));
        String notify = chunk("RemoteNotifyChunk.java");
        assertFalse(notify.contains(
                ".setContentTitle(name)"));
        assertTrue(notify.contains(
                ".setContentTitle(\"NexRemote\")"));
        // Matching pill per design: solid tinted fill,
        // never plain white (charcoal stays dark).
        String[] styles = {"warm_arcs", "warm_dots",
                "warm_blob", "coral", "sage", "ocean",
                "lavender", "charcoal"};
        for (String st : styles) {
            String d = read("src/main/res/drawable/"
                    + "widget_timer_pill_" + st + ".xml");
            assertFalse(st, d.contains("#FFFFFF"));
            assertFalse(st, d.contains("#FFF5F5"));
            assertFalse(st, d.contains("#FAF5FF"));
            assertFalse(st, d.contains("#F6F8F2"));
            assertFalse(st, d.contains("#FFF8F0"));
            assertTrue(st, d.contains("<solid"));
        }
    }

    @Test public void brSwipeRelockPadPowerWidgetPill()
            throws Exception {
        // Swipe relock: stale OFF report never toggles
        // for non-Power input; fresh still-off does;
        // explicit Power gets long-grace retry only.
        assertFalse(RemoteUiChunk.wakeVerifyShouldPower(
                false, false, false, false, true));
        assertTrue(RemoteUiChunk.wakeVerifyShouldPower(
                false, true, false, false, false));
        assertFalse(RemoteUiChunk.wakeVerifyShouldPower(
                true, true, true, true, true));
        assertFalse(RemoteUiChunk.wakeVerifyShouldPower(
                false, false, false, true, false));
        assertTrue(RemoteUiChunk.wakeVerifyShouldPower(
                false, false, false, true, true));
        assertTrue(RemoteUiChunk.wakeVerifyShouldPower(
                null, false, true, true, true));
        assertFalse(RemoteUiChunk.wakeVerifyShouldPower(
                null, false, false, true, true));
        String ui = chunk("RemoteUiChunk.java");
        assertTrue(ui.contains("powerReportSeq"));
        assertTrue(ui.contains("wakeVerifyShouldPower"));
        // Pad + list Power: same toggle as notification.
        String pad = chunk("RemotePadChunk.java");
        assertTrue(pad.contains(
                "host.controller().sendPowerToggle()"));
        String act = chunk("RemoteActivity.java");
        assertTrue(act.contains(
                "return controller.sendPowerToggle();"));
        // Widget pill: one floor rounding, permanent
        // MM:SS width, shift inside end margin.
        assertEquals("00:01",
                RemoteWidgetProvider.timerText(1_700L));
        assertEquals("00:02",
                RemoteWidgetProvider.timerText(2_500L));
        assertEquals("00:00",
                RemoteWidgetProvider.timerText(900L));
        String w = chunk("RemoteWidgetProvider.java");
        assertTrue(w.contains("PILL_SHIFT_DP = 8f"));
        String[] styles = {"warm_arcs", "warm_dots",
                "warm_blob", "coral", "sage", "ocean",
                "lavender", "charcoal"};
        for (String st : styles) {
            String l = read("src/main/res/layout/"
                    + "widget_nexremote_" + st
                    + "_compact.xml");
            // BS: old mid position (no marginTop shift),
            // slightly right (marginEnd 8dp = shift, so the
            // animation stays inside the box), small pill.
            assertFalse(st, l.contains(
                    "android:layout_marginTop=\"6dp\""));
            assertTrue(st, l.contains(
                    "android:layout_marginEnd=\"8dp\""));
            assertTrue(st, l.contains(
                    "center_vertical|end"));
            assertTrue(st, l.contains(
                    "android:textSize=\"10sp\""));
            String d = read("src/main/res/drawable/"
                    + "widget_timer_pill_" + st + ".xml");
            // Subtle blend: soft alpha rim.
            assertTrue(st, d.contains("#59"));
        }
        // Prewarm probe: send only at/after deadline.
        assertFalse(RemoteSleepChunk.maySendAt(100L, 200L));
        assertTrue(RemoteSleepChunk.maySendAt(200L, 200L));
        String sleep = chunk("RemoteSleepChunk.java");
        assertTrue(sleep.contains("probeSendNotBeforeMs"));
        assertTrue(sleep.contains("abortProbe()"));
        assertTrue(sleep.contains("beforeDeadline"));
    }

    @Test public void btWidgetPillPreHideCleanAppear()
            throws Exception {
        String w = chunk("RemoteWidgetProvider.java");
        // BT: timer set pre-hides the pill (alpha 0,
        // shifted) with content already set, instead of
        // leaving it solid and resetting alpha in onStop
        // (the 8.1.5 flicker/teleport glitch).
        int appeared = w.indexOf("static void timerAppeared");
        int bg = w.indexOf("static void appBackgrounded");
        String a = w.substring(appeared, bg);
        assertTrue(a.contains("pillAlpha = 0f"));
        assertTrue(a.contains(
                "pillShiftDp = PILL_SHIFT_DP"));
        assertTrue(a.contains("partialPill("));
        assertFalse(a.contains("pillAlpha = 1f"));
        // Appear waits out the home transition, is
        // generation-guarded, re-pends if back in the
        // app, and a stale pending appear snaps visible
        // (pill never stays pre-hidden).
        assertTrue(w.contains("APPEAR_SETTLE_MS = 340L"));
        assertTrue(w.contains("appearDelay"));
        assertTrue(w.contains("gen != pillGeneration"));
        assertTrue(w.contains("padForeground()"));
        // Appear stream: no content start frame, no
        // target refresh — alpha/translation only from
        // the first frame, posted immediately.
        int anim = w.indexOf(
                "private static void animatePill");
        int animEnd = w.indexOf(
                "private static void partialPill");
        String an = w.substring(anim, animEnd);
        assertTrue(an.contains(
                "if (!appearing) refreshTargets(app)"));
        assertTrue(an.contains(
                "if (!appearing) partialPill(app, 2, false)"));
        assertTrue(an.contains("main.post(pillAnim)"));
        assertFalse(an.contains("updateAll"));
    }
}
