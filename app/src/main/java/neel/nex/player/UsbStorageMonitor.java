package neel.nex.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import java.io.File;
import java.util.concurrent.Executors;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * v2.0: USB / OTG storage detection, ported from the original VLC
 * Android source (vlc-android, commit b34e21f):
 *
 *  - application/vlc-android/src/org/videolan/vlc/ExternalMonitor.kt —
 *    a dynamically registered BroadcastReceiver for
 *    ACTION_MEDIA_MOUNTED / ACTION_MEDIA_UNMOUNTED / ACTION_MEDIA_EJECT
 *    (data scheme "file") plus UsbManager ACTION_USB_DEVICE_ATTACHED /
 *    ACTION_USB_DEVICE_DETACHED, registered in onStart and unregistered
 *    in onStop, with a scan of currently attached storages on start
 *    (checkNewStorages). A mount event carries a Uri whose path is the
 *    mount point and whose last segment is the volume UUID.
 *  - application/vlc-android/src/org/videolan/vlc/StoragesMonitor.kt —
 *    the same mount/unmount actions as a manifest receiver, for when
 *    the app is not running. NexPlayer does not need that half: the
 *    card only has to appear while the app is open, and onResume
 *    re-enumerates anyway.
 *  - application/vlc-android/src/org/videolan/vlc/gui/helpers/hf/
 *    OtgAccess.kt — for a USB device Android does NOT mount as
 *    storage, VLC asks the user to pick the drive root with
 *    ACTION_OPEN_DOCUMENT_TREE (SAF). NexPlayer's browser is
 *    file-path based and cannot browse a SAF tree, so that flow is
 *    NOT ported — the setup wizard only explains the case instead.
 *
 * VLC decides what counts through its medialibrary device list; the
 * equivalent here is Android's own StorageManager: a volume counts
 * when it is REMOVABLE, its state is MEDIA_MOUNTED, and its directory
 * exists and is readable. The internal storage is never removable,
 * so it can never appear as a USB card. A /storage scan is the
 * fallback for TVs where getStorageVolumes() is stingy (and for
 * API < 24, where StorageVolume does not exist).
 *
 * Everything here is local reads only — no network, no credentials.
 * The listener is always called on the main thread.
 */
public final class UsbStorageMonitor {

    /** One mounted removable volume. */
    public static final class UsbVolume {
        /** User-visible label ("SanDisk Ultra", "SD card", "USB storage"). */
        public final String label;
        /** Absolute mount path, e.g. /storage/1234-ABCD. */
        public final String path;
        /** StorageVolume UUID, "" when unknown. */
        public final String uuid;
        /** Root listable via File right now (all-files access).
         *  Detection never gates on this; it only decides whether
         *  tapping opens the browser or the access route. */
        public final boolean readable;

        public UsbVolume(String label, String path, String uuid) {
            this(label, path, uuid, isReadableDir(new File(path)));
        }

        public UsbVolume(String label, String path, String uuid,
                         boolean readable) {
            this.label = label;
            this.path = path;
            this.uuid = uuid == null ? "" : uuid;
            this.readable = readable;
        }
    }

    /** Called (main thread) whenever the set of mounted USB volumes may have changed. */
    public interface Listener {
        void onVolumesChanged(List<UsbVolume> volumes);
    }

    private UsbStorageMonitor() {}

    /** Currently mounted removable volumes, in a stable order. Never null.
     *  Generic across OEMs/Android versions: three independent sources,
     *  unioned — (1) StorageManager volumes (API 30+ directory/state;
     *  a volume counts when it is not the primary/emulated one and is
     *  mounted, even if an OEM reports isRemovable()=false for OTG or
     *  scoped storage denies reading the root itself), (2) app-specific
     *  external dirs (getExternalFilesDirs names every mounted volume
     *  even when /storage cannot be listed), (3) /storage scan. */
    public static List<UsbVolume> listVolumes(Context ctx) {
        Map<String, UsbVolume> out = new LinkedHashMap<>();
        // DD: per-source counts/state classes only (never paths),
        // logged on change so a silent rejection is diagnosable.
        int smSeen = 0, smKept = 0, extSeen = 0, extKept = 0;
        int scanSeen = 0, scanKept = 0;
        StringBuilder smStates = new StringBuilder();
        String primaryPath = null;
        try {
            primaryPath = new File(BottomNav.primaryStorageRoot(ctx))
                    .getCanonicalPath();
        } catch (Throwable ignored) {}
        // 1. StorageManager volumes — the authoritative list.
        // getDirectory()/getState() are API 30+ (calling them on
        // API 24-29 throws NoSuchMethodError, which catch(Exception)
        // misses); below 30 sources 2+3 are the enumeration.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                StorageManager sm = (StorageManager)
                        ctx.getSystemService(Context.STORAGE_SERVICE);
                if (sm != null) {
                    for (StorageVolume v : sm.getStorageVolumes()) {
                        if (v.isPrimary() || v.isEmulated()) continue;
                        smSeen++;
                        File dir = v.getDirectory();
                        if (dir == null) continue;
                        String state = v.getState();
                        if (state == null) {
                            state = Environment.getExternalStorageState(dir);
                        }
                        if (smStates.length() > 0) smStates.append(',');
                        smStates.append(state == null ? "null" : state);
                        if (!isMountedState(state)) continue;
                        // DD: trust StorageManager mounted + directory.
                        // No canRead()/isDirectory() gate: under scoped
                        // storage File stat on the root can fail while
                        // the volume is perfectly mounted (phone/Files
                        // sees it), which silently emptied detection.
                        // readable (tap route) still decides browser
                        // vs all-files access dialog on open.
                        if (isPrimaryPath(dir, primaryPath)) continue;
                        smKept++;
                        String label = v.getDescription(ctx);
                        if (label == null || label.isEmpty()) label = "USB storage";
                        out.put(dir.getAbsolutePath(), new UsbVolume(
                                label, dir.getAbsolutePath(), v.getUuid()));
                    }
                }
            } catch (Throwable ignored) {
                // Fall through to the other sources below.
            }
        }
        // 2. App-specific external dirs: one per mounted volume,
        //    .../Android/data/<pkg>/files — strip back to the root.
        try {
            File[] dirs = ctx.getExternalFilesDirs(null);
            if (dirs != null) {
                for (File d : dirs) {
                    if (d == null) continue;
                    extSeen++;
                    String root = volumeRootOf(d.getAbsolutePath());
                    if (root == null) continue;
                    File dir = new File(root);
                    if (isPrimaryPath(dir, primaryPath)) continue;
                    if (!isMountedState(
                            Environment.getExternalStorageState(d))) continue;
                    if (!out.containsKey(root)) {
                        extKept++;
                        out.put(root, new UsbVolume("USB storage", root, ""));
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 3. Fallback: scan /storage for mounted non-emulated volumes.
        try {
            File[] kids = new File("/storage").listFiles();
            if (kids != null) {
                for (File f : kids) {
                    scanSeen++;
                    String name = f.getName();
                    if (name.equals("emulated") || name.equals("self")) continue;
                    if (!f.isDirectory()) continue;
                    if (!isMountedState(
                            Environment.getExternalStorageState(f))) continue;
                    if (isPrimaryPath(f, primaryPath)) continue;
                    String path = f.getAbsolutePath();
                    if (!out.containsKey(path)) {
                        scanKept++;
                        out.put(path, new UsbVolume("USB storage", path, ""));
                    }
                }
            }
        } catch (Throwable ignored) {}
        logEnumeration(smSeen, smKept, smStates.toString(),
                extSeen, extKept, scanSeen, scanKept, out.size());
        return new ArrayList<>(out.values());
    }

    private static volatile String lastEnumLog = "";

    /** DD: counts + state classes only, never paths/labels/UUIDs;
     *  logged only when the signature changes (tick-safe). */
    private static void logEnumeration(int smSeen, int smKept,
            String smStates, int extSeen, int extKept,
            int scanSeen, int scanKept, int total) {
        try {
            String sig = "usb enum sm=" + smKept + "/" + smSeen
                    + " states=[" + smStates + "] ext=" + extKept
                    + "/" + extSeen + " scan=" + scanKept + "/"
                    + scanSeen + " total=" + total;
            if (!sig.equals(lastEnumLog)) {
                lastEnumLog = sig;
                NexLog.note(sig);
            }
        } catch (Throwable ignored) {}
    }

    static boolean isReadableDir(File dir) {
        try {
            return dir != null && dir.isDirectory() && dir.canRead()
                    && dir.list() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isMountedState(String state) {
        return Environment.MEDIA_MOUNTED.equals(state)
                || Environment.MEDIA_MOUNTED_READ_ONLY.equals(state);
    }

    private static boolean isPrimaryPath(File dir, String primaryPath) {
        if (primaryPath == null) return false;
        try {
            return dir.getCanonicalPath().equals(primaryPath);
        } catch (Throwable ignored) {
            return dir.getAbsolutePath().equals(primaryPath);
        }
    }

    /** "/storage/1234-ABCD/Android/data/pkg/files" -> "/storage/1234-ABCD";
     *  null when the path is not an app-specific external dir. Pure. */
    static String volumeRootOf(String appDirPath) {
        if (appDirPath == null) return null;
        String marker = "/Android/data/";
        int i = appDirPath.indexOf(marker);
        if (i <= 0) return null;
        return appDirPath.substring(0, i);
    }

    /** USB devices currently attached (any kind — storage or not), for
     *  the setup wizard's OTG step. Names only, never any identifiers. */
    public static List<String> attachedUsbDevices(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            UsbManager usb = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
            if (usb == null) return out;
            for (UsbDevice d : usb.getDeviceList().values()) {
                String name = d.getProductName();
                if (name == null || name.isEmpty()) name = d.getManufacturerName();
                if (name == null || name.isEmpty()) name = "Unknown USB device";
                out.add(name);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** CF: one registration's lifetime gate. Unregister flips it
     *  off FIRST, so delayed Handler re-enumerations, in-flight
     *  StorageVolume callbacks and already-posted listener calls
     *  from a dead screen are dropped instead of landing on a
     *  destroyed Activity (the once-only OTG-remove crash during
     *  a Remote->Regular mode-switch restart). Pure, for tests. */
    static final class Gate {
        private static final AtomicLong NEXT = new AtomicLong();
        final long generation = NEXT.incrementAndGet();
        private final AtomicBoolean active = new AtomicBoolean(true);
        boolean isActive() { return active.get(); }
        /** True only for the first close; later closes are no-ops. */
        boolean close() { return active.compareAndSet(true, false); }
    }

    private static final class Registration {
        final Gate gate = new Gate();
        final Object token = new Object();
        Handler main;
        ExecutorService executor;
        StorageManager.StorageVolumeCallback callback;
    }

    private static final Map<BroadcastReceiver, Registration>
            registrations = new java.util.WeakHashMap<>();

    /** Register the mount/unmount + USB attach/detach receiver —
     *  exactly VLC's ExternalMonitor filters: a storage filter for
     *  MEDIA_MOUNTED / UNMOUNTED / EJECT with the "file" scheme, and
     *  a separate OTG filter for attach/detach (no data scheme —
     *  those intents carry no data, so they must NOT share the
     *  file-scheme filter). The listener fires on the main thread
     *  with the freshly enumerated volumes. Returns the receiver;
     *  pass it to unregister(). */
    public static BroadcastReceiver register(Context ctx, final Listener listener) {
        final Context app = ctx.getApplicationContext();
        final Registration reg = new Registration();
        reg.main = new Handler(Looper.getMainLooper());
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                // DD eject: a mount/eject broadcast must never
                // crash the app, whatever state the volume is in.
                try { onReceiveInner(); }
                catch (Throwable t) {
                    NexLog.survived("usb receiver", t);
                }
            }
            private void onReceiveInner() {
                if (!reg.gate.isActive()) return;
                notifyListener(app, reg, listener);
                // Mounting lags USB attach by seconds on many OEMs:
                // re-enumerate a few times so the card activates
                // without leaving/re-entering the screen. CF: the
                // token lets unregister cancel every pending one.
                for (long delay : new long[]{1000L, 3000L, 6000L}) {
                    reg.main.postDelayed(new Runnable() {
                        @Override public void run() {
                            notifyListener(app, reg, listener);
                        }
                    }, reg.token, delay);
                }
            }
        };
        synchronized (registrations) { registrations.put(r, reg); }
        IntentFilter storageFilter = new IntentFilter(Intent.ACTION_MEDIA_MOUNTED);
        storageFilter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        storageFilter.addAction(Intent.ACTION_MEDIA_EJECT);
        storageFilter.addDataScheme("file");
        registerNotExported(app, r, storageFilter);
        IntentFilter otgFilter = new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        otgFilter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        registerNotExported(app, r, otgFilter);
        // Modern generic route (API 30+): volume state callbacks —
        // ACTION_MEDIA_* broadcasts are unreliable on newer Android.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                StorageManager sm = (StorageManager)
                        app.getSystemService(Context.STORAGE_SERVICE);
                if (sm != null) {
                    StorageManager.StorageVolumeCallback cb =
                            new StorageManager.StorageVolumeCallback() {
                        @Override public void onStateChanged(
                                StorageVolume volume) {
                            notifyListener(app, reg, listener);
                        }
                    };
                    reg.callback = cb;
                    reg.executor = Executors.newSingleThreadExecutor();
                    sm.registerStorageVolumeCallback(reg.executor, cb);
                }
            } catch (Throwable t) {
                NexLog.survived("usb volume callback register", t);
                if (reg.executor != null) reg.executor.shutdownNow();
                reg.executor = null;
                reg.callback = null;
            }
        }
        // DD: initial enumeration on register — a drive inserted
        // before this screen opened must show without waiting
        // for a mount broadcast that already happened.
        notifyListener(app, reg, listener);
        return r;
    }

    /** C10: explicit NOT_EXPORTED on API 33+. These are
     *  protected system broadcasts (other apps cannot
     *  spoof them, and system broadcasts still arrive);
     *  the flag is defence in depth for targetSdk bumps. */
    private static void registerNotExported(
            Context app, BroadcastReceiver r, IntentFilter f) {
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(r, f,
                    Context.RECEIVER_NOT_EXPORTED);
        } else {
            app.registerReceiver(r, f);
        }
    }

    private static void notifyListener(final Context app,
                                       final Registration reg,
                                       final Listener listener) {
        if (!reg.gate.isActive()) return;
        final List<UsbVolume> vols;
        try {
            vols = listVolumes(app);
        } catch (Throwable t) {
            // Enumeration itself must never take the app down
            // mid-unmount; the next event/tick re-enumerates.
            NexLog.survived("usb enumerate", t);
            return;
        }
        reg.main.post(new Runnable() {
            @Override public void run() {
                if (!reg.gate.isActive()) return;
                try {
                    listener.onVolumesChanged(vols);
                } catch (Throwable t) {
                    NexLog.survived("usb listener", t);
                }
            }
        });
    }

    public static void unregister(Context ctx, BroadcastReceiver r) {
        if (r == null) return;
        Context app = ctx.getApplicationContext();
        Registration reg;
        synchronized (registrations) { reg = registrations.remove(r); }
        if (reg != null) {
            // CF: close the gate and cancel pending delayed
            // re-enumerations before anything else, so nothing
            // can land on the screen that is going away.
            reg.gate.close();
            try { reg.main.removeCallbacksAndMessages(reg.token); }
            catch (Throwable ignored) {}
        }
        try { app.unregisterReceiver(r); } catch (Throwable ignored) {}
        if (reg != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                StorageManager sm = (StorageManager)
                        app.getSystemService(Context.STORAGE_SERVICE);
                if (reg.callback != null && sm != null) {
                    sm.unregisterStorageVolumeCallback(reg.callback);
                }
            } catch (Throwable ignored) {}
        }
        if (reg != null && reg.executor != null) {
            try { reg.executor.shutdownNow(); } catch (Throwable ignored) {}
        }
    }
}
