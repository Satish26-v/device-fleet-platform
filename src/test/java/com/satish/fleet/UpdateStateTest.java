package com.satish.fleet;

import com.satish.fleet.rollout.UpdateState;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateStateTest {

    @Test
    void happyPathTransitionsAreLegal() {
        assertTrue(UpdateState.PENDING.canTransitionTo(UpdateState.OFFERED));
        assertTrue(UpdateState.OFFERED.canTransitionTo(UpdateState.DOWNLOADING));
        assertTrue(UpdateState.DOWNLOADING.canTransitionTo(UpdateState.APPLYING));
        assertTrue(UpdateState.APPLYING.canTransitionTo(UpdateState.VERIFYING));
        assertTrue(UpdateState.VERIFYING.canTransitionTo(UpdateState.UPDATED));
    }

    @Test
    void skippingStatesIsRejected() {
        // A device can never jump straight to UPDATED without downloading,
        // applying and verifying — the machine rejects every shortcut.
        assertFalse(UpdateState.PENDING.canTransitionTo(UpdateState.UPDATED));
        assertFalse(UpdateState.PENDING.canTransitionTo(UpdateState.DOWNLOADING));
        assertFalse(UpdateState.OFFERED.canTransitionTo(UpdateState.UPDATED));
        assertFalse(UpdateState.DOWNLOADING.canTransitionTo(UpdateState.VERIFYING));
        assertThrows(IllegalStateException.class,
                () -> UpdateState.PENDING.requireTransition(UpdateState.UPDATED));
        assertThrows(IllegalStateException.class,
                () -> UpdateState.APPLYING.requireTransition(UpdateState.UPDATED));
    }

    @Test
    void failureRetryAbortAndRollbackTransitions() {
        assertTrue(UpdateState.DOWNLOADING.canTransitionTo(UpdateState.FAILED));
        assertTrue(UpdateState.APPLYING.canTransitionTo(UpdateState.FAILED));
        assertTrue(UpdateState.VERIFYING.canTransitionTo(UpdateState.FAILED));
        assertTrue(UpdateState.FAILED.canTransitionTo(UpdateState.OFFERED)); // retry on a later check-in
        assertTrue(UpdateState.OFFERED.canTransitionTo(UpdateState.PENDING)); // offer withdrawn
        assertTrue(UpdateState.DOWNLOADING.canTransitionTo(UpdateState.PENDING)); // aborted mid-download
        assertTrue(UpdateState.UPDATED.canTransitionTo(UpdateState.ROLLED_BACK));
        assertTrue(UpdateState.VERIFYING.canTransitionTo(UpdateState.ROLLED_BACK));
    }

    @Test
    void rolledBackIsTerminal() {
        for (UpdateState next : UpdateState.values()) {
            assertFalse(UpdateState.ROLLED_BACK.canTransitionTo(next), "ROLLED_BACK -> " + next);
        }
        assertFalse(UpdateState.UPDATED.canTransitionTo(UpdateState.OFFERED));
    }
}
