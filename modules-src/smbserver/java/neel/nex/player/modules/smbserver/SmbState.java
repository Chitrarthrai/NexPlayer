package neel.nex.player.modules.smbserver;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Live server state shared across connections: sessions, trees,
 *  open handles and byte-range locks. Ids are server-assigned;
 *  handles are bound to (session, tree) so one client can never
 *  use another client's handle id. */
final class SmbState {
    /** Diagnostic for the module UI: the most recent notable
     *  client event (negotiate / auth / tree connect / srvsvc
     *  share enumeration / refusal), human-readable, never
     *  containing credentials. Process-wide static so the UI can
     *  read it without holding the live server instance:
     *  {@code SmbState.lastEvent} + {@code SmbState.lastEventMillis}
     *  (also {@code SmbServerModule.lastClientEvent()}). */
    static volatile String lastEvent = "";
    static volatile long lastEventMillis;

    static void noteEvent(String event) {
        if (event == null || event.isEmpty()) return;
        lastEvent = event;
        lastEventMillis = System.currentTimeMillis();
    }

    // D8 caps: a LAN client must not grow server state
    // without bound (sessions/trees/handles/locks/scan).
    static final int MAX_SESSIONS_GLOBAL = 64;
    static final int MAX_SESSIONS_PER_CONNECTION = 16;
    static final int MAX_TREES_PER_SESSION = 64;
    static final int MAX_TREES_GLOBAL = 256;
    static final int MAX_HANDLES_PER_SESSION = 256;
    static final int MAX_HANDLES_GLOBAL = 1024;
    static final int MAX_LOCKS_PER_HANDLE = 256;
    static final int MAX_LOCKS_GLOBAL = 1024;
    static final int MAX_COMPOUND_SEGMENTS = 64;
    static final int MAX_SCAN_ENTRIES = 100_000;
    private final Object allocLock = new Object();

    final SmbConfig config;
    final AuthLimiter limiter = new AuthLimiter();
    final long startMillis = System.currentTimeMillis();
    final Map<Long, Session> sessions = new ConcurrentHashMap<>();
    final Map<Integer, Tree> trees = new ConcurrentHashMap<>();
    final Map<Long, Handle> handles = new ConcurrentHashMap<>();
    final List<LockRange> locks = new ArrayList<>();
    private final AtomicLong nextSession = new AtomicLong(
            0x1000 + (System.nanoTime() & 0xFFFF));
    private final AtomicLong nextTree = new AtomicLong(1);
    private final AtomicLong nextHandle = new AtomicLong(1);

    SmbState(SmbConfig config) { this.config = config; }

    static final class Session {
        final long id;
        String user = "";
        boolean guest;
        boolean authenticated;
        byte[] signingKey; // null for guest
        Object owner; // connection that created it (D8 cap)
        // Pending NTLM handshake
        byte[] challenge, type1, type2;
        Session(long id) { this.id = id; }
    }

    static final class Tree {
        final int id;
        final long sessionId;
        final boolean ipc;
        Tree(int id, long sessionId, boolean ipc) {
            this.id = id; this.sessionId = sessionId; this.ipc = ipc;
        }
    }

    static final class Handle {
        final long id;
        final long sessionId;
        final int treeId;
        File file;
        String relPath; // normalized, '/' separated, "" = root
        boolean directory;
        boolean pipe;
        int grantedAccess;
        boolean deleteOnClose;
        long position;
        RandomAccessFile raf;
        // QUERY_DIRECTORY scan state
        List<File> scanEntries;
        String scanPattern;
        int scanIndex;
        // srvsvc named-pipe RPC state (RpcSrvsvc), per handle so
        // concurrent enumeration clients never share a context.
        byte[] rpcIn;              // partial PDU reassembly
        byte[] rpcStub;            // fragmented request stub
        int rpcStubCallId, rpcStubContextId, rpcStubOpnum;
        boolean rpcStubActive;
        java.util.Set<Integer> rpcContexts; // accepted p_cont_ids
        int rpcMaxFrag = 4280;     // client max_recv_frag
        byte[] pipeOut;            // queued response bytes
        int pipeOutPos;            // drain offset into pipeOut
        Handle(long id, long sessionId, int treeId) {
            this.id = id; this.sessionId = sessionId; this.treeId = treeId;
        }
    }

    static final class LockRange {
        long handleId;
        String pathKey;
        long offset, length;
        boolean exclusive;
    }

    /** Null at cap (D8). Dead sessions of this owner are
     *  pruned by dropSession on logoff/disconnect paths. */
    Session newSession(Object owner) {
        synchronized (allocLock) {
            if (sessions.size() >= MAX_SESSIONS_GLOBAL) {
                return null;
            }
            if (owner != null) {
                int mine = 0;
                for (Session s : sessions.values()) {
                    if (s.owner == owner) mine++;
                }
                if (mine >= MAX_SESSIONS_PER_CONNECTION) {
                    return null;
                }
            }
            Session s = new Session(nextSession.incrementAndGet());
            s.owner = owner;
            sessions.put(s.id, s);
            return s;
        }
    }

    Session newSession() { return newSession(null); }

    boolean canAllocateHandle(long sessionId) {
        synchronized (allocLock) {
            return handles.size() < MAX_HANDLES_GLOBAL
                    && countHandles(sessionId)
                            < MAX_HANDLES_PER_SESSION;
        }
    }

    private int countHandles(long sessionId) {
        int n = 0;
        for (Handle h : handles.values()) {
            if (h.sessionId == sessionId) n++;
        }
        return n;
    }

    Tree newTree(long sessionId, boolean ipc) {
        synchronized (allocLock) {
            if (trees.size() >= MAX_TREES_GLOBAL) return null;
            int mine = 0;
            for (Tree t : trees.values()) {
                if (t.sessionId == sessionId) mine++;
            }
            if (mine >= MAX_TREES_PER_SESSION) return null;
            Tree t = new Tree((int) nextTree.incrementAndGet(),
                    sessionId, ipc);
            trees.put(t.id, t);
            return t;
        }
    }

    Handle newHandle(long sessionId, int treeId) {
        synchronized (allocLock) {
            if (!canAllocateHandle(sessionId)) return null;
            Handle h = new Handle(nextHandle.incrementAndGet(),
                    sessionId, treeId);
            handles.put(h.id, h);
            return h;
        }
    }

    /** Compound split with NextCommand validation (D8):
     *  8-aligned, at least a header, inside the packet, at
     *  most MAX_COMPOUND_SEGMENTS. Invalid = empty (drop
     *  the packet, never partially process). Pure. */
    static java.util.List<byte[]> splitCompound(byte[] packet) {
        java.util.List<byte[]> out = new ArrayList<>();
        int pos = 0;
        while (pos + Smb2.HEADER <= packet.length) {
            if (out.size() >= MAX_COMPOUND_SEGMENTS) {
                return new ArrayList<>();
            }
            if (!isSmb2(packet, pos)) {
                return out.isEmpty() ? out : new ArrayList<>();
            }
            int next = Smb2.u32(packet, pos + 20);
            if (next == 0) {
                out.add(java.util.Arrays.copyOfRange(
                        packet, pos, packet.length));
                return out;
            }
            if (next < Smb2.HEADER || (next & 7) != 0
                    || pos + next > packet.length) {
                return new ArrayList<>();
            }
            out.add(java.util.Arrays.copyOfRange(
                    packet, pos, pos + next));
            pos += next;
        }
        return out;
    }

    private static boolean isSmb2(byte[] b, int o) {
        return o + 4 <= b.length && (b[o] & 0xFF) == 0xFE
                && b[o + 1] == 'S' && b[o + 2] == 'M'
                && b[o + 3] == 'B';
    }

    void closeHandle(Handle h) {
        if (h == null) return;
        handles.remove(h.id);
        synchronized (locks) {
            locks.removeIf(l -> l.handleId == h.id);
        }
        if (h.raf != null) {
            try { h.raf.close(); } catch (Exception ignored) {}
            h.raf = null;
        }
        if (h.deleteOnClose && !config.readOnly && h.file != null) {
            // Delete-on-close: files directly, directories only
            // when empty (File.delete semantics give exactly that).
            try { h.file.delete(); } catch (Exception ignored) {}
        }
    }

    void dropTree(int treeId) {
        trees.remove(treeId);
        List<Handle> mine = new ArrayList<>();
        for (Handle h : handles.values())
            if (h.treeId == treeId) mine.add(h);
        for (Handle h : mine) closeHandle(h);
    }

    void dropSession(long sessionId) {
        sessions.remove(sessionId);
        List<Integer> mine = new ArrayList<>();
        for (Tree t : trees.values())
            if (t.sessionId == sessionId) mine.add(t.id);
        for (int id : mine) dropTree(id);
    }

    void closeAll() {
        for (Handle h : new ArrayList<>(handles.values())) closeHandle(h);
        trees.clear();
        sessions.clear();
        synchronized (locks) { locks.clear(); }
    }
}
