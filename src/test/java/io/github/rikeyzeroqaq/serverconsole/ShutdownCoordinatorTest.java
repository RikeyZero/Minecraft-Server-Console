package io.github.rikeyzeroqaq.serverconsole;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShutdownCoordinatorTest {
    private static final String READY_LINE = "[12:00:00] [Server thread/INFO]: Done (12.780s)! For help, type \"help\"";
    private static final String STOPPING_LINE = "[12:01:00] [Server thread/INFO]: Stopping server";
    private static final String SAVED_LINE = "[12:01:02] [Server thread/INFO]: All dimensions are saved";
    private static final ShutdownCoordinator.Timings TIMINGS = new ShutdownCoordinator.Timings(
            Duration.ofSeconds(10), Duration.ofSeconds(20), Duration.ofSeconds(60), Duration.ofSeconds(10));

    @Test
    void normalShutdownSendsOneStopAndExitsNaturally() {
        Fixture fx = fixture();
        fx.ready();
        fx.coordinator.onCloseRequested();
        assertEquals(ShutdownCoordinator.State.STOP_REQUESTED, fx.state());
        assertEquals(1, fx.effects.stopCalls);

        fx.coordinator.onLogLine("> stop");
        fx.coordinator.onLogLine(STOPPING_LINE);
        assertEquals(ShutdownCoordinator.State.STOPPING, fx.state());
        fx.coordinator.onLogLine(SAVED_LINE);
        assertEquals(ShutdownCoordinator.State.SAVE_CONFIRMED, fx.state());

        fx.clock.advance(Duration.ofSeconds(5));
        fx.coordinator.tick();
        assertEquals(0, fx.effects.forceCalls);
        fx.effects.alive = false;
        fx.clock.advance(Duration.ofSeconds(1));
        fx.coordinator.onProcessExited();

        assertEquals(ShutdownCoordinator.State.STOPPED, fx.state());
        assertEquals(ShutdownCoordinator.Outcome.GRACEFUL_STOP, fx.singleResult().outcome());
        assertTrue(fx.singleResult().closeRequested());
        assertEquals(0, fx.effects.forceCalls);
        assertEquals(1, fx.effects.stopCalls);
    }

    @Test
    void closeDuringStartupWaitsBeforeSendingStop() {
        Fixture fx = fixture();
        assertEquals(ShutdownCoordinator.State.STARTING, fx.state());
        fx.coordinator.onCloseRequested();

        assertEquals(ShutdownCoordinator.State.WAITING_FOR_READY, fx.state());
        assertEquals(0, fx.effects.stopCalls);
        fx.coordinator.onLogLine("[12:00:01] [Server thread/INFO]: Preparing level \"world\"");
        fx.coordinator.tick();
        assertEquals(0, fx.effects.stopCalls);

        fx.ready();
        assertEquals(ShutdownCoordinator.State.STOP_REQUESTED, fx.state());
        assertEquals(1, fx.effects.stopCalls);
    }

    @Test
    void longStartupStallsWithoutKillingAndStillStopsWhenReady() {
        Fixture fx = fixture();
        fx.coordinator.onCloseRequested();
        fx.clock.advance(Duration.ofSeconds(9));
        fx.coordinator.tick();
        assertEquals(ShutdownCoordinator.State.WAITING_FOR_READY, fx.state());
        fx.clock.advance(Duration.ofSeconds(2));
        fx.coordinator.tick();

        assertEquals(ShutdownCoordinator.State.STALLED, fx.state());
        assertEquals(ShutdownCoordinator.StallReason.STARTUP_TIMEOUT, fx.coordinator.getStallReason());
        assertEquals(0, fx.effects.forceCalls);
        assertEquals(0, fx.effects.stopCalls);

        // The server finally becomes ready while the stalled dialog is open: proceed with stop.
        fx.ready();
        assertEquals(ShutdownCoordinator.State.STOP_REQUESTED, fx.state());
        assertEquals(1, fx.effects.stopCalls);
        assertEquals(0, fx.effects.forceCalls);
    }

    @Test
    void saveMarkerButSlowProcessExitIsNeverPreempted() {
        Fixture fx = fixture();
        fx.ready();
        fx.coordinator.onCloseRequested();
        fx.coordinator.onLogLine(STOPPING_LINE);
        fx.coordinator.onLogLine(SAVED_LINE);
        fx.clock.advance(Duration.ofSeconds(9));

        fx.coordinator.tick();
        assertEquals(ShutdownCoordinator.State.SAVE_CONFIRMED, fx.state());
        assertEquals(0, fx.effects.forceCalls);
        assertTrue(fx.listener.results.isEmpty());

        fx.effects.alive = false;
        fx.coordinator.onProcessExited();
        assertEquals(ShutdownCoordinator.Outcome.GRACEFUL_STOP, fx.singleResult().outcome());
        assertEquals(0, fx.effects.forceCalls);
    }

    @Test
    void timeoutsWithoutSaveConfirmationOnlyStall() {
        Fixture fx = fixture();
        fx.ready();
        fx.coordinator.onCloseRequested();
        fx.clock.advance(Duration.ofSeconds(21));
        fx.coordinator.tick();

        assertEquals(ShutdownCoordinator.State.STALLED, fx.state());
        assertEquals(ShutdownCoordinator.StallReason.STOP_NOT_ACKNOWLEDGED, fx.coordinator.getStallReason());
        assertEquals(0, fx.effects.forceCalls);
        assertTrue(fx.listener.results.isEmpty());

        fx.coordinator.continueWaiting();
        assertEquals(ShutdownCoordinator.State.STOP_REQUESTED, fx.state());
        fx.coordinator.onLogLine("Stopping the server");
        assertEquals(ShutdownCoordinator.State.STOPPING, fx.state());
        fx.clock.advance(Duration.ofSeconds(61));
        fx.coordinator.tick();

        assertEquals(ShutdownCoordinator.State.STALLED, fx.state());
        assertEquals(ShutdownCoordinator.StallReason.SAVE_NOT_CONFIRMED, fx.coordinator.getStallReason());
        assertEquals(0, fx.effects.forceCalls);
        assertEquals(1, fx.effects.stopCalls);
        assertTrue(fx.listener.results.isEmpty());

        fx.coordinator.continueWaiting();
        assertEquals(ShutdownCoordinator.State.STOPPING, fx.state());
        fx.effects.alive = false;
        fx.coordinator.onProcessExited();
        assertEquals(ShutdownCoordinator.Outcome.GRACEFUL_STOP, fx.singleResult().outcome());
        assertEquals(0, fx.effects.forceCalls);
    }

    @Test
    void confirmedSaveAllowsAutomaticCleanupAfterGraceButNotBefore() {
        Fixture fx = fixture();
        fx.ready();
        fx.coordinator.onCloseRequested();
        fx.coordinator.onLogLine(STOPPING_LINE);
        fx.coordinator.onLogLine(SAVED_LINE);

        fx.clock.advance(Duration.ofSeconds(9));
        fx.coordinator.tick();
        assertEquals(0, fx.effects.forceCalls);
        fx.clock.advance(Duration.ofSeconds(2));
        fx.coordinator.tick();

        assertEquals(1, fx.effects.forceCalls);
        assertEquals(ShutdownCoordinator.State.STOPPED, fx.state());
        assertEquals(ShutdownCoordinator.Outcome.FORCED_AFTER_SAVE, fx.singleResult().outcome());
        assertFalse(fx.effects.alive);
    }

    @Test
    void saveArrivingWithoutStopAckStillConfirmsSave() {
        Fixture fx = fixture();
        fx.ready();
        fx.coordinator.onCloseRequested();
        assertEquals(ShutdownCoordinator.State.STOP_REQUESTED, fx.state());
        fx.coordinator.onLogLine(SAVED_LINE);
        assertEquals(ShutdownCoordinator.State.SAVE_CONFIRMED, fx.state());
        assertEquals(0, fx.effects.forceCalls);
    }

    @Test
    void successfulForceOnlyRunsAfterUserChoiceAndReportsOutcome() {
        Fixture fx = fixture();
        fx.ready();
        fx.coordinator.onCloseRequested();
        fx.clock.advance(Duration.ofSeconds(21));
        fx.coordinator.tick();
        assertEquals(ShutdownCoordinator.State.STALLED, fx.state());
        assertEquals(0, fx.effects.forceCalls);

        fx.coordinator.forceQuit();
        assertEquals(1, fx.effects.forceCalls);
        assertEquals(ShutdownCoordinator.State.STOPPED, fx.state());
        assertEquals(ShutdownCoordinator.Outcome.FORCED_BY_USER, fx.singleResult().outcome());
        assertTrue(fx.singleResult().closeRequested());
    }

    @Test
    void forceFailureStaysAliveReportsPidsAndCanResumeWaiting() {
        Fixture fx = fixture();
        fx.ready();
        fx.coordinator.onCloseRequested();
        fx.clock.advance(Duration.ofSeconds(21));
        fx.coordinator.tick();
        fx.effects.forceResult = new ServerProcesses.TerminationResult(false, List.of(4242L, 4243L));

        fx.coordinator.forceQuit();
        assertEquals(ShutdownCoordinator.State.STALLED, fx.state());
        assertEquals(ShutdownCoordinator.StallReason.FORCE_FAILED, fx.coordinator.getStallReason());
        assertEquals(List.of(4242L, 4243L), fx.coordinator.getSurvivingPids());
        assertTrue(fx.listener.results.isEmpty());
        assertEquals(1, fx.effects.forceCalls);

        fx.coordinator.continueWaiting();
        assertEquals(ShutdownCoordinator.State.STOP_REQUESTED, fx.state());
        assertTrue(fx.coordinator.getSurvivingPids().isEmpty());
        fx.effects.alive = false;
        fx.coordinator.onProcessExited();
        assertEquals(ShutdownCoordinator.Outcome.GRACEFUL_STOP, fx.singleResult().outcome());
    }

    @Test
    void failedStopWriteNeverForcesAndIsRetriedOnlyOnContinue() {
        Fixture fx = fixture();
        fx.effects.stopResult = false;
        fx.ready();
        fx.coordinator.onCloseRequested();

        assertEquals(ShutdownCoordinator.State.STALLED, fx.state());
        assertEquals(ShutdownCoordinator.StallReason.COMMAND_FAILED, fx.coordinator.getStallReason());
        assertEquals(1, fx.effects.stopCalls);
        fx.clock.advance(Duration.ofHours(1));
        fx.coordinator.tick();
        assertEquals(ShutdownCoordinator.State.STALLED, fx.state());
        assertEquals(1, fx.effects.stopCalls);
        assertEquals(0, fx.effects.forceCalls);
        assertTrue(fx.listener.results.isEmpty());

        fx.effects.stopResult = true;
        fx.coordinator.continueWaiting();
        assertEquals(ShutdownCoordinator.State.STOP_REQUESTED, fx.state());
        assertEquals(2, fx.effects.stopCalls);
        assertEquals(0, fx.effects.forceCalls);
    }

    @Test
    void autoForceFailureIsNotRetriedAutomatically() {
        Fixture fx = fixture();
        fx.ready();
        fx.coordinator.onCloseRequested();
        fx.coordinator.onLogLine(STOPPING_LINE);
        fx.coordinator.onLogLine(SAVED_LINE);
        fx.effects.forceResult = new ServerProcesses.TerminationResult(false, List.of(7777L));

        fx.clock.advance(Duration.ofSeconds(11));
        fx.coordinator.tick();
        assertEquals(1, fx.effects.forceCalls);
        assertEquals(ShutdownCoordinator.State.STALLED, fx.state());
        assertEquals(ShutdownCoordinator.StallReason.FORCE_FAILED, fx.coordinator.getStallReason());
        assertEquals(List.of(7777L), fx.coordinator.getSurvivingPids());
        assertTrue(fx.listener.results.isEmpty());

        fx.coordinator.continueWaiting();
        assertEquals(ShutdownCoordinator.State.SAVE_CONFIRMED, fx.state());
        fx.clock.advance(Duration.ofSeconds(100));
        fx.coordinator.tick();
        assertEquals(1, fx.effects.forceCalls);
        assertEquals(ShutdownCoordinator.State.SAVE_CONFIRMED, fx.state());
    }

    @Test
    void unexpectedExitWhileRunningStopsWithoutForceOrCloseFlag() {
        Fixture fx = fixture();
        fx.ready();
        fx.effects.alive = false;
        fx.coordinator.onProcessExited();

        assertEquals(ShutdownCoordinator.State.STOPPED, fx.state());
        assertEquals(ShutdownCoordinator.Outcome.EXITED_UNEXPECTEDLY, fx.singleResult().outcome());
        assertFalse(fx.singleResult().closeRequested());
        assertEquals(0, fx.effects.forceCalls);
        assertEquals(0, fx.effects.stopCalls);
    }

    @Test
    void timingsRejectZeroOrNegativeDurations() {
        assertThrows(IllegalArgumentException.class, () -> new ShutdownCoordinator.Timings(
                Duration.ZERO, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> new ShutdownCoordinator.Timings(
                Duration.ofSeconds(1), Duration.ofSeconds(-1), Duration.ofSeconds(1), Duration.ofSeconds(1)));
    }

    private static Fixture fixture() {
        FakeClock clock = new FakeClock();
        RecordingEffects effects = new RecordingEffects();
        RecordingListener listener = new RecordingListener();
        ShutdownCoordinator coordinator = new ShutdownCoordinator(
                ServerLogEvents.defaults(), TIMINGS, clock, effects, listener);
        return new Fixture(clock, effects, listener, coordinator);
    }

    private static final class Fixture {
        final FakeClock clock;
        final RecordingEffects effects;
        final RecordingListener listener;
        final ShutdownCoordinator coordinator;

        Fixture(FakeClock clock, RecordingEffects effects, RecordingListener listener,
                ShutdownCoordinator coordinator) {
            this.clock = clock;
            this.effects = effects;
            this.listener = listener;
            this.coordinator = coordinator;
        }

        void ready() {
            ShutdownCoordinator.State before = state();
            coordinator.onLogLine(READY_LINE);
            if (before == ShutdownCoordinator.State.STARTING) {
                assertEquals(ShutdownCoordinator.State.RUNNING, state());
            }
        }

        ShutdownCoordinator.State state() {
            return coordinator.getState();
        }

        ShutdownCoordinator.ShutdownResult singleResult() {
            assertEquals(1, listener.results.size());
            return listener.results.get(0);
        }
    }

    private static final class FakeClock implements LongSupplier {
        private long nanos;

        @Override
        public long getAsLong() {
            return nanos;
        }

        void advance(Duration duration) {
            nanos += duration.toNanos();
        }
    }

    private static final class RecordingEffects implements ShutdownCoordinator.Effects {
        boolean stopResult = true;
        boolean alive = true;
        ServerProcesses.TerminationResult forceResult = ServerProcesses.TerminationResult.success();
        int stopCalls;
        int forceCalls;

        @Override
        public boolean sendStop() {
            stopCalls++;
            return stopResult;
        }

        @Override
        public ServerProcesses.TerminationResult forceTerminate() {
            forceCalls++;
            if (forceResult.allExited()) {
                alive = false;
            }
            return forceResult;
        }

        @Override
        public boolean isTreeAlive() {
            return alive;
        }
    }

    private static final class RecordingListener implements ShutdownCoordinator.Listener {
        final List<ShutdownCoordinator.State> transitions = new ArrayList<>();
        final List<ShutdownCoordinator.ShutdownResult> results = new ArrayList<>();

        @Override
        public void onStateChanged(ShutdownCoordinator.State previous, ShutdownCoordinator.State current) {
            transitions.add(current);
        }

        @Override
        public void onStopped(ShutdownCoordinator.ShutdownResult result) {
            results.add(result);
        }
    }
}
