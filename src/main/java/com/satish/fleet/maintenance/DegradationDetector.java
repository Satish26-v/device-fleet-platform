package com.satish.fleet.maintenance;

import com.satish.fleet.model.Alert;
import com.satish.fleet.model.TelemetryEvent;

import java.util.List;
import java.util.Optional;

/**
 * Predictive-maintenance detector over telemetry trends. It splits a device's
 * recent window in half and compares the halves: a device whose error rate is
 * climbing while its signal quality falls is degrading, even if no single
 * sample has crossed a hard limit yet. A sustained high absolute error rate
 * is flagged on its own. Pure function over the window — easy to test.
 */
public final class DegradationDetector {

    public static final int MIN_WINDOW = 10;
    private static final double ERROR_RISE_FACTOR = 1.5;
    private static final double ERROR_RISE_FLOOR = 0.02;
    private static final double SIGNAL_DROP_POINTS = 10.0;
    private static final double HIGH_ERROR_RATE = 0.15;

    /**
     * @param window recent telemetry for one device, oldest first
     * @return a detection result if the trend indicates degradation
     */
    public Optional<Detection> analyze(String deviceId, List<TelemetryEvent> window) {
        if (window.size() < MIN_WINDOW) {
            return Optional.empty();
        }
        int half = window.size() / 2;
        List<TelemetryEvent> earlier = window.subList(0, half);
        List<TelemetryEvent> later = window.subList(half, window.size());

        double earlyError = avgError(earlier);
        double lateError = avgError(later);
        double earlySignal = avgSignal(earlier);
        double lateSignal = avgSignal(later);

        boolean errorRising = lateError > earlyError * ERROR_RISE_FACTOR + ERROR_RISE_FLOOR;
        boolean signalFalling = earlySignal - lateSignal > SIGNAL_DROP_POINTS;

        if (errorRising && signalFalling) {
            Alert.Severity severity = lateError > HIGH_ERROR_RATE ? Alert.Severity.CRITICAL : Alert.Severity.WARNING;
            return Optional.of(new Detection(Alert.Type.DEGRADATION, severity,
                    String.format("Degradation trend on %s: error rate %.3f -> %.3f, signal quality %.1f -> %.1f",
                            deviceId, earlyError, lateError, earlySignal, lateSignal),
                    earlyError, lateError, earlySignal, lateSignal));
        }
        if (lateError > HIGH_ERROR_RATE && avgError(window) > HIGH_ERROR_RATE) {
            return Optional.of(new Detection(Alert.Type.HIGH_ERROR_RATE, Alert.Severity.CRITICAL,
                    String.format("Sustained high error rate on %s: %.3f over last %d samples",
                            deviceId, lateError, window.size()),
                    earlyError, lateError, earlySignal, lateSignal));
        }
        return Optional.empty();
    }

    private static double avgError(List<TelemetryEvent> events) {
        return events.stream().mapToDouble(TelemetryEvent::errorRate).average().orElse(0);
    }

    private static double avgSignal(List<TelemetryEvent> events) {
        return events.stream().mapToDouble(TelemetryEvent::signalQuality).average().orElse(0);
    }

    public record Detection(Alert.Type type, Alert.Severity severity, String message,
                            double earlyErrorRate, double lateErrorRate,
                            double earlySignal, double lateSignal) {}
}
