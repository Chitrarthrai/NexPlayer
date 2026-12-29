package neel.nex.player;

/** Pure Cast session state machine (docs/CAST_HARD_PLAN.md §7).
 *  Replaces the Google-era CastLoadGate: exactly one LOAD per
 *  cast action (a load while loading/buffering is dropped,
 *  never queued), controls gated by state, and a dedicated
 *  load token bumped ONLY on an accepted select/load/stop or
 *  a watchdog fire (invalidateLoad) so async completions from
 *  a superseded action are dropped as stale. ERROR never
 *  bumps it (7.5.2): a stray EncounteredError used to stale
 *  the in-flight load, its completion then dropped play(),
 *  and BUFFERING/PLAYING were illegal from ERROR, so the
 *  session wedged at Paused 0:00 until the load timeout.
 *  Transitions are main-thread confined by the engine; the
 *  token fields are volatile because the load thread reads
 *  the token as its stale check. Unit-tested row by row. */
final class CastStateMachine {
    enum State {
        IDLE, DISCOVERING, SELECTED, LOADING, BUFFERING,
        PLAYING, PAUSED, ENDED, STOPPING, ERROR, DEVICE_LOST
    }

    enum Event {
        START_DISCOVERY, DEVICE_SELECTED, LOAD, BUFFERING,
        PLAYING, PAUSED, END_REACHED, ERROR, DEVICE_LOST,
        STOP, STOPPED
    }

    private State state = State.IDLE;
    private volatile int loadToken;
    /** Token play() was issued for, -1 = not yet this load.
     *  Gates the pre-play EncounteredError rule and the
     *  BUFFERING/PLAYING recovery out of ERROR: both are
     *  only meaningful once this load actually reached
     *  play() on the player. */
    private volatile int playIssuedToken = -1;

    State state() { return state; }
    int loadToken() { return loadToken; }

    boolean isCurrentLoad(int token) {
        return token == loadToken;
    }

    /** Engine issued play() for this load (main thread). */
    void markPlayIssued(int token) {
        if (token == loadToken) playIssuedToken = token;
    }

    boolean playIssuedForCurrentLoad() {
        return playIssuedToken == loadToken;
    }

    /** Watchdog fire only: stale the in-flight load so its
     *  thread drops its completion instead of setMedia/play
     *  racing the watchdog's player release. ERROR itself
     *  must never do this (see class doc). */
    void invalidateLoad() {
        loadToken++;
        playIssuedToken = -1;
    }

    /** Contract/stage word: "device-lost", "selected", … */
    String stageName() {
        return state.name().toLowerCase(java.util.Locale.ROOT)
                .replace('_', '-');
    }

    /** Apply one event; false = dropped (illegal here). */
    boolean transition(Event event) {
        // Recovery out of ERROR is only for a load that
        // really reached play(): the receiver proving the
        // error was stray/transient. Without play issued
        // there is nothing to recover to.
        if (state == State.ERROR
                && (event == Event.BUFFERING
                        || event == Event.PLAYING)
                && !playIssuedForCurrentLoad()) return false;
        State next = next(state, event);
        if (next == null) return false;
        state = next;
        // Load invalidation is decoupled from ERROR: only
        // a new select/load/stop (or the watchdog's
        // invalidateLoad) stales the in-flight load. An
        // EncounteredError must not drop its play().
        if (event == Event.DEVICE_SELECTED
                || event == Event.LOAD
                || event == Event.STOP) {
            loadToken++;
            playIssuedToken = -1;
        }
        return true;
    }

    private static State next(State s, Event e) {
        switch (e) {
            case START_DISCOVERY:
                return s == State.IDLE ? State.DISCOVERING : null;
            case DEVICE_SELECTED:
                // (Re-)selecting is legal whenever no load is in
                // flight; mid-play it switches TV (live renderer switch).
                switch (s) {
                    case IDLE: case DISCOVERING: case SELECTED:
                    case PLAYING: case PAUSED: case ENDED:
                    case ERROR: case DEVICE_LOST:
                        return State.SELECTED;
                    default: return null;
                }
            case LOAD:
                // One load per action: loading/buffering drops.
                // Playing/paused may load a new file (same
                // player); error/ended reload = retry/replay.
                switch (s) {
                    case SELECTED: case PLAYING: case PAUSED:
                    case ENDED: case ERROR:
                        return State.LOADING;
                    default: return null;
                }
            case BUFFERING:
                // Resume can report buffering before playing.
                // ERROR recovers too, gated in transition()
                // on play issued for the current load token.
                return s == State.LOADING || s == State.PLAYING
                        || s == State.PAUSED || s == State.ERROR
                        ? State.BUFFERING : null;
            case PLAYING:
                switch (s) {
                    case LOADING: case BUFFERING: case PAUSED:
                    case ERROR:
                        return State.PLAYING;
                    default: return null;
                }
            case PAUSED:
                // Playing->buffering->paused is the device
                // sequence (5.4.7); loading->paused covers a
                // pause landing before first play.
                return s == State.PLAYING || s == State.BUFFERING
                        || s == State.LOADING
                        ? State.PAUSED : null;
            case END_REACHED:
                switch (s) {
                    case LOADING: case BUFFERING:
                    case PLAYING: case PAUSED:
                        return State.ENDED;
                    default: return null;
                }
            case ERROR:
                switch (s) {
                    case LOADING: case BUFFERING:
                    case PLAYING: case PAUSED: case SELECTED:
                        return State.ERROR;
                    default: return null;
                }
            case DEVICE_LOST:
                switch (s) {
                    case SELECTED: case LOADING: case BUFFERING:
                    case PLAYING: case PAUSED: case ENDED:
                    case ERROR:
                        return State.DEVICE_LOST;
                    default: return null;
                }
            case STOP:
                return s == State.IDLE || s == State.DISCOVERING
                        || s == State.STOPPING
                        ? null : State.STOPPING;
            case STOPPED:
                return s == State.STOPPING ? State.IDLE : null;
            default:
                return null;
        }
    }

    boolean canLoad() {
        return next(state, Event.LOAD) != null;
    }

    boolean canPlay() { return state == State.PAUSED; }

    boolean canPause() {
        return state == State.PLAYING || state == State.BUFFERING;
    }

    boolean canSeek() {
        // Buffering included (5.4.18): VLC seeks whenever
        // seekable; rejecting notification seeks during
        // buffering left the system seek bar lying.
        return state == State.PLAYING || state == State.PAUSED
                || state == State.BUFFERING;
    }

    boolean canVolume() {
        switch (state) {
            case SELECTED: case LOADING: case BUFFERING:
            case PLAYING: case PAUSED:
                return true;
            default:
                return false;
        }
    }

    boolean canStop() {
        return next(state, Event.STOP) != null;
    }

    /** True only once the receiver session is real: the player
     *  reported buffering/playing, and it stays true while
     *  paused — the TV session is still connected, only the
     *  media is paused (5.4.7 reported paused connected=false,
     *  wrong). Selecting a TV is NOT connected (§5, gap G3);
     *  ended/error/device-lost are not connected either. */
    boolean connected() {
        return state == State.BUFFERING || state == State.PLAYING
                || state == State.PAUSED;
    }

    /** Position/volume tick runs only in these states (§9). */
    boolean ticking() {
        return state == State.BUFFERING || state == State.PLAYING
                || state == State.PAUSED;
    }
}
