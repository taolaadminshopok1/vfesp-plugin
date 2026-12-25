package com.bakicode.antiespfreecam.esp;

/**
 * Adaptive MSPT throttle that dynamically stretches visibility scan intervals (2 -> 4 -> 8 ticks)
 * and prioritizes players over passive/non-player entities when server MSPT exceeds threshold.
 */
public final class AdaptiveMsptThrottle {

    public enum State {
        NORMAL,
        ELEVATED,
        CRITICAL
    }

    private volatile State currentState = State.NORMAL;
    private volatile int currentIntervalTicks = 2;
    private volatile double lastObservedMspt = 0.0D;
    private volatile boolean playerPriorityMode = false;

    private long lastScanTick = Long.MIN_VALUE;
    private long scanSequence = 0L;

    /**
     * Evaluates current server MSPT and updates throttle state + scan interval.
     */
    public State evaluate(double currentMspt, boolean enabled,
                          double thresholdMspt, double heavyThresholdMspt,
                          int baseIntervalTicks, int elevatedIntervalTicks, int criticalIntervalTicks) {
        double safeMspt = (Double.isFinite(currentMspt) && currentMspt >= 0.0D) ? currentMspt : 0.0D;
        this.lastObservedMspt = safeMspt;

        int base = Math.max(1, baseIntervalTicks);
        int elevated = Math.max(base, elevatedIntervalTicks);
        int critical = Math.max(elevated, criticalIntervalTicks);

        if (!enabled) {
            this.currentState = State.NORMAL;
            this.currentIntervalTicks = base;
            this.playerPriorityMode = false;
            return State.NORMAL;
        }

        double effectiveHeavy = Math.max(thresholdMspt + 1.0D, heavyThresholdMspt);
        if (safeMspt >= effectiveHeavy) {
            this.currentState = State.CRITICAL;
            this.currentIntervalTicks = critical;
            this.playerPriorityMode = true;
        } else if (safeMspt >= thresholdMspt) {
            this.currentState = State.ELEVATED;
            this.currentIntervalTicks = elevated;
            this.playerPriorityMode = true;
        } else {
            this.currentState = State.NORMAL;
            this.currentIntervalTicks = base;
            this.playerPriorityMode = false;
        }
        return this.currentState;
    }

    /**
     * Returns {@code true} if the visibility scan should run on {@code currentTick}.
     */
    public boolean shouldScanThisTick(long currentTick) {
        if (lastScanTick == Long.MIN_VALUE || (currentTick - lastScanTick) >= currentIntervalTicks) {
            lastScanTick = currentTick;
            scanSequence++;
            return true;
        }
        return false;
    }

    /**
     * Returns whether non-player/passive entities should be raytraced in the current scan cycle.
     *
     * <ul>
     *   <li>{@link State#NORMAL}: always scans players and non-player entities.</li>
     *   <li>{@link State#ELEVATED}: scans players every cycle, passive/non-player entities every 2nd cycle.</li>
     *   <li>{@link State#CRITICAL}: prioritizes players exclusively (defers passive/non-player scans).</li>
     * </ul>
     */
    public boolean shouldScanNonPlayers() {
        return switch (currentState) {
            case NORMAL -> true;
            case ELEVATED -> (scanSequence & 1L) == 0L;
            case CRITICAL -> false;
        };
    }

    public State getState() {
        return currentState;
    }

    public int getCurrentIntervalTicks() {
        return currentIntervalTicks;
    }

    public double getLastObservedMspt() {
        return lastObservedMspt;
    }

    public boolean isPlayerPriorityMode() {
        return playerPriorityMode;
    }

    public long getScanSequence() {
        return scanSequence;
    }

    public void reset() {
        this.currentState = State.NORMAL;
        this.currentIntervalTicks = 2;
        this.lastObservedMspt = 0.0D;
        this.playerPriorityMode = false;
        this.lastScanTick = Long.MIN_VALUE;
        this.scanSequence = 0L;
    }
}
