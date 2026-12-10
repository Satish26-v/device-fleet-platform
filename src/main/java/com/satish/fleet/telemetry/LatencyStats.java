package com.satish.fleet.telemetry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Collects ingest-latency samples (nanoseconds) and computes percentiles. */
public final class LatencyStats {

    private final List<Long> samples = Collections.synchronizedList(new ArrayList<>());

    public void record(long nanos) {
        samples.add(nanos);
    }

    public long count() {
        return samples.size();
    }

    /** Percentile in nanoseconds; {@code p} in (0, 100]. Returns 0 when empty. */
    public long percentile(double p) {
        List<Long> copy;
        synchronized (samples) {
            copy = new ArrayList<>(samples);
        }
        if (copy.isEmpty()) return 0;
        Collections.sort(copy);
        int idx = (int) Math.ceil(p / 100.0 * copy.size()) - 1;
        return copy.get(Math.max(0, Math.min(idx, copy.size() - 1)));
    }
}
