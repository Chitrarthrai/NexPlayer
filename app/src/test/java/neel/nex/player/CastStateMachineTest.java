package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import neel.nex.player.CastStateMachine.Event;
import neel.nex.player.CastStateMachine.State;

/** §7 state machine: every transition row, dropped rows,
 *  load-token stale-drop basis, control gating matrix. */
public class CastStateMachineTest {
    private CastStateMachine selected() {
        CastStateMachine m = new CastStateMachine();
        assertTrue(m.transition(Event.START_DISCOVERY));
        assertTrue(m.transition(Event.DEVICE_SELECTED));
        return m;
    }

    private CastStateMachine playing() {
        CastStateMachine m = selected();
        assertTrue(m.transition(Event.LOAD));
        assertTrue(m.transition(Event.BUFFERING));
        assertTrue(m.transition(Event.PLAYING));
        return m;
    }

    @Test public void happyPathAndConnectedOnlyWhenReal() {
        CastStateMachine m = new CastStateMachine();
        assertEquals(State.IDLE, m.state());
        assertFalse(m.connected());
        assertTrue(m.transition(Event.START_DISCOVERY));
        assertEquals("discovering", m.stageName());
        assertTrue(m.transition(Event.DEVICE_SELECTED));
        assertEquals(State.SELECTED, m.state());
        // Selected is NOT connected (gap G3).
        assertFalse(m.connected());
        assertTrue(m.transition(Event.LOAD));
        assertFalse(m.connected());
        assertTrue(m.transition(Event.BUFFERING));
        assertTrue(m.connected());
        assertTrue(m.transition(Event.PLAYING));
        assertTrue(m.connected());
        assertTrue(m.transition(Event.PAUSED));
        // Paused is still connected (5.4.7 said false, wrong).
        assertTrue(m.connected());
        assertTrue(m.transition(Event.PLAYING));
        assertTrue(m.transition(Event.END_REACHED));
        assertEquals(State.ENDED, m.state());
        assertTrue(m.transition(Event.STOP));
        assertTrue(m.transition(Event.STOPPED));
        assertEquals(State.IDLE, m.state());
    }

    @Test public void loadWhileLoadingOrBufferingDropped() {
        CastStateMachine m = selected();
        assertTrue(m.transition(Event.LOAD));
        assertFalse(m.canLoad());
        assertFalse(m.transition(Event.LOAD));
        assertTrue(m.transition(Event.BUFFERING));
        assertFalse(m.transition(Event.LOAD));
        // Load token did not move for the dropped loads.
        int token = m.loadToken();
        assertFalse(m.transition(Event.LOAD));
        assertEquals(token, m.loadToken());
    }

    @Test public void loadTokenBumpsOnSelectLoadStopNotError() {
        CastStateMachine m = new CastStateMachine();
        int t0 = m.loadToken();
        m.transition(Event.START_DISCOVERY);
        assertEquals(t0, m.loadToken());
        m.transition(Event.DEVICE_SELECTED);
        assertEquals(t0 + 1, m.loadToken());
        m.transition(Event.LOAD);
        assertEquals(t0 + 2, m.loadToken());
        m.transition(Event.BUFFERING);
        m.transition(Event.PLAYING);
        assertEquals(t0 + 2, m.loadToken());
        m.transition(Event.STOP);
        assertEquals(t0 + 3, m.loadToken());
        // ERROR never bumps (7.5.2): a stray error must not
        // stale the in-flight load and drop its play().
        CastStateMachine e = selected();
        e.transition(Event.LOAD);
        int token = e.loadToken();
        assertTrue(e.transition(Event.ERROR));
        assertEquals(token, e.loadToken());
        assertTrue(e.isCurrentLoad(token));
    }

    @Test public void prePlayGateBasisPlayIssuedPerToken() {
        CastStateMachine m = selected();
        m.transition(Event.LOAD);
        int token = m.loadToken();
        // Before play(): the engine's pre-play gate treats
        // EncounteredError as diagnostics only on this basis.
        assertFalse(m.playIssuedForCurrentLoad());
        // A stale token can never mark play issued.
        m.markPlayIssued(token - 1);
        assertFalse(m.playIssuedForCurrentLoad());
        m.markPlayIssued(token);
        assertTrue(m.playIssuedForCurrentLoad());
        // Retry load resets it: new token, play not issued.
        m.transition(Event.ERROR);
        m.transition(Event.LOAD);
        assertFalse(m.playIssuedForCurrentLoad());
        assertFalse(m.isCurrentLoad(token));
    }

    @Test public void bufferingPlayingRecoveryFromErrorAfterPlay() {
        // Post-play error, receiver then proves it stray.
        CastStateMachine m = selected();
        m.transition(Event.LOAD);
        m.markPlayIssued(m.loadToken());
        assertTrue(m.transition(Event.ERROR));
        assertTrue(m.transition(Event.BUFFERING));
        assertTrue(m.connected());
        assertTrue(m.transition(Event.PLAYING));

        CastStateMachine p = selected();
        p.transition(Event.LOAD);
        p.markPlayIssued(p.loadToken());
        assertTrue(p.transition(Event.ERROR));
        assertTrue(p.transition(Event.PLAYING));
        assertTrue(p.connected());
    }

    @Test public void noRecoveryFromErrorWithoutPlayIssued() {
        CastStateMachine m = selected();
        m.transition(Event.LOAD);
        assertTrue(m.transition(Event.ERROR));
        assertFalse(m.transition(Event.BUFFERING));
        assertFalse(m.transition(Event.PLAYING));
        assertEquals(State.ERROR, m.state());
        // Retry is still the way out.
        assertTrue(m.transition(Event.LOAD));
    }

    @Test public void watchdogInvalidateStalesAndBlocksRecovery() {
        CastStateMachine m = selected();
        m.transition(Event.LOAD);
        int token = m.loadToken();
        m.markPlayIssued(token);
        m.invalidateLoad(); // watchdog fire
        assertEquals(token + 1, m.loadToken());
        assertFalse(m.isCurrentLoad(token));
        assertFalse(m.playIssuedForCurrentLoad());
        assertTrue(m.transition(Event.ERROR));
        assertFalse(m.transition(Event.BUFFERING));
        assertFalse(m.transition(Event.PLAYING));
    }

    @Test public void errorRetryAndDeviceLostRows() {
        CastStateMachine m = selected();
        m.transition(Event.LOAD);
        assertTrue(m.transition(Event.ERROR));
        assertEquals(State.ERROR, m.state());
        // Retry from error loads again (same player upstream).
        assertTrue(m.canLoad());
        assertTrue(m.transition(Event.LOAD));
        m.transition(Event.BUFFERING);
        m.transition(Event.PLAYING);
        assertTrue(m.transition(Event.DEVICE_LOST));
        assertEquals("device-lost", m.stageName());
        assertFalse(m.canLoad());
        assertTrue(m.transition(Event.DEVICE_SELECTED));
        assertEquals(State.SELECTED, m.state());
    }

    @Test public void illegalTransitionsDropped() {
        CastStateMachine m = new CastStateMachine();
        assertFalse(m.transition(Event.LOAD));
        assertFalse(m.transition(Event.PLAYING));
        assertFalse(m.transition(Event.STOP));
        assertFalse(m.transition(Event.DEVICE_LOST));
        CastStateMachine p = playing();
        assertFalse(p.transition(Event.START_DISCOVERY));
        assertFalse(p.transition(Event.STOPPED));
        assertFalse(p.transition(Event.DEVICE_SELECTED)
                && p.state() == State.LOADING);
    }

    @Test public void controlGatingMatrix() {
        CastStateMachine m = selected();
        assertFalse(m.canPlay());
        assertFalse(m.canPause());
        assertFalse(m.canSeek());
        assertTrue(m.canVolume());
        assertTrue(m.canStop());
        assertFalse(m.ticking());

        m.transition(Event.LOAD);
        assertFalse(m.canPause());
        assertTrue(m.canVolume());
        m.transition(Event.BUFFERING);
        assertTrue(m.canPause());
        assertTrue(m.canSeek()); // 5.4.18 buffering seek
        assertTrue(m.ticking());
        m.transition(Event.PLAYING);
        assertFalse(m.canPlay());
        assertTrue(m.canPause());
        assertTrue(m.canSeek());
        m.transition(Event.PAUSED);
        assertTrue(m.canPlay());
        assertFalse(m.canPause());
        assertTrue(m.canSeek());
        assertTrue(m.ticking());
        m.transition(Event.END_REACHED);
        assertFalse(m.canPlay());
        assertTrue(m.canLoad()); // replay
        assertFalse(m.ticking());
    }

    @Test public void deviceSequencePlayingBufferingPaused() {
        // Exact 5.4.7 device sequence, incl. the pause landing
        // while buffering; connected throughout, controls live.
        CastStateMachine m = playing();
        assertTrue(m.transition(Event.BUFFERING));
        assertTrue(m.connected());
        assertTrue(m.transition(Event.PAUSED));
        assertEquals(State.PAUSED, m.state());
        assertTrue(m.connected());
        assertTrue(m.canPlay());
        assertTrue(m.canSeek());
        assertTrue(m.canVolume());
        assertTrue(m.ticking());
        // Resume may buffer before it plays.
        assertTrue(m.transition(Event.BUFFERING));
        assertTrue(m.transition(Event.PLAYING));
        assertTrue(m.connected());
    }

    @Test public void pauseDuringLoading() {
        CastStateMachine m = selected();
        assertTrue(m.transition(Event.LOAD));
        assertTrue(m.transition(Event.PAUSED));
        assertTrue(m.connected());
        assertTrue(m.transition(Event.PLAYING));
    }
}
