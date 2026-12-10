package com.satish.fleet.rollout;

import com.satish.fleet.maintenance.DegradationDetector;
import com.satish.fleet.model.TelemetryEvent;

import java.util.Collection;
import java.util.List;

/**
 * The rollout health gate. After a ring updates, the gate judges the new
 * firmware on the cohort's own telemetry — the same error-rate /
 * signal-quality signals the predictive-maintenance detector watches —
 * against the fleet's pre-update baseline:
 *
 * <ul>
 *   <li><b>Aggregate rule (fast, O(1) on running sums):</b> the cohort's
 *       mean post-update error rate must not exceed the baseline by more
 *       than {@link #EARLY_ERROR_MARGIN}. This is checked continuously as
 *       samples land, so a bad build is caught after its first hundred
 *       post-update check-ins, not after the ring finishes.</li>
 *   <li><b>Per-device rule (at ring settlement):</b> each updated device's
 *       post-update window is run through {@link DegradationDetector}; if
 *       more than {@link #MAX_DEGRADED_FRACTION} of evaluated devices are
 *       degrading, the ring fails even if the aggregate looks calm (a
 *       build that breaks one hardware revision in five must not pass on
 *       the fleet average).</li>
 * </ul>
 */
public final class HealthGate {

    /** Settled-gate tolerance: cohort mean error may exceed baseline by at most this much. */
    public static final double ERROR_MARGIN = 0.05;
    /** Early-danger tolerance on the continuously-checked aggregate. */
    public static final double EARLY_ERROR_MARGIN = 0.08;
    /** Minimum post-update samples in a ring before the early-danger rule may fire. */
    public static final long EARLY_MIN_SAMPLES = 100;
    /** Settled gate: at most this fraction of evaluated devices may be degrading. */
    public static final double MAX_DEGRADED_FRACTION = 0.25;

    private final DegradationDetector detector;

    public HealthGate(DegradationDetector detector) {
        this.detector = detector;
    }

    /** Aggregate view of a cohort's post-update health windows. */
    public record CohortReport(
            double meanErrorRate,
            double meanSignalQuality,
            long samples,
            int evaluatedDevices,
            int degradedDevices) {

        public double degradedFraction() {
            return evaluatedDevices == 0 ? 0.0 : (double) degradedDevices / evaluatedDevices;
        }
    }

    /** Full analysis of a cohort's post-update windows (used when a gate decision is made). */
    public CohortReport analyze(Collection<List<TelemetryEvent>> windows) {
        double errorSum = 0;
        double signalSum = 0;
        long samples = 0;
        int evaluated = 0;
        int degraded = 0;
        for (List<TelemetryEvent> window : windows) {
            for (TelemetryEvent e : window) {
                errorSum += e.errorRate();
                signalSum += e.signalQuality();
                samples++;
            }
            if (window.size() >= DegradationDetector.MIN_WINDOW) {
                evaluated++;
                String deviceId = window.get(0).deviceId();
                if (detector.analyze(deviceId, window).isPresent()) {
                    degraded++;
                }
            }
        }
        return new CohortReport(
                samples == 0 ? 0 : errorSum / samples,
                samples == 0 ? 0 : signalSum / samples,
                samples, evaluated, degraded);
    }

    /** Continuous early-danger rule over the running aggregate mean. */
    public boolean aggregateBreached(double cohortMeanError, double baselineMeanError, long samples) {
        return samples >= EARLY_MIN_SAMPLES
                && cohortMeanError > baselineMeanError + EARLY_ERROR_MARGIN;
    }

    /** Settled-gate verdict on a full cohort report. */
    public boolean passes(CohortReport report, double baselineMeanError) {
        return report.meanErrorRate() <= baselineMeanError + ERROR_MARGIN
                && report.degradedFraction() <= MAX_DEGRADED_FRACTION;
    }
}
