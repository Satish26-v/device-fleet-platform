package com.satish.fleet;

import com.satish.fleet.telemetry.LatencyStats;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Percentile math behind the platform's latency reporting (the p95 figures
 * quoted for ingest). Samples are nanoseconds, recorded unsorted.
 */
class LatencyStatsTest {

    @Test
    void emptyStatsReportZero() {
        LatencyStats stats = new LatencyStats();
        assertEquals(0, stats.count());
        assertEquals(0, stats.percentile(50));
        assertEquals(0, stats.percentile(95));
        assertEquals(0, stats.percentile(100));
    }

    @Test
    void singleSampleIsEveryPercentile() {
        LatencyStats stats = new LatencyStats();
        stats.record(42_000);
        assertEquals(1, stats.count());
        assertEquals(42_000, stats.percentile(1));
        assertEquals(42_000, stats.percentile(50));
        assertEquals(42_000, stats.percentile(99));
        assertEquals(42_000, stats.percentile(100));
    }

    @Test
    void percentilesUseNearestRankOnSortedSamples() {
        // Samples 1..100 (recorded in reverse to prove sorting happens).
        LatencyStats stats = new LatencyStats();
        for (long v = 100; v >= 1; v--) {
            stats.record(v);
        }
        assertEquals(100, stats.count());
        assertEquals(50, stats.percentile(50));   // ceil(0.50*100) = 50th value
        assertEquals(95, stats.percentile(95));   // ceil(0.95*100) = 95th value
        assertEquals(99, stats.percentile(99));
        assertEquals(100, stats.percentile(100)); // max
        assertEquals(1, stats.percentile(1));     // min
    }

    @Test
    void percentileRoundsUpToNextSample() {
        // 10 samples: 10, 20, ..., 100. p95 -> ceil(9.5) = 10th value = 100.
        LatencyStats stats = new LatencyStats();
        for (long v = 10; v <= 100; v += 10) {
            stats.record(v);
        }
        assertEquals(100, stats.percentile(95));
        assertEquals(50, stats.percentile(50));
        assertEquals(90, stats.percentile(90));
    }

    @Test
    void recordingMoreSamplesShiftsPercentiles() {
        LatencyStats stats = new LatencyStats();
        stats.record(100);
        stats.record(200);
        assertEquals(200, stats.percentile(95));
        // A burst of fast samples pulls the median down but not the max.
        for (int i = 0; i < 8; i++) {
            stats.record(10);
        }
        assertEquals(10, stats.count());
        assertEquals(10, stats.percentile(50));
        assertEquals(200, stats.percentile(100));
    }
}
