package com.satish.fleet.rollout;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Per-device firmware update state machine for an OTA rollout.
 *
 * <pre>
 * PENDING ──▶ OFFERED ──▶ DOWNLOADING ──▶ APPLYING ──▶ VERIFYING ──▶ UPDATED
 *                │             │             │            │            │
 *                │             ├─────────────┴────────────┤            │ health-gate
 *                │             ▼                          ▼            ▼ rollback
 *                └──────▶  (offer withdrawn / aborted)  FAILED     ROLLED_BACK
 *                                                           │
 *                                                           └──▶ OFFERED (retry)
 * </pre>
 *
 * Illegal transitions are rejected: {@link #requireTransition} throws, so a
 * device (or a bug) can never skip VERIFYING and land directly in UPDATED.
 */
public enum UpdateState {
    PENDING, OFFERED, DOWNLOADING, APPLYING, VERIFYING, UPDATED, FAILED, ROLLED_BACK;

    private static final Map<UpdateState, Set<UpdateState>> ALLOWED = new EnumMap<>(UpdateState.class);

    static {
        ALLOWED.put(PENDING, EnumSet.of(OFFERED));
        ALLOWED.put(OFFERED, EnumSet.of(DOWNLOADING, PENDING));
        ALLOWED.put(DOWNLOADING, EnumSet.of(APPLYING, FAILED, PENDING));
        ALLOWED.put(APPLYING, EnumSet.of(VERIFYING, FAILED, PENDING));
        ALLOWED.put(VERIFYING, EnumSet.of(UPDATED, FAILED, ROLLED_BACK));
        ALLOWED.put(UPDATED, EnumSet.of(ROLLED_BACK));
        ALLOWED.put(FAILED, EnumSet.of(OFFERED));
        ALLOWED.put(ROLLED_BACK, EnumSet.noneOf(UpdateState.class));
    }

    public boolean canTransitionTo(UpdateState next) {
        return ALLOWED.get(this).contains(next);
    }

    /** @return {@code next} if the transition is legal; throws otherwise. */
    public UpdateState requireTransition(UpdateState next) {
        if (!canTransitionTo(next)) {
            throw new IllegalStateException("illegal update-state transition: " + this + " -> " + next);
        }
        return next;
    }

    /** States in which a device holds (or is fetching) the target firmware but has not finished. */
    public boolean isInFlight() {
        return this == OFFERED || this == DOWNLOADING || this == APPLYING || this == VERIFYING;
    }
}
