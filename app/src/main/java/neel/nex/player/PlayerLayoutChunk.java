package neel.nex.player;

import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.view.View;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.WindowInsetsCompat;

import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;


/**
 * Video player powered by prebuilt libVLC (VLC 3.6.x).
 * Defaults from spec: Hardware Acceleration = Full, Audio Output =
 * AudioTrack since v7 (was OpenSL ES — see Prefs.audioOut).
 * Subtitles work exactly like VLC: embedded tracks + external .srt/.ass/.vtt
 * next to the video, passed in by BrowserActivity (EXTRA_SUBTITLES).
 *
 * v7 PLAYBACK-QUALITY FIXES (root causes, from the v6 test recording +
 * the libVLC 3.6.5 AAR, verified by decompiling it):
 *  1. REDUNDANT SUBTITLE SURFACE — v6 added its own full-screen
 *     translucent subtitle SurfaceView AND called
 *     getVLCVout().setSubtitlesView() on it. But MediaPlayer.attachViews
 *     takes a DisplayManager as its 2nd argument, not a subtitle view:
 *     VideoHelper (bytecode-verified) creates its OWN video AND subtitle
 *     SurfaceViews inside the VLCVideoLayout and calls
 *     IVLCVout.setVideoView + setSubtitlesView itself. Two full-screen
 *     translucent SurfaceViews forced SurfaceFlinger into GPU composition
 *     instead of the hardware overlay plane for the video -> dropped /
 *     stuck frames and a softer picture than stock VLC on the same file.
 *     FIX: the standalone subtitleView is DELETED (layout + code) and
 *     the setSubtitlesView call is gone; attachViews(..., true, false)
 *     lets VideoHelper own both surfaces inside VLCVideoLayout, exactly
 *     like stock VLC. (Bytecode check, VideoHelper.init: attachViews'
 *     3rd boolean (A) gates the subtitle-surface inflation; its 4th
 *     boolean (B) is NEGATED on the way into init, and init inflates a
 *     video SurfaceView when !B is true and a TextureView when !B is
 *     false — so B=false means SurfaceView (hardware overlay plane),
 *     B=true would mean TextureView (GPU composition). v6 already
 *     passed (true, false), i.e. SurfaceView + VideoHelper subtitle
 *     surface; the v6 bug was ONLY the extra standalone subtitleView
 *     and the setSubtitlesView call on top of it. A first v7 draft
 *     wrongly "fixed" this to (true, true) — TextureView — and was
 *     corrected back to (true, false) before delivery.) No other
 *     surface/view sits over the video.
 *  2. PLAY/PAUSE BACK TO BOTTOM CENTRE — small circle in the middle of
 *     the bottom icon row, like vlc_85. The centre placement was a
 *     workaround for the subtitle overlap; VideoHelper's own subtitle
 *     surface renders subtitles at the bottom of the video frame above
 *     the seek bar, as in VLC, so nothing collides any more.
 *  3. UI-THREAD BLOCK AT PLAYBACK START — v6's attachExternalSubtitles
 *     did a full SMB folder listing synchronously on the UI thread in
 *     onCreate before play() — seconds of network I/O blocking the main
 *     thread at the exact moment playback should start (the black 0:00
 *     screen in the v6 recording). FIX: BrowserActivity already lists
 *     the folder before opening the player, so it passes matching
 *     subtitle file URIs via EXTRA_SUBTITLES and the player attaches
 *     ONLY those as slaves before play. No extras -> no external
 *     subtitles (embedded tracks still work). PlayerActivity NEVER does
 *     a network folder listing any more.
 *  4. CACHING — was --network-caching=1500; router USB-disk SMB reads
 *     are bursty and 1500 ms underruns -> stalls/skips. Now
 *     --network-caching=5000 and --file-caching=3000. VlcSmb browsing
 *     is raised to 3000 ms too.
 *  5. AUDIO OUTPUT — was --aout=opensles (spec default), but stock VLC
 *     Android's default is AudioTrack and OpenSL ES is deprecated on
 *     modern Android; its clock jitter can make libVLC drop video
 *     frames to stay in sync. Prefs.audioOut() now defaults to
 *     "audiotrack" (fresh installs only; a saved choice is untouched),
 *     and Settings shows AudioTrack checked by default. OpenSL ES stays
 *     selectable. Deliberate deviation from spec point 7, recorded here.
 *  6. VIDEO STOPS ON INTERRUPT — onPause() pauses promptly and
 *     NOTHING auto-resumes it (4.1.2 Fix 4): backgroundPaused is set,
 *     the exact position is captured and the frozen frame is retained
 *     (PixelCopy overlay) so returning from Home/lock/recents shows
 *     the paused scene immediately, with a muted same-position
 *     preview redraw underneath. Playback restarts only when the
 *     user presses Play. (This supersedes the old autoPaused
 *     auto-resume.)
 *  7. TRACK-SWITCH WATCHDOG REMOVED — the v6 +150 ms seek nudge caused
 *     a visible frame skip. Only the transient-Paused auto-resume
 *     within the 300 ms switch window remains, and only when the user
 *     did not pause deliberately. No watchdog or seek runs during
 *     normal playback.
 *  8. KEPT: --avcodec-hw=any (Full acceleration), setVideoScale() only
 *     for aspect (never updateVideoSurfaces), 3 s auto-hide, tap to
 *     toggle, immersive fullscreen, no toasts.
 *  9. 4.1.3 START/RESUME JITTER — playback used to start the default
 *     track at 0:00, then switch tracks (unconditionally, even to
 *     the already-current track: decoder restart) and seek to the
 *     resume point on the first Playing event. Now :start-time and
 *     :audio-language/:sub-language media options preselect the
 *     resume point and preferred tracks before play; the post-start
 *     check switches only a track that is not already current
 *     (exact remembered name still wins), and a remembered audio
 *     pick starts muted until that check unmutes it, so no
 *     wrong-track blip is audible. See addTrackPreselectOptions
 *     for why exact-name preselection is not possible pre-play.
 *
 * v7 PLAYER UI — stock VLC faithfully (vlc_85.jpg), NexPlayer blue seek
 * bar instead of VLC orange: filename centred at top (2 lines); bottom
 * row [CC] [audio] [aspect + live Fit/Fill/16:9 label] ... centre small
 * play/pause circle ... [fullscreen-exit] [...] menu. "..." menu is a
 * dark scrollable popup with ONLY working entries (no dead Equalizer /
 * Play as audio / Pop-Up / Bookmarks / A-B repeat / chapter entries —
 * not feasible with the libVLC Java API, so they are omitted, not
 * faked). Audio & Subtitles is ONE panel with TWO COLUMNS, like VLC.
 * Double-tap seek shows "-10s (16:14)" / "+10s (16:34)" — target time
 * included. Video never moves, controls overlay with gradient scrims,
 * auto-hide after 3 s, tap to toggle, immersive fullscreen, no toasts.
 */
/** Chunk of PlayerActivity — split for size only; behavior identical to the
 *  original single file. See PlayerActivity for the assembled class. */
abstract class PlayerLayoutChunk extends PlayerStartChunk {
    // Cross-chunk declarations (implemented in a later chunk).
    protected abstract void showCenterChip(String text, int iconRes, long millis);
    /** Pads module-added tool buttons like the player's own. */
    protected abstract void applyModuleToolPadding(int padPx);
    protected void layoutForScreen() {
        if (topBar == null || controlsBar == null) return;
        boolean portrait = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_PORTRAIT && !landscapeFallbackApplied;
        int l = 0, t = 0, r = 0, b = 0;
        if (lastInsets != null && !landscapeFallbackApplied) {
            Insets cut = lastInsets.getInsets(WindowInsetsCompat.Type.displayCutout());
            Insets bars = lastInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            l = Math.max(cut.left, bars.left);
            t = Math.max(cut.top, bars.top);
            r = Math.max(cut.right, bars.right);
            b = Math.max(cut.bottom, bars.bottom);
        }
        int side = dpx(portrait ? 8 : 16);
        topBar.setPadding(side + l, dpx(12) + t, side + r, topBar.getPaddingBottom());
        int cSide = dpx(portrait ? 12 : 24);
        controlsBar.setPadding(cSide + l, controlsBar.getPaddingTop(), cSide + r, dpx(14) + b);
        int toolPad = dpx(portrait ? 6 : 9);
        for (int id : new int[]{R.id.btnLockTool, R.id.btnAspect, R.id.btnSpeed, R.id.btnSleep, R.id.btnRotate}) {
            View tool = findViewById(id);
            if (tool != null) tool.setPadding(toolPad, tool.getPaddingTop(), toolPad, tool.getPaddingBottom());
        }
        applyModuleToolPadding(toolPad);
        TextView next = findViewById(R.id.btnNextEpisode);
        if (next != null) {
            next.setText(portrait ? "" : getString(R.string.player_next_episode));
            next.setCompoundDrawablePadding(portrait ? 0 : dpx(6));
            next.setPadding(dpx(portrait ? 10 : 12), 0, dpx(portrait ? 10 : 14), 0);
        }
    }

    protected int dpx(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------ v8 orientation

    /** Apply the Settings video orientation: "landscape" = force landscape
     *  (default, current behaviour), "automatic" = sensor, "portrait" =
     *  force portrait. Called in onCreate AND onResume. */
    /** 4.1: the Rotate button's choice for this video only
     *  ("landscape" / "portrait"); null = follow Settings. */
    protected String orientationOverride = null;

    /** The orientation in force: the Rotate button's, else Settings'. */
    protected String videoOrientation() {
        if (orientationOverride != null) return orientationOverride;
        return prefs == null ? "landscape" : prefs.videoOrientation();
    }

    /** 4.1: Rotate (tools row) — flip between landscape and portrait
     *  for this video. Settings stay as they are. */
    protected void toggleRotation() {
        if (castMode != null || castPortraitLatch) return;
        // The in-app landscape fallback (system ignored the request)
        // looks landscape too, though the window is portrait.
        boolean nowLandscape = landscapeFallbackApplied
                || getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        orientationOverride = nowLandscape ? "portrait" : "landscape";
        // Either way, undo the in-app rotation: portrait wants none, and
        // landscape is asked of the system again (the fallback can re-run).
        clearLandscapeFallback();
        applyOrientation();
        showCenterChip(getString(nowLandscape ? R.string.player_portrait : R.string.player_landscape), 0, 1000);
        // Rotation lock / OEM quirk: if the system doesn't turn to
        // landscape, rotate in-app (checkLandscapeFallback re-checks).
        if (!nowLandscape) handler.postDelayed(this::checkLandscapeFallback, 1500);
    }

    protected void applyOrientation() {
        // 5.4.17: the cast screen is portrait, always —
        // onResume/onConfigurationChanged re-asserting the
        // video orientation must not fight it. 6.0.3: the
        // latch covers the gap before castMode exists
        // (onCreate, when the target is already known), so
        // landscape is never requested at all for cast.
        if (castMode != null || castPortraitLatch) {
            try {
                setRequestedOrientation(ActivityInfo
                        .SCREEN_ORIENTATION_PORTRAIT);
            } catch (Exception ignored) {}
            return;
        }
        if (prefs == null) return;
        try {
            String o = videoOrientation();
            if ("automatic".equals(o)) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR);
            } else if ("portrait".equals(o)) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            } else {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            }
        } catch (Exception ignored) {}
    }

    /** v15: start playback only once the window is actually
     *  landscape. applyOrientation() requests landscape in onCreate,
     *  but the system rotation lands ~1 s later — and startPlayback()
     *  used to attach the surface immediately, so the first second of
     *  video rendered as a small centred box in a portrait window.
     *  v13 deferred the start but its 1000 ms safety net fired
     *  BEFORE the rotation landed, so playback still started in
     *  portrait — and the separate 500 ms onResume fallback could
     *  rotate the root in-app while the system rotation was still
     *  in flight, flashing the layout with a vertical filename.
     *  Now: NEVER start while portrait. Wait for
     *  onConfigurationChanged (the black portrait cover hides the
     *  layout meanwhile). If the system rotation never lands
     *  (rotation lock, OEM quirk), the safety net applies the in-app
     *  rotation FIRST, then lifts the cover and starts playback — so
     *  playback can never stall forever, and it can never start in
     *  portrait either.
     *
     *  The wait is a DEADLINE, not a boolean. The old
     *  deferredStartWaited flag was set by the onCreate call and
     *  then read by the onResume call a few ms later in the same
     *  launch: that re-entry removed the 2 s callback and fell
     *  straight into the safety net, starting playback in
     *  portrait with the in-app rotation — the tiny rotated
     *  corner picture on device. Now every re-entry before the
     *  deadline re-posts only the REMAINING wait; the safety net
     *  can fire solely from the deadline callback (or a re-entry
     *  after it). onPause disarms the deadline while playback
     *  has not started, so a return gets a fresh wait for the
     *  re-asserted orientation request. */
    protected long deferredStartDeadlineMs = 0;
    protected void maybeStartPlayback() {
        if (playbackStarted || isFinishing() || isDestroyed()) return;
        // Deferred first start must not fire in the background;
        // onResume re-runs this when the user comes back.
        if (backgrounded) return;
        handler.removeCallbacks(deferredPlaybackStart);
        // 5.4.13: cast start bypasses the landscape wait.
        // The wait exists so the LOCAL surface never attaches
        // in a portrait window; a cast load attaches no local
        // surface, and making it wait up to 2 s for rotation
        // (or the safety net) only delayed the sout start
        // behind the portrait cover. Orientation is still
        // requested as usual for the cast panel.
        if (castPortraitLatch
                || PlayerCastMode.shouldRoute(this, vaultPlayback)) {
            castPortraitLatch = true;
            deferredStartDeadlineMs = 0;
            applyOrientation();
            forceHidePortraitCover();
            playbackStarted = true;
            startPlaybackGuarded();
            return;
        }
        boolean landscapeRequired = prefs != null && "landscape".equals(videoOrientation());
        boolean isLandscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        if (landscapeRequired && !isLandscape && !landscapeFallbackApplied) {
            long now = SystemClock.uptimeMillis();
            deferredStartDeadlineMs = PlayerPlaybackGate.armDeadline(
                    now, deferredStartDeadlineMs);
            showPortraitCoverIfNeeded();
            if (!PlayerPlaybackGate.safetyNetDue(now, deferredStartDeadlineMs)) {
                // Still waiting for the system rotation. Re-post
                // only what is left of the original wait — an
                // onResume/onNewIntent re-entry must neither
                // cancel it nor restart it.
                handler.postDelayed(deferredPlaybackStart,
                        PlayerPlaybackGate.remainingWaitMs(
                                now, deferredStartDeadlineMs));
                return;
            }
            // Safety net: the system never rotated — rotate in-app
            // FIRST (synchronously, final geometry), then lift
            // the cover and start. If the root has no size yet,
            // the fallback posts its apply and re-enters here;
            // starting before that would attach the surface at
            // portrait size.
            if (!checkLandscapeFallback()) return;
        }
        deferredStartDeadlineMs = 0;
        // Round-3 patch 05 (narrowed): a cover that is already
        // up for the portrait->landscape wait stays up THROUGH
        // attach instead of lifting here, before startPlayback.
        // The 13:58 log's left-side flash is the surface churn
        // after attach (opaque-vout fail, display remove/
        // recreate, resize flip) — geometry settling does not
        // mean that churn is over, so the surface/layout event
        // lifts are held too (hidePortraitCover no-ops while
        // held) and the cover lifts on Playing + two frames
        // (liftStartCoverOnPlaying), with a 1.5 s safety so it
        // can never trap playback. Starts with no cover up
        // (already landscape, next episode, retry) are
        // unchanged: no new black flash is introduced there.
        if (portraitCover != null
                && portraitCover.getVisibility() == View.VISIBLE) {
            startCoverHeld = true;
            startCoverGeneration++;
            handler.removeCallbacks(startCoverSafety);
            handler.postDelayed(startCoverSafety, 1500);
        }
        playbackStarted = true;
        startPlaybackGuarded();
    }

    /** First start must never crash the start page: any
     *  synchronous failure inside startPlayback (engine,
     *  attach, media) becomes the playback error dialog with
     *  the cover lifted, instead of taking the activity down. */
    protected void startPlaybackGuarded() {
        try {
            startPlayback(forceSmb1, true);
        } catch (Exception e) {
            NexLog.survived("start playback", e);
            forceHidePortraitCover();
            if (!isFinishing() && !isDestroyed()) {
                showErrorDialog(getString(R.string.player_error_playback));
            }
        }
    }

    /** Show the black portrait cover while landscape is
     *  required but the window has not turned yet, so no frame
     *  of portrait layout is ever visible at start. */
    protected void showPortraitCoverIfNeeded() {
        if (portraitCover == null || castPortraitLatch || castMode != null) return;
        if (prefs == null || !"landscape".equals(videoOrientation())) return;
        if (landscapeFallbackApplied) return;
        if (getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE) return;
        coverHideDeadlineMs = 0;
        startCoverGeneration++;
        portraitCover.animate().cancel();
        portraitCover.setAlpha(1f);
        portraitCover.setVisibility(View.VISIBLE);
    }

    /** True while the cold-start cover is held through attach
     *  until Playing (patch 05, see maybeStartPlayback). */
    protected boolean startCoverHeld = false;
    protected int startCoverGeneration = 0;
    protected final Runnable startCoverSafety = new Runnable() {
        @Override public void run() {
            // Playing never arrived (slow SMB open, error path
            // that kept the cover): release the hold and let
            // the geometry-guarded lift (with its own 700 ms
            // bound) take the cover down.
            startCoverHeld = false;
            hidePortraitCover();
        }
    };

    /** Playing: the held start cover may lift. Two animation
     *  frames let the final layout/aspect land first, then a
     *  short fade instead of a hard cut. Not held (the common
     *  landscape/next-episode start): the plain geometry-
     *  guarded lift, exactly as before. */
    /** Refresh-rate matching (allocate resources for fluidity):
     *  pick the display mode whose refresh is the closest integer
     *  multiple of the video fps (25/50fps on 120Hz judders
     *  otherwise). Applied under the start cover / at Playing,
     *  only when fps is known and a better mode exists. */
    protected void matchRefreshRate() {
        try {
            if (player == null || player.getMedia() == null) return;
            if (refreshMatchedPlayer == player) return;
            refreshMatchedPlayer = player;
            org.videolan.libvlc.interfaces.IMedia media = player.getMedia();
            double fps = 0;
            for (int i = 0; i < media.getTrackCount(); i++) {
                org.videolan.libvlc.interfaces.IMedia.Track t = media.getTrack(i);
                if (t instanceof org.videolan.libvlc.interfaces.IMedia.VideoTrack) {
                    org.videolan.libvlc.interfaces.IMedia.VideoTrack vt =
                            (org.videolan.libvlc.interfaces.IMedia.VideoTrack) t;
                    if (vt.frameRateDen > 0 && vt.frameRateNum > 0)
                        fps = (double) vt.frameRateNum / vt.frameRateDen;
                    break;
                }
            }
            if (fps < 10 || fps > 120) return;
            android.view.Display display = getWindowManager().getDefaultDisplay();
            android.view.Display.Mode current = display.getMode();
            android.view.Display.Mode best = null;
            double bestErr = Double.MAX_VALUE;
            for (android.view.Display.Mode m : display.getSupportedModes()) {
                if (m.getPhysicalWidth() != current.getPhysicalWidth()
                        || m.getPhysicalHeight() != current.getPhysicalHeight())
                    continue;
                double ratio = m.getRefreshRate() / fps;
                double err = Math.abs(ratio - Math.round(ratio));
                if (err < bestErr) { bestErr = err; best = m; }
            }
            double curRatio = current.getRefreshRate() / fps;
            double curErr = Math.abs(curRatio - Math.round(curRatio));
            NexLog.note("refresh match fps=" + fps
                    + " current=" + current.getRefreshRate()
                    + "Hz err=" + curErr
                    + " best=" + (best == null ? -1
                            : best.getRefreshRate())
                    + "Hz err=" + bestErr);
            if (PlayerPlaybackGate.refreshModeAlreadyGood(curErr))
                return;
            if (best != null && best.getModeId() != current.getModeId()
                    && bestErr < 0.02) {
                android.view.WindowManager.LayoutParams lp =
                        getWindow().getAttributes();
                lp.preferredDisplayModeId = best.getModeId();
                getWindow().setAttributes(lp);
            }
        } catch (Exception ignored) {}
    }
    protected void liftStartCoverOnPlaying() {
        matchRefreshRate();
        if (!startCoverHeld || portraitCover == null
                || portraitCover.getVisibility() == View.GONE) {
            startCoverHeld = false;
            hidePortraitCover();
            return;
        }
        startCoverHeld = false;
        handler.removeCallbacks(startCoverSafety);
        final int generation = ++startCoverGeneration;
        portraitCover.postOnAnimation(new Runnable() {
            @Override public void run() {
                if (generation != startCoverGeneration) return;
                portraitCover.postOnAnimation(new Runnable() {
                    @Override public void run() {
                        if (generation != startCoverGeneration
                                || portraitCover.getVisibility()
                                        == View.GONE) return;
                        // No applyAspectMode here: it could resize
                        // the surface DURING the fade (visible
                        // freeze). Aspect applies at attach and
                        // on settled layout only.
                        portraitCover.animate().alpha(0f)
                                .setDuration(200)
                                .withEndAction(new Runnable() {
                                    @Override public void run() {
                                        if (generation
                                                != startCoverGeneration)
                                            return;
                                        portraitCover.setVisibility(
                                                View.GONE);
                                        portraitCover.setAlpha(1f);
                                    }
                                }).start();
                    }
                });
            }
        });
    }

    /** Hide the black portrait cover — only once the geometry
     *  has settled (PlayerPlaybackGate.coverCanHide). The
     *  configuration can report landscape a frame before the
     *  root resizes; lifting the cover then flashed the
     *  portrait-shaped layout for a millisecond at start.
     *  Retry briefly until the root is wider than tall, with a
     *  bound so a square/split-screen window can never leave
     *  the player stuck behind black. */
    protected long coverHideDeadlineMs = 0;
    protected void hidePortraitCover() {
        // Held through attach until Playing (patch 05): the
        // surface/layout event lifts must not expose the
        // post-attach churn. forceHidePortraitCover (error /
        // cast) and the 1.5 s safety still override.
        if (startCoverHeld) return;
        if (portraitCover == null
                || portraitCover.getVisibility() == View.GONE) return;
        if (isFinishing() || isDestroyed()) {
            portraitCover.setVisibility(View.GONE);
            return;
        }
        boolean landscapeRequired = prefs != null
                && "landscape".equals(videoOrientation());
        boolean configLandscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        int rootW = playerRoot != null ? playerRoot.getWidth() : 0;
        int rootH = playerRoot != null ? playerRoot.getHeight() : 0;
        long now = SystemClock.uptimeMillis();
        if (PlayerPlaybackGate.coverCanHide(
                castMode != null || castPortraitLatch,
                landscapeRequired, configLandscape,
                landscapeFallbackApplied, rootW, rootH)
                || (coverHideDeadlineMs > 0 && now >= coverHideDeadlineMs)) {
            coverHideDeadlineMs = 0;
            portraitCover.setVisibility(View.GONE);
            return;
        }
        if (coverHideDeadlineMs == 0) coverHideDeadlineMs = now + 700;
        handler.postDelayed(this::hidePortraitCover, 50);
    }

    /** Error dialog / cast controller must never sit behind
     *  the start cover, whatever the geometry. */
    protected void forceHidePortraitCover() {
        coverHideDeadlineMs = 0;
        startCoverHeld = false;
        startCoverGeneration++;
        handler.removeCallbacks(startCoverSafety);
        if (portraitCover != null) {
            portraitCover.animate().cancel();
            portraitCover.setAlpha(1f);
            portraitCover.setVisibility(View.GONE);
        }
    }

    /** Runtime landscape fallback. If the system IGNORES the
     *  landscape request (rotation lock, OEM quirk) and the
     *  window is still portrait, the player root is laid out
     *  with width/height swapped and rotated 90 degrees in-app
     *  so the video fills the screen landscape regardless.
     *
     *  Applied as ONE synchronous transform at final geometry:
     *  swapped layout size, pivot at the swapped centre,
     *  rotation, and the centring translation from
     *  PlayerPlaybackGate.fallbackTranslation. The old code
     *  posted the apply (so startPlayback attached the surface
     *  at portrait size first), pivoted at the portrait centre,
     *  swapped the size, then re-pivoted at the new centre in a
     *  second post — each pivot change after rotation shifts
     *  the rendered frame, and with no translation the frame
     *  sat (h-w)/2 right and up: a rotated picture in the
     *  corner over black padding.
     *
     *  Returns true when the fallback is in force (already, or
     *  just applied) or not needed; false when the root has no
     *  size yet and the apply was posted — the caller must not
     *  start playback until the posted apply re-enters
     *  maybeStartPlayback. A generation counter invalidates a
     *  posted apply if the fallback is cleared meanwhile (the
     *  system rotated after all, or the user toggled). */
    protected int landscapeFallbackGeneration = 0;
    protected boolean checkLandscapeFallback() {
        if (castMode != null || castPortraitLatch) return true;
        if (backgrounded || isFinishing() || isDestroyed()) return true;
        if (prefs == null || playerRoot == null) return true;
        if (landscapeFallbackApplied) return true;
        if (!"landscape".equals(videoOrientation())) return true;
        if (getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT) return true;
        int w = playerRoot.getWidth();
        int h = playerRoot.getHeight();
        if (w <= 0 || h <= 0) {
            final int generation = ++landscapeFallbackGeneration;
            playerRoot.post(new Runnable() {
                @Override public void run() {
                    if (generation != landscapeFallbackGeneration) return;
                    if (checkLandscapeFallback() && !playbackStarted) {
                        maybeStartPlayback();
                    }
                }
            });
            return false;
        }
        landscapeFallbackGeneration++;
        landscapeFallbackApplied = true;
        layoutForScreen();
        try {
            float[] t = PlayerPlaybackGate.fallbackTranslation(w, h);
            android.view.ViewGroup.LayoutParams lp = playerRoot.getLayoutParams();
            lp.width = h;
            lp.height = w;
            playerRoot.setLayoutParams(lp);
            playerRoot.setPivotX(h / 2f);
            playerRoot.setPivotY(w / 2f);
            playerRoot.setRotation(90);
            playerRoot.setTranslationX(t[0]);
            playerRoot.setTranslationY(t[1]);
        } catch (Exception ignored) {}
        return true;
    }

    /** Undo the in-app rotation fallback (called when the system finally
     *  reports landscape — the rotated root would otherwise double-rotate).
     *  Also invalidates any posted fallback apply and resets the
     *  translation/pivot the fallback set, so no offset survives. */
    protected void clearLandscapeFallback() {
        landscapeFallbackGeneration++;
        if (!landscapeFallbackApplied || playerRoot == null) return;
        landscapeFallbackApplied = false;
        try {
            playerRoot.setRotation(0);
            playerRoot.setTranslationX(0f);
            playerRoot.setTranslationY(0f);
            android.view.ViewGroup.LayoutParams lp = playerRoot.getLayoutParams();
            lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
            playerRoot.setLayoutParams(lp);
            // Pivot back to the (restored) centre once laid out;
            // with rotation 0 the pivot has no visual effect, so
            // this only keeps the next fallback honest.
            playerRoot.post(new Runnable() {
                @Override public void run() {
                    if (!landscapeFallbackApplied) {
                        playerRoot.setPivotX(playerRoot.getWidth() / 2f);
                        playerRoot.setPivotY(playerRoot.getHeight() / 2f);
                    }
                }
            });
        } catch (Exception ignored) {}
        layoutForScreen();
    }

    // ------------------------------------------------------------ v8 preferred tracks

    /** Auto-select the audio + subtitle tracks matching the preferred
     *  languages from Settings (default English), once per playback.
     *  Matches case-insensitively on the language name or code in the
     *  track name (e.g. "English", "[English]", "eng"). Falls back to
     *  the first track when nothing matches; "None/Off" disables the
     *  track. Runs on the first Playing event, before any resume seek.
     *  v4.0.2: a track the user picked for THIS file before wins over
     *  everything — the audio pick is what the old code was missing
     *  (it only ever had the global language default, so a manual
     *  audio pick was forgotten on reopen). v4.0.3: for audio the
     *  per-file pick wins over the per-FOLDER pick (same as
     *  subtitles), which wins over the global default — so an audio
     *  track picked in one episode carries forward to the next
     *  episodes in the same folder. For subtitles the
     *  per-file pick wins over the per-folder pick, which wins over
     *  the global default. A stored pick whose track is missing in
     *  this file falls through to the next level, exactly as before. */
}
