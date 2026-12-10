package com.satish.fleet.rollout;

import com.satish.fleet.maintenance.DegradationDetector;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * Real-scale simulation of the OTA rollout engine: 50,000 satellite
 * terminals with randomized online windows, mid-download link drops,
 * duplicate check-ins and retries, driven through the <em>real</em>
 * {@link RolloutEngine} by a compressed-time discrete-event loop
 * (1 tick = 1 simulated minute; devices are scheduled on a priority
 * queue, so the loop processes exactly the check-ins that occur).
 *
 * <p>Scenario A rolls out a healthy build to the whole fleet. Scenario B
 * rolls out a build that silently degrades every terminal that installs
 * it (error rate ~0.02 → ~0.22, signal quality ~88 → ~58); the health
 * gate is expected to stop it inside ring 0 (1% of the fleet), roll the
 * cohort back, and leave the other 49,500 terminals untouched.
 *
 * <pre>java -cp target/classes com.satish.fleet.rollout.RolloutSimulation</pre>
 */
public final class RolloutSimulation {

    private static final int FLEET = 50_000;
    private static final String BASE_VERSION = "4.2.1";
    private static final String TARGET_VERSION = "5.0.0";
    private static final long FIRMWARE_BYTES = 24L * 1024 * 1024; // 24 MB terminal firmware image
    private static final Instant T0 = Instant.parse("2026-12-10T00:00:00Z");
    private static final long MAX_TICKS = 60_000;
    private static final long MAX_EVENTS = 8_000_000;
    private static final double DROP_PROBABILITY = 0.25;
    private static final double DUPLICATE_PROBABILITY = 0.03;

    public static void main(String[] args) {
        runScenario(false);
        System.out.println();
        runScenario(true);
    }

    private static void runScenario(boolean badBuild) {
        Random rng = new Random(42);
        RolloutEngine engine = new RolloutEngine(new DegradationDetector());
        List<String> ids = new ArrayList<>(FLEET);
        Map<String, String> versions = new HashMap<>();
        for (int i = 0; i < FLEET; i++) {
            String id = String.format("term-%05d", i);
            ids.add(id);
            versions.put(id, BASE_VERSION);
        }
        String campaignId = badBuild ? "fw-5.0.0-bad" : "fw-5.0.0";
        engine.createCampaign(campaignId, TARGET_VERSION, ids, versions,
                RolloutEngine.DEFAULT_RINGS, FIRMWARE_BYTES, T0);
        RolloutCampaign campaignRef = engine.startCampaign(campaignId, T0);

        SimDevice[] devices = new SimDevice[FLEET];
        PriorityQueue<SimEvent> queue = new PriorityQueue<>();
        for (int i = 0; i < FLEET; i++) {
            devices[i] = new SimDevice(ids.get(i), badBuild);
            queue.add(new SimEvent(rng.nextInt(180), i));
        }

        long processed = 0;
        long updatedCount = 0;
        long tick = 0;
        long startNanos = System.nanoTime();
        while (!queue.isEmpty() && processed < MAX_EVENTS) {
            SimEvent event = queue.poll();
            tick = event.tick();
            if (tick > MAX_TICKS) {
                break;
            }
            SimDevice device = devices[event.deviceIndex()];
            Instant at = T0.plus(Duration.ofMinutes(tick));
            CheckIn checkIn = device.buildCheckIn(campaignId, at, rng);
            CheckInResponse response = engine.handleCheckIn(checkIn);
            processed++;
            if (response.action() == CheckInResponse.Action.UPDATED_ACK) {
                updatedCount++;
            }
            if (rng.nextDouble() < DUPLICATE_PROBABILITY) {
                // Link flap: the terminal re-sends the same check-in.
                engine.handleCheckIn(checkIn);
                processed++;
            }
            device.onResponse(response);

            if (badBuild && campaignRef.status() == RolloutCampaign.Status.ROLLED_BACK) {
                break;
            }
            if (!badBuild && campaignRef.status() == RolloutCampaign.Status.COMPLETED
                    && updatedCount >= 0.995 * FLEET) {
                break;
            }
            queue.add(new SimEvent(tick + device.nextInterval(rng), event.deviceIndex()));
        }
        double wallSeconds = (System.nanoTime() - startNanos) / 1_000_000_000.0;

        RolloutEngine.CampaignStatus status = engine.status(campaignId);
        RolloutCampaign campaign = engine.campaign(campaignId).orElseThrow();
        printReport(badBuild, campaign, status, processed, wallSeconds, tick);
    }

    private static void printReport(boolean badBuild, RolloutCampaign campaign,
                                    RolloutEngine.CampaignStatus status, long processed, double wallSeconds, long lastTick) {
        System.out.println("=== Scenario " + (badBuild ? "B — bad build (silently degrading firmware)"
                : "A — healthy build") + " ===");
        System.out.printf("fleet: %,d terminals | firmware %s -> %s (%,d bytes) | rings 1%% -> 10%% -> 50%% -> 100%%%n",
                FLEET, BASE_VERSION, TARGET_VERSION, FIRMWARE_BYTES);
        System.out.printf("wall-clock: %.2f s | check-ins processed: %,d (%,d duplicates dropped) | throughput: %,.0f check-ins/sec%n",
                wallSeconds, processed, status.duplicateCheckIns(), processed / wallSeconds);
        System.out.printf("simulated duration: %.1f hours | campaign status: %s%n",
                lastTick / 60.0, status.status());

        Instant previous = campaign.startedAt();
        for (RolloutCampaign.GateDecision d : campaign.decisions()) {
            if (d.verdict() == RolloutCampaign.Verdict.PROMOTED) {
                double hours = Duration.between(previous, d.at()).toMinutes() / 60.0;
                System.out.printf("ring %d (%,d devices): gate PASSED after %.1f simulated hours — %s%n",
                        d.ring(), d.cohortSize(), hours, d.reason());
                previous = d.at();
            }
        }
        System.out.println("final state histogram: " + status.stateHistogram());

        if (badBuild) {
            long ring0 = status.rings().get(0).size();
            System.out.printf("gate fired in ring 0 (1%% = %,d devices)%n", ring0);
            System.out.printf("devices updated before detection: %,d%n", campaign.devicesUpdatedBeforeDetection());
            System.out.printf("post-update check-ins until detection: %,d%n", campaign.postUpdateSamplesAtDetection());
            System.out.printf("devices protected (never offered the bad build): %,d%n", FLEET - ring0);
            System.out.printf("rolled back to %s: %,d devices%n",
                    BASE_VERSION, status.stateHistogram().get(UpdateState.ROLLED_BACK));
            for (RolloutCampaign.GateDecision d : campaign.decisions()) {
                System.out.println("decision [" + d.verdict() + "] " + d.reason());
            }
        }
    }

    private record SimEvent(long tick, int deviceIndex) implements Comparable<SimEvent> {
        @Override
        public int compareTo(SimEvent other) {
            int byTick = Long.compare(tick, other.tick);
            return byTick != 0 ? byTick : Integer.compare(deviceIndex, other.deviceIndex);
        }
    }

    private enum Phase { IDLE, DOWNLOADING, APPLY_WAIT, VERIFY_WAIT, DONE }

    /** A simulated terminal: mirrors the engine's view of it and behaves accordingly. */
    private static final class SimDevice {
        private final String id;
        private final boolean badBuild;
        private String version = BASE_VERSION;
        private long seq;
        private Phase phase = Phase.IDLE;
        private long localCheckpoint;

        SimDevice(String id, boolean badBuild) {
            this.id = id;
            this.badBuild = badBuild;
        }

        CheckIn buildCheckIn(String campaignId, Instant at, Random rng) {
            seq++;
            return switch (phase) {
                case IDLE, DONE -> {
                    double[] health = health(rng);
                    yield CheckIn.hello(campaignId, id, seq, at, version, health[0], health[1]);
                }
                case DOWNLOADING -> {
                    if (localCheckpoint >= FIRMWARE_BYTES) {
                        yield CheckIn.downloadComplete(campaignId, id, seq, at, version, localCheckpoint);
                    }
                    double chunk = (1 + rng.nextDouble() * 5) * 1024 * 1024;
                    if (rng.nextDouble() < DROP_PROBABILITY) {
                        // Link drops mid-chunk: only part of it is checkpointed.
                        chunk *= 0.2 + 0.6 * rng.nextDouble();
                    }
                    localCheckpoint = Math.min(FIRMWARE_BYTES, localCheckpoint + (long) chunk);
                    yield CheckIn.downloadProgress(campaignId, id, seq, at, version, localCheckpoint);
                }
                case APPLY_WAIT -> CheckIn.applyResult(campaignId, id, seq, at, version, rng.nextDouble() > 0.02);
                case VERIFY_WAIT -> {
                    double[] health = healthFor(TARGET_VERSION, rng);
                    yield CheckIn.verifyResult(campaignId, id, seq, at, TARGET_VERSION, rng.nextDouble() > 0.01,
                            health[0], health[1]);
                }
            };
        }

        void onResponse(CheckInResponse response) {
            if (response.rejected()) {
                phase = Phase.IDLE;
                localCheckpoint = 0;
                return;
            }
            switch (response.action()) {
                case START_DOWNLOAD -> {
                    phase = Phase.DOWNLOADING;
                    localCheckpoint = response.resumeOffsetBytes();
                }
                case APPLY -> phase = Phase.APPLY_WAIT;
                case VERIFY -> phase = Phase.VERIFY_WAIT;
                case UPDATED_ACK -> {
                    phase = Phase.DONE;
                    version = TARGET_VERSION;
                }
                case RETRY_LATER -> {
                    phase = Phase.IDLE;
                    localCheckpoint = 0;
                }
                case NONE -> { /* keep doing what we were doing */ }
            }
        }

        long nextInterval(Random rng) {
            return switch (phase) {
                case DOWNLOADING, APPLY_WAIT, VERIFY_WAIT -> 5 + rng.nextInt(8);
                case DONE -> 60 + rng.nextInt(60);
                case IDLE -> 120 + rng.nextInt(120);
            };
        }

        private double[] health(Random rng) {
            return healthFor(version, rng);
        }

        /** @return {errorRate, signalQuality} for a terminal running {@code runningVersion}. */
        private double[] healthFor(String runningVersion, Random rng) {
            if (runningVersion.equals(TARGET_VERSION) && badBuild) {
                return new double[]{clamp(rng.nextGaussian() * 0.05 + 0.22, 0, 0.95),
                        clamp(rng.nextGaussian() * 6 + 58, 1, 100)};
            }
            if (runningVersion.equals(TARGET_VERSION)) {
                return new double[]{clamp(rng.nextGaussian() * 0.008 + 0.021, 0, 0.95),
                        clamp(rng.nextGaussian() * 5 + 87, 1, 100)};
            }
            return new double[]{clamp(rng.nextGaussian() * 0.01 + 0.02, 0, 0.95),
                    clamp(rng.nextGaussian() * 5 + 88, 1, 100)};
        }

        private static double clamp(double v, double lo, double hi) {
            return Math.max(lo, Math.min(hi, v));
        }
    }
}
