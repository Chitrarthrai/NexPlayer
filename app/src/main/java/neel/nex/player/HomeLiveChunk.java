package neel.nex.player;

import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.text.format.Formatter;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** AY: live Home cards — real state/info, refreshed while Home
 *  is visible (2.5 s tick + USB mount receiver): internal free
 *  space, saved-server count, and
 *  the long USB OTG card (connected state icon + live dot,
 *  StatFs total/free, animated filled bar). Icons are designed
 *  state vectors; the live dots pulse (AnimatedVectorDrawable),
 *  restarted on each tick, stopped when Home pauses. */
abstract class HomeLiveChunk extends HomeStateChunk {
    private final Handler liveHandler = new Handler(Looper.getMainLooper());
    private boolean liveRunning = false;
    private final Runnable liveTick = new Runnable() {
        @Override public void run() {
            if (!liveRunning) return;
            refreshLiveCards();
            liveHandler.postDelayed(this, 2500L);
        }
    };

    protected void startLiveCards() {
        if (liveRunning) return;
        liveRunning = true;
        liveHandler.removeCallbacks(liveTick);
        liveHandler.post(liveTick);
    }

    protected void stopLiveCards() {
        liveRunning = false;
        liveHandler.removeCallbacks(liveTick);
        stopIconAnim(R.id.btnNetworkStream);
        View usb = findViewById(R.id.btnUsb);
        if (usb != null) {
            ImageView icon = usb.findViewById(R.id.usbIcon);
            if (icon != null && icon.getDrawable() instanceof Animatable) {
                ((Animatable) icon.getDrawable()).stop();
            }
        }
    }

    /** Refresh every live card's state/info from real sources. */
    protected void refreshLiveCards() {
        try { refreshLiveCardsInner(); }
        catch (Throwable ignored) {
            // BA: OTG removal / vanishing volume races must
            // never crash Home; next tick re-renders.
        }
    }

    private void refreshLiveCardsInner() {
        // Internal memory: real free/total of primary storage.
        try {
            long[] s = storageOf(BottomNav.primaryStorageRoot(this));
            if (s != null) {
                setTileSub(R.id.btnInternal, getString(
                        R.string.home_internal_free,
                        Formatter.formatFileSize(this, s[1]),
                        Formatter.formatFileSize(this, s[0])));
            }
        } catch (Exception ignored) {}
        // Local Network + Add server: saved-server count.
        try {
            int n = prefs == null ? 0 : prefs.savedServers().size();
            setTileSub(R.id.btnLocal, n > 0
                    ? getString(R.string.home_servers_saved, n)
                    : getString(R.string.browse_local_sub_short));
            setTileSub(R.id.btnAddServer, n > 0
                    ? getString(R.string.home_servers_saved, n)
                    : getString(R.string.home_no_servers_saved));
        } catch (Exception ignored) {}
        // BA: Network Stream is manual paste only. Never read
        // clipboard here (auto-paste/link-ready removed); the
        // 8.0.0 streaming path stays untouched.
        setTileSub(R.id.btnNetworkStream,
                getString(R.string.network_stream_sub));
        // USB OTG long card: re-enumerate + StatFs every tick.
        refreshUsbCard(UsbStorageMonitor.listVolumes(this));
    }

    private void setTileSub(int tileId, String sub) {
        View t = findViewById(tileId);
        if (t == null) return;
        TextView tv = t.findViewById(R.id.tileSub);
        if (tv != null && sub != null
                && !sub.equals(tv.getText().toString())) {
            tv.setText(sub);
        }
    }

    private void startTileIconAnim(int tileId) {
        View t = findViewById(tileId);
        if (t == null) return;
        ImageView icon = t.findViewById(R.id.tileIcon);
        if (icon != null && icon.getDrawable() instanceof Animatable) {
            Animatable a = (Animatable) icon.getDrawable();
            if (!a.isRunning()) a.start();
        }
    }

    private void stopIconAnim(int tileId) {
        View t = findViewById(tileId);
        if (t == null) return;
        ImageView icon = t.findViewById(R.id.tileIcon);
        if (icon != null && icon.getDrawable() instanceof Animatable) {
            ((Animatable) icon.getDrawable()).stop();
        }
    }

    /** {totalBytes, freeBytes} via StatFs, or null. Pure-ish. */
    static long[] storageOf(String path) {
        if (path == null || path.isEmpty()) return null;
        try {
            StatFs fs = new StatFs(path);
            long total = fs.getTotalBytes();
            long free = fs.getAvailableBytes();
            if (total <= 0) return null;
            if (free < 0) free = 0;
            if (free > total) free = total;
            return new long[]{total, free};
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Used fraction 0..1000 for the bar. Pure. */
    static int usedPermille(long total, long free) {
        if (total <= 0) return 0;
        long used = total - Math.max(0, Math.min(total, free));
        return (int) Math.round(used * 1000.0 / total);
    }

    /** Long USB OTG card: connected state, live dot, real
     *  total/free (aggregated across drives) and filled bar,
     *  animated to the new value on every refresh. */
    protected void refreshUsbCard(
            List<UsbStorageMonitor.UsbVolume> volumes) {
        try {
            refreshUsbCardInner(volumes);
        } catch (Throwable ignored) {
            // BA: OTG removal races (volume vanishing mid-refresh,
            // animated drawable/bar teardown) must never crash
            // Home. Next tick/receiver event re-renders cleanly.
        }
    }

    private void refreshUsbCardInner(
            List<UsbStorageMonitor.UsbVolume> volumes) {
        usbVolumes = volumes == null
                ? new ArrayList<UsbStorageMonitor.UsbVolume>()
                : volumes;
        View card = findViewById(R.id.btnUsb);
        if (card == null) return;
        boolean any = !usbVolumes.isEmpty();
        // DD: honest attached-but-unmounted state — phone sees a
        // USB device but Android mounted no volume, so the card
        // must not claim "not connected".
        boolean attachedUnmounted = !any
                && !UsbStorageMonitor.attachedUsbDevices(this).isEmpty();
        card.setAlpha(any ? 1f : attachedUnmounted ? 0.85f : 0.65f);
        card.setEnabled(any);
        ImageView icon = card.findViewById(R.id.usbIcon);
        View dot = card.findViewById(R.id.usbLiveDot);
        TextView state = card.findViewById(R.id.usbState);
        TextView sub = card.findViewById(R.id.usbSub);
        TextView used = card.findViewById(R.id.usbUsed);
        TextView freeTv = card.findViewById(R.id.usbFree);
        ProgressBar bar = card.findViewById(R.id.usbStorageBar);
        if (icon != null) {
            int want = any ? R.drawable.ic_usb_connected_live
                    : R.drawable.ic_usb;
            Drawable cur = icon.getDrawable();
            Object tag = icon.getTag();
            if (!(tag instanceof Integer)
                    || ((Integer) tag).intValue() != want) {
                if (cur instanceof Animatable) {
                    ((Animatable) cur).stop();
                }
                icon.setImageResource(want);
                icon.setTag(want);
                cur = icon.getDrawable();
            }
            // AZ: never a null-or-color ternary filter —
            // the ternary types as Integer and unboxes null
            // when a drive connects (OTG insert crash).
            if (any) icon.clearColorFilter();
            else icon.setColorFilter(
                    Themes.color(this, R.attr.nexText2));
            if (any && cur instanceof Animatable
                    && !((Animatable) cur).isRunning()) {
                ((Animatable) cur).start();
            }
        }
        if (dot != null) {
            if (!any) dot.animate().cancel();
            dot.setVisibility(any ? View.VISIBLE : View.GONE);
            if (any) pulseDot(dot);
        }
        if (!any) {
            if (state != null) {
                state.setText(attachedUnmounted
                        ? R.string.home_usb_attached_unmounted
                        : R.string.home_usb_none);
                state.setTextColor(Themes.color(this, R.attr.nexText2));
            }
            if (sub != null) sub.setText(attachedUnmounted
                    ? R.string.home_usb_attached_unmounted_hint
                    : R.string.home_usb_connect_hint);
            if (used != null) used.setText("");
            if (freeTv != null) freeTv.setText("");
            if (bar != null) animateBar(bar, 0);
            card.setContentDescription(getString(R.string.home_usb_otg)
                    + ", " + getString(attachedUnmounted
                            ? R.string.home_usb_attached_unmounted
                            : R.string.home_usb_none));
            return;
        }
        long total = 0, free = 0;
        boolean sized = false;
        for (UsbStorageMonitor.UsbVolume v : usbVolumes) {
            if (v == null) continue;
            long[] s = storageOf(v.path);
            if (s != null) {
                total += s[0];
                free += s[1];
                sized = true;
            }
        }
        String label = usbVolumes.size() == 1
                ? (usbVolumes.get(0).label == null
                        ? getString(R.string.home_usb_otg)
                        : usbVolumes.get(0).label)
                : getString(R.string.home_drives_connected,
                        usbVolumes.size());
        if (state != null) {
            state.setText(R.string.home_usb_connected);
            state.setTextColor(0xFF22C55E);
        }
        if (sub != null) sub.setText(label);
        if (sized) {
            if (used != null) used.setText(getString(
                    R.string.home_usb_used,
                    Formatter.formatFileSize(this, total - free),
                    Formatter.formatFileSize(this, total)));
            if (freeTv != null) freeTv.setText(getString(
                    R.string.home_usb_free,
                    Formatter.formatFileSize(this, free)));
            if (bar != null) animateBar(bar, usedPermille(total, free));
            card.setContentDescription(String.format(Locale.US,
                    "%s, %s, %s", getString(R.string.home_usb_otg),
                    label, used == null ? "" : used.getText()));
        } else {
            if (used != null) used.setText(R.string.home_usb_size_unknown);
            if (freeTv != null) freeTv.setText("");
            if (bar != null) animateBar(bar, 0);
            card.setContentDescription(getString(R.string.home_usb_otg)
                    + ", " + label);
        }
    }

    private void pulseDot(View dot) {
        dot.animate().cancel();
        dot.setScaleX(0.75f);
        dot.setScaleY(0.75f);
        dot.setAlpha(0.55f);
        dot.animate().scaleX(1.15f).scaleY(1.15f).alpha(1f)
                .setDuration(900L)
                .withEndAction(() -> {
                    try {
                        if (dot.isAttachedToWindow()) dot.animate()
                                .scaleX(1f).scaleY(1f)
                                .setDuration(300L).start();
                    } catch (Throwable ignored) {}
                })
                .start();
    }

    private void animateBar(ProgressBar bar, int target) {
        Object prev = bar.getTag();
        if (prev instanceof android.animation.ObjectAnimator) {
            ((android.animation.ObjectAnimator) prev).cancel();
        }
        int from = bar.getProgress();
        if (from == target) {
            bar.setTag(null);
            return;
        }
        android.animation.ObjectAnimator anim =
                android.animation.ObjectAnimator.ofInt(
                        bar, "progress", from, target);
        anim.setDuration(600L);
        anim.setInterpolator(
                new android.view.animation.DecelerateInterpolator());
        bar.setTag(anim);
        anim.start();
    }
}
