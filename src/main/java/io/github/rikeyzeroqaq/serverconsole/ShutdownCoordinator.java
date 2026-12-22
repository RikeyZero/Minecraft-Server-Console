package io.github.rikeyzeroqaq.serverconsole;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Event-driven shutdown policy for one launched server. It has no Swing dependencies; log lines,
 * process liveness, a monotonic clock and termination are all supplied by the caller.
 *
 * <p>The key safety rule is that a timeout never force-terminates by itself. A forced termination
 * only happens after the server positively confirmed that its dimensions were saved, or after the
 * user explicitly chooses it while the coordinator is {@link State#STALLED}.</p>
 */
public final class ShutdownCoordinator {
    public enum State {
        STARTING,
        RUNNING,
        WAITING_FOR_READY,
        STOP_REQUESTED,
        STOPPING,
        SAVE_CONFIRMED,
        STALLED,
        FORCING,
        STOPPED
    }

    public enum StallReason {
        STARTUP_TIMEOUT,
        STOP_NOT_ACKNOWLEDGED,
        SAVE_NOT_CONFIRMED,
        COMMAND_FAILED,
        FORCE_FAILED
    }

    public enum Outcome {
        GRACEFUL_STOP,
        EXITED_BEFORE_STOP,
        FORCED_AFTER_SAVE,
        FORCED_BY_USER,
        EXITED_UNEXPECTEDLY
    }

    public record ShutdownResult(Outcome outcome, boolean closeRequested) {
    }

    public record Timings(Duration startupNotice, Duration stopAckNotice, Duration saveNotice,
                          Duration saveConfirmedExitGrace) {
        public static final Timings DEFAULT = new Timings(
                Duration.ofSeconds(30),
                Duration.ofSeconds(30),
                Duration.ofSeconds(120),
                Duration.ofSeconds(10));

        public Timings {
            requirePositive("startupNotice", startupNotice);
            requirePositive("stopAckNotice", stopAckNotice);
            requirePositive("saveNotice", saveNotice);
            requirePositive("saveConfirmedExitGrace", saveConfirmedExitGrace);
        }

        private static void requirePositive(String name, Duration value) {
            if (value == null || value.isZero() || value.isNegative()) {
                throw new IllegalArgumentException(name + " must be positive");
            }
        }
    }

    /** Operations that touch the real process or its stdin; none of them is a Swing operation. */
    public interface Effects {
        /** Writes the stop command and returns whether the write completed without an I/O error. */
        boolean sendStop();

        /** Force-terminates this launch's process tree and waits for the result. */
        ServerProcesses.TerminationResult forceTerminate();

        /** Returns whether the launcher root or any still-tracked server child is alive. */
        boolean isTreeAlive();
    }

    public interface Listener {
        default void onStateChanged(State previous, State current) {
        }

        default void onStopped(ShutdownResult result) {
        }
    }

    private final ServerLogEvents logEvents;
    private final Timings timings;
    private final LongSupplier clockNanos;
    private final Effects effects;
    private final Listener listener;

    private State state = State.STARTING;
    private State resumeState;
    private StallReason stallReason;
    private Outcome forcedOutcome;
    private List<Long> survivingPids = List.of();
    private long enteredAt;
    private boolean closeRequested;
    private boolean readyObserved;
    private boolean savedObserved;
    private boolean stopSent;
    private boolean autoForceAttempted;

    public ShutdownCoordinator(ServerLogEvents logEvents, Timings timings, LongSupplier clockNanos,
                               Effects effects, Listener listener) {
        this.logEvents = Objects.requireNonNull(logEvents, "logEvents");
        this.timings = Objects.requireNonNull(timings, "timings");
        this.clockNanos = Objects.requireNonNull(clockNanos, "clockNanos");
        this.effects = Objects.requireNonNull(effects, "effects");
        this.listener = Objects.requireNonNull(listener, "listener");
        this.enteredAt = clockNanos.getAsLong();
    }

    public synchronized State getState() {
        return state;
    }

    public synchronized boolean isCloseRequested() {
        return closeRequested;
    }

    public synchronized StallReason getStallReason() {
        return stallReason;
    }

    public synchronized List<Long> getSurvivingPids() {
        return survivingPids;
    }

    /** Feeds one decoded console line. */
    public synchronized void onLogLine(String line) {
        if (line == null || state == State.STOPPED) {
            return;
        }
        Set<ServerLogEvents.Event> events = logEvents.parse(line);
        if (events.contains(ServerLogEvents.Event.SERVER_READY)) {
            handleReady();
        }
        if (state == State.STOPPED) {
            return;
        }
        if (events.contains(ServerLogEvents.Event.STOP_ACKNOWLEDGED)) {
            handleStopAcknowledged();
        }
        if (state == State.STOPPED) {
            return;
        }
        if (events.contains(ServerLogEvents.Event.SAVE_COMPLETED)) {
            handleSaved();
        }
    }

    /** Called when the user closes the console window or chooses to stop the server. */
    public synchronized void onCloseRequested() {
        if (closeRequested || state == State.STOPPED) {
            return;
        }
        closeRequested = true;
        if (state == State.STARTING) {
            transition(State.WAITING_FOR_READY);
        } else if (state == State.RUNNING) {
            stopSent = false;
            sendStopOrStall();
        }
    }

    /**
     * Polls liveness, advances timers and handles the positive "saved" grace. A bare timeout only
     * moves to STALLED and never calls {@link Effects#forceTerminate()}.
     */
    public synchronized void tick() {
        if (state == State.STOPPED) {
            return;
        }
        long now = clockNanos.getAsLong();
        if (!isTreeAlive()) {
            finishStopped(naturalOutcome());
            return;
        }
        long elapsedNanos = Math.max(0L, now - enteredAt);
        switch (state) {
            case WAITING_FOR_READY -> {
                if (elapsedNanos >= timings.startupNotice().toNanos()) {
                    enterStall(StallReason.STARTUP_TIMEOUT, State.WAITING_FOR_READY);
                }
            }
            case STOP_REQUESTED -> {
                if (elapsedNanos >= timings.stopAckNotice().toNanos()) {
                    enterStall(StallReason.STOP_NOT_ACKNOWLEDGED, State.STOP_REQUESTED);
                }
            }
            case STOPPING -> {
                if (elapsedNanos >= timings.saveNotice().toNanos()) {
                    enterStall(StallReason.SAVE_NOT_CONFIRMED, State.STOPPING);
                }
            }
            case SAVE_CONFIRMED -> {
                if (!autoForceAttempted && elapsedNanos >= timings.saveConfirmedExitGrace().toNanos()) {
                    autoForceAttempted = true;
                    performForce(Outcome.FORCED_AFTER_SAVE);
                }
            }
            default -> {
            }
        }
    }

    /** Notification that a watched process handle exited. Liveness is re-checked before stopping. */
    public synchronized void onProcessExited() {
        if (state == State.STOPPED || isTreeAlive()) {
            return;
        }
        finishStopped(naturalOutcome());
    }

    /** The user chose to keep waiting while stalled. Resets the current stage's notice timer. */
    public synchronized void continueWaiting() {
        if (state != State.STALLED || resumeState == null) {
            return;
        }
        stallReason = null;
        survivingPids = List.of();
        if (resumeState == State.STOP_REQUESTED && !stopSent) {
            sendStopOrStall();
            return;
        }
        transition(resumeState);
    }

    /** The user explicitly confirmed a forced termination while stalled. */
    public synchronized void forceQuit() {
        if (!closeRequested || state != State.STALLED) {
            return;
        }
        performForce(Outcome.FORCED_BY_USER);
    }

    // ---- event handlers; all called while holding this monitor ----

    private void handleReady() {
        boolean newlyReady = !readyObserved;
        readyObserved = true;
        if (state == State.STARTING) {
            transition(State.RUNNING);
            return;
        }
        if (!newlyReady) {
            return;
        }
        if (state == State.WAITING_FOR_READY
                || (state == State.STALLED && resumeState == State.WAITING_FOR_READY)) {
            // A close during startup waits for this point. Never write "stop" to an unready server.
            stopSent = false;
            sendStopOrStall();
        }
    }

    private void handleStopAcknowledged() {
        if (!closeRequested) {
            return;
        }
        State effective = state == State.STALLED ? resumeState : state;
        if (effective != State.STOP_REQUESTED) {
            return;
        }
        if (savedObserved) {
            transition(State.SAVE_CONFIRMED);
        } else {
            transition(State.STOPPING);
        }
    }

    private void handleSaved() {
        if (!closeRequested) {
            return;
        }
        State effective = state == State.STALLED ? resumeState : state;
        if (effective != State.STOP_REQUESTED && effective != State.STOPPING
                && effective != State.SAVE_CONFIRMED) {
            return;
        }
        if (savedObserved) {
            return;
        }
        savedObserved = true;
        autoForceAttempted = false;
        transition(State.SAVE_CONFIRMED);
    }

    private void sendStopOrStall() {
        boolean sent;
        try {
            sent = effects.sendStop();
        } catch (RuntimeException e) {
            sent = false;
        }
        if (sent) {
            stopSent = true;
            transition(State.STOP_REQUESTED);
        } else {
            stopSent = false;
            enterStall(StallReason.COMMAND_FAILED, State.STOP_REQUESTED);
        }
    }

    private void enterStall(StallReason reason, State resume) {
        resumeState = resume;
        stallReason = reason;
        survivingPids = List.of();
        if (state == State.STALLED) {
            // The user retried a failed write while the dialog was already open.
            return;
        }
        transition(State.STALLED);
    }

    private void performForce(Outcome outcome) {
        State resume = state == State.STALLED && resumeState != null ? resumeState : state;
        forcedOutcome = outcome;
        transition(State.FORCING);
        ServerProcesses.TerminationResult result;
        try {
            result = effects.forceTerminate();
        } catch (RuntimeException e) {
            result = new ServerProcesses.TerminationResult(false, List.of());
        }
        if (state != State.FORCING) {
            return;
        }
        if (result != null && result.allExited()) {
            finishStopped(outcome);
            return;
        }
        List<Long> survivors = result == null ? List.of() : result.survivingPids();
        forcedOutcome = null;
        resumeState = resume;
        stallReason = StallReason.FORCE_FAILED;
        survivingPids = survivors;
        transition(State.STALLED);
    }

    private Outcome naturalOutcome() {
        if (!closeRequested) {
            return Outcome.EXITED_UNEXPECTEDLY;
        }
        if (state == State.FORCING && forcedOutcome != null) {
            return forcedOutcome;
        }
        return stopSent ? Outcome.GRACEFUL_STOP : Outcome.EXITED_BEFORE_STOP;
    }

    private boolean isTreeAlive() {
        try {
            return effects.isTreeAlive();
        } catch (RuntimeException e) {
            // Unknown liveness is not proof of exit; never turn an error into a forced termination.
            return true;
        }
    }

    private void finishStopped(Outcome outcome) {
        if (state == State.STOPPED) {
            return;
        }
        State previous = state;
        state = State.STOPPED;
        stallReason = null;
        survivingPids = List.of();
        forcedOutcome = null;
        listener.onStateChanged(previous, State.STOPPED);
        listener.onStopped(new ShutdownResult(outcome, closeRequested));
    }

    private void transition(State next) {
        if (state == next) {
            return;
        }
        State previous = state;
        state = next;
        stallReason = next == State.STALLED ? stallReason : null;
        enteredAt = clockNanos.getAsLong();
        listener.onStateChanged(previous, next);
    }
}
