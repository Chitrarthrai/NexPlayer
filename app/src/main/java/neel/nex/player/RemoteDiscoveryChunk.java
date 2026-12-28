package neel.nex.player;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;

import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * TV Remote protocol logic (Android TV Remote v2), chunk 5 of 5:
 * finding TVs on the LAN. Android/Google TVs advertise the
 * remote service over mDNS as _androidtvremote2._tcp; nothing
 * needs installing on the TV. Resolves are queued one at a time
 * (Android's NSD resolve limit), results are deduped by host,
 * and only private-LAN IPv4 hosts are ever reported — the same
 * gate the connect path enforces. Callbacks run on the main
 * thread. start() when the remote page shows, stop() when it
 * leaves or the toggle goes off; nothing runs while stopped.
 *
 * Adapted from Pocket Remote (Ad-free-TV-remote) by Shivu,
 * https://github.com/xway98/Ad-free-TV-remote, upstream commit
 * 64c004ecfeca86fabc8f06015a94417c446a5ab7 — MIT License:
 *
 * Copyright (c) 2026 Shivu
 *
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or
 * sell copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following
 * conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 *
 * NexPlayer hardening vs the source: private-LAN filtering,
 * host dedupe with name updates, lost-service reporting, and a
 * generation guard so callbacks queued before stop() can never
 * report into a stopped (or restarted) discovery.
 *
 * VAPT M4/L7: resolve queue and found maps are capped at
 * MAX_TVS, service names are sanitised before they reach any
 * UI or store, and found callbacks are debounced (250 ms,
 * latest per host) so an mDNS flood cannot rebuild the list
 * per arrival. Lost callbacks stay immediate and cancel any
 * pending found for that host.
 *
 * Threading: start()/stop() are main-thread calls (the page
 * lifecycle); every Callback method also runs on the main
 * thread.
 */
final class RemoteDiscoveryChunk {

    interface Callback {
        /** A TV was found (or its name changed). Host is a
         *  private-LAN IPv4 literal, safe to pair/connect. */
        void onTvFound(String name, String host);

        /** A previously reported TV disappeared. */
        void onTvLost(String name, String host);

        /** Discovery itself failed to start (NsdManager error). */
        default void onDiscoveryFailed(int errorCode) {}
    }

    private static final String SERVICE_TYPE = "_androidtvremote2._tcp.";
    static final int MAX_TVS = RemoteStoreChunk.MAX_TVS;
    private static final long FOUND_DEBOUNCE_MS = 250L;

    private final NsdManager nsd;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Deque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private final Map<String, String> nameByHost = new HashMap<>();
    private final Map<String, String> hostByService = new HashMap<>();

    private NsdManager.DiscoveryListener listener;
    private Callback callback;
    private boolean resolving;
    private int generation; // bumped on every start/stop
    // Debounced found reports, latest name per host (main only).
    private final Map<String, String> pendingFound = new HashMap<>();
    private boolean foundFlushQueued;
    private Runnable foundFlush;

    RemoteDiscoveryChunk(Context ctx) {
        if (ctx == null) throw new IllegalArgumentException("context required");
        nsd = (NsdManager) ctx.getApplicationContext()
                .getSystemService(Context.NSD_SERVICE);
    }

    /**
     * Starts browsing. Idempotent while running.
     * @return false if NSD is unavailable on this device.
     */
    boolean start(Callback cb) {
        if (cb == null) throw new IllegalArgumentException("callback required");
        if (nsd == null) return false;
        if (listener != null) {
            if (cb != callback) {
                callback = cb;
                // A fresh page instance gets everything already
                // found, not just future arrivals.
                for (Map.Entry<String, String> e
                        : new HashMap<>(nameByHost).entrySet()) {
                    cb.onTvFound(e.getValue(), e.getKey());
                }
            }
            return true;
        }
        callback = cb;
        final int gen = ++generation;
        listener = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String type, final int error) {
                main.post(new Runnable() {
                    @Override public void run() {
                        if (gen != generation) return;
                        generation++; // queued resolves are stale now
                        listener = null;
                        resolveQueue.clear();
                        cancelFoundFlush();
                        resolving = false;
                        Callback c = callback;
                        callback = null;
                        if (c != null) c.onDiscoveryFailed(error);
                    }
                });
            }

            @Override public void onStopDiscoveryFailed(String type, int error) {}
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onDiscoveryStopped(String type) {}

            @Override public void onServiceFound(final NsdServiceInfo info) {
                main.post(new Runnable() {
                    @Override public void run() {
                        if (gen != generation) return;
                        // Dedupe the queue: one pending resolve
                        // per service name is enough.
                        for (NsdServiceInfo queued : resolveQueue) {
                            if (sameService(queued, info)) return;
                        }
                        // Flood bound: known hosts may refresh,
                        // brand-new services beyond the cap wait
                        // for a slot instead of growing the queue.
                        if (resolveQueue.size() >= MAX_TVS) return;
                        resolveQueue.add(info);
                        resolveNext(gen);
                    }
                });
            }

            @Override public void onServiceLost(final NsdServiceInfo info) {
                main.post(new Runnable() {
                    @Override public void run() {
                        if (gen != generation) return;
                        // A still-queued resolve must not report
                        // this TV as found after it was lost.
                        resolveQueue.removeIf(new java.util.function.Predicate<NsdServiceInfo>() {
                            @Override public boolean test(NsdServiceInfo queued) {
                                return sameService(queued, info);
                            }
                        });
                        String host = hostByService.remove(info.getServiceName());
                        if (host == null) return;
                        pendingFound.remove(host);
                        // Another service still maps to this host:
                        // the TV itself is not lost.
                        if (hostByService.containsValue(host)) return;
                        String name = nameByHost.remove(host);
                        Callback c = callback;
                        if (c != null && name != null) c.onTvLost(name, host);
                    }
                });
            }
        };
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            return true;
        } catch (RuntimeException e) {
            listener = null;
            callback = null;
            return false;
        }
    }

    /** Stops browsing and forgets everything found. Safe to call
     *  when already stopped. */
    void stop() {
        generation++;
        callback = null;
        resolveQueue.clear();
        cancelFoundFlush();
        nameByHost.clear();
        hostByService.clear();
        resolving = false;
        if (nsd != null && listener != null) {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (RuntimeException ignored) {
            }
        }
        listener = null;
    }

    boolean isRunning() {
        return listener != null;
    }

    /** One resolve at a time; the rest wait in the queue. */
    private void resolveNext(final int gen) {
        if (resolving || resolveQueue.isEmpty() || nsd == null) return;
        resolving = true;
        NsdServiceInfo info = resolveQueue.poll();
        try {
            nsd.resolveService(info, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo i, int error) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (gen != generation) return;
                            resolving = false;
                            resolveNext(gen);
                        }
                    });
                }

                @Override
                public void onServiceResolved(final NsdServiceInfo i) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (gen != generation) return;
                            resolving = false;
                            report(i);
                            resolveNext(gen);
                        }
                    });
                }
            });
        } catch (RuntimeException e) {
            resolving = false;
        }
    }

    private void report(NsdServiceInfo info) {
        InetAddress address = info.getHost();
        if (address == null) return;
        String host = address.getHostAddress();
        // Private-LAN only: a TV resolving to a public or IPv6
        // address is not reported (manual private IP still works
        // through the same gate at connect time). The gate is
        // LanMedia.isPrivateV4 and nothing else.
        if (!RemoteIdentityChunk.isPrivateHost(host)) return;
        String service = info.getServiceName();
        // mDNS names are attacker-controlled text: sanitise and
        // cap before UI/store/candidate matching (VAPT L7).
        String name = RemoteStoreChunk.sanitizeName(service);
        if (name.isEmpty()) name = host;
        Callback c = callback;
        boolean knownHost = nameByHost.containsKey(host);
        if (!knownHost && nameByHost.size() >= MAX_TVS) return;
        if (service != null) {
            if (!hostByService.containsKey(service)
                    && hostByService.size() >= MAX_TVS) {
                return;
            }
            String previousHost = hostByService.put(service, host);
            if (previousHost != null && !previousHost.equals(host)
                    && !hostByService.containsValue(previousHost)) {
                // Same TV, new address: retire the old host row
                // instead of leaving a ghost duplicate.
                pendingFound.remove(previousHost);
                String oldName = nameByHost.remove(previousHost);
                if (c != null && oldName != null) {
                    c.onTvLost(oldName, previousHost);
                }
            }
        }
        String previous = nameByHost.put(host, name);
        if (c != null && !name.equals(previous)) queueFound(name, host);
    }

    /** Debounced found delivery: a burst of arrivals (or a
     *  flood of name changes) becomes one callback batch. */
    private void cancelFoundFlush() {
        if (foundFlush != null) main.removeCallbacks(foundFlush);
        foundFlush = null;
        foundFlushQueued = false;
        pendingFound.clear();
    }

    private void queueFound(String name, String host) {
        pendingFound.put(host, name);
        if (foundFlushQueued) return;
        foundFlushQueued = true;
        final int gen = generation;
        foundFlush = new Runnable() {
            @Override public void run() {
                foundFlushQueued = false;
                foundFlush = null;
                if (gen != generation) {
                    // Stale flush from before a stop: drop only
                    // its own batch, never a restarted
                    // discovery's pending reports.
                    return;
                }
                Callback c = callback;
                Map<String, String> batch =
                        new HashMap<>(pendingFound);
                pendingFound.clear();
                if (c == null) return;
                for (Map.Entry<String, String> e : batch.entrySet()) {
                    // Only report hosts still known at flush time.
                    if (e.getValue().equals(nameByHost.get(e.getKey()))) {
                        c.onTvFound(e.getValue(), e.getKey());
                    }
                }
            }
        };
        main.postDelayed(foundFlush, FOUND_DEBOUNCE_MS);
    }

    private static boolean sameService(NsdServiceInfo a, NsdServiceInfo b) {
        String an = a == null ? null : a.getServiceName();
        String bn = b == null ? null : b.getServiceName();
        return an != null && an.equals(bn);
    }
}
