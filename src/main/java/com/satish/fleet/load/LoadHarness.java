package com.satish.fleet.load;

import com.satish.fleet.billing.BillingService;
import com.satish.fleet.maintenance.AlertService;
import com.satish.fleet.maintenance.DegradationDetector;
import com.satish.fleet.model.Device;
import com.satish.fleet.model.TelemetryEvent;
import com.satish.fleet.registry.DeviceService;
import com.satish.fleet.registry.InMemoryDeviceRepository;
import com.satish.fleet.telemetry.InMemoryBroker;
import com.satish.fleet.telemetry.IngestionService;
import com.satish.fleet.telemetry.LatencyStats;
import com.satish.fleet.telemetry.MessageBroker;
import com.satish.fleet.telemetry.InMemoryTelemetryStore;
import com.satish.fleet.telemetry.TelemetryStore;

import java.time.Duration;
import java.time.Instant;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Load harness: registers a fleet of devices, then has producer threads
 * publish telemetry for all of them through the broker while consumer
 * threads run the ingestion pipeline. Prints throughput and ingest-latency
 * percentiles measured on this machine.
 *
 * Usage: java -cp target/classes com.satish.fleet.load.LoadHarness [devices] [eventsPerDevice]
 * Defaults: 50000 devices x 4 events = 200,000 events.
 */
public final class LoadHarness {

    public static void main(String[] args) throws Exception {
        int deviceCount = args.length > 0 ? Integer.parseInt(args[0]) : 50_000;
        int eventsPerDevice = args.length > 1 ? Integer.parseInt(args[1]) : 4;
        int producerThreads = 8;
        int consumerThreads = 4;
        long expectedEvents = (long) deviceCount * eventsPerDevice;

        DeviceService deviceService = new DeviceService(new InMemoryDeviceRepository());
        TelemetryStore store = new InMemoryTelemetryStore();
        MessageBroker broker = new InMemoryBroker();
        AlertService alertService = new AlertService();
        IngestionService ingestion = new IngestionService(
                broker, store, new DegradationDetector(), alertService);
        BillingService billingService = new BillingService(deviceService); // wired for completeness

        Instant baseTime = Instant.now().minusSeconds((long) eventsPerDevice * 30L);
        for (int i = 0; i < deviceCount; i++) {
            deviceService.register(new Device(
                    deviceId(i), "gateway-x2", "4.2.1",
                    i % 3 == 0 ? "PREMIUM" : (i % 3 == 1 ? "STANDARD" : "BASIC"),
                    Device.Status.ACTIVE, "us-central", baseTime));
        }
        System.out.printf("Registered %,d devices in the registry.%n", deviceService.deviceCount());

        AtomicBoolean producersDone = new AtomicBoolean(false);
        ExecutorService consumers = Executors.newFixedThreadPool(consumerThreads);
        for (int c = 0; c < consumerThreads; c++) {
            consumers.submit(() -> {
                while (!producersDone.get() || store.count() < expectedEvents) {
                    int n = ingestion.pollOnce(1000, Duration.ofMillis(50));
                    if (n == 0 && producersDone.get() && store.count() >= expectedEvents) break;
                }
            });
        }

        long startNanos = System.nanoTime();
        ExecutorService producers = Executors.newFixedThreadPool(producerThreads);
        CountDownLatch latch = new CountDownLatch(producerThreads);
        int chunk = (deviceCount + producerThreads - 1) / producerThreads;
        for (int p = 0; p < producerThreads; p++) {
            int from = p * chunk;
            int to = Math.min(deviceCount, from + chunk);
            producers.submit(() -> {
                try {
                    publishRange(broker, from, to, eventsPerDevice, baseTime);
                } finally {
                    latch.countDown();
                }
            });
        }
        latch.await();
        producersDone.set(true);
        producers.shutdown();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
        while (store.count() < expectedEvents && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        consumers.shutdownNow();
        long elapsedNanos = System.nanoTime() - startNanos;

        double elapsedSeconds = elapsedNanos / 1_000_000_000.0;
        long stored = store.count();
        LatencyStats latency = ingestion.latencyStats();
        System.out.println("---- Load harness results ----");
        System.out.printf("Devices:            %,d%n", deviceCount);
        System.out.printf("Events published:   %,d%n", broker.publishedCount(MessageBroker.TELEMETRY_TOPIC));
        System.out.printf("Events stored:      %,d%n", stored);
        System.out.printf("Duplicates dropped: %,d%n", ingestion.duplicateCount());
        System.out.printf("Alerts raised:      %,d%n", alertService.alertCount());
        System.out.printf("Elapsed:            %.2f s%n", elapsedSeconds);
        System.out.printf("Throughput:         %,.0f events/sec%n", stored / elapsedSeconds);
        System.out.printf("Ingest latency p50: %.3f ms%n", latency.percentile(50) / 1_000_000.0);
        System.out.printf("Ingest latency p95: %.3f ms%n", latency.percentile(95) / 1_000_000.0);
        System.out.printf("Ingest latency p99: %.3f ms%n", latency.percentile(99) / 1_000_000.0);
    }

    private static void publishRange(MessageBroker broker, int fromDevice, int toDevice,
                                     int eventsPerDevice, Instant baseTime) {
        for (int i = fromDevice; i < toDevice; i++) {
            Random random = new Random(1_000_003L * i + 17);
            String deviceId = deviceId(i);
            for (int seq = 0; seq < eventsPerDevice; seq++) {
                TelemetryEvent event = new TelemetryEvent(
                        deviceId,
                        baseTime.plusSeconds((long) seq * 30),
                        seq,
                        70 + random.nextDouble() * 25,     // signal quality
                        random.nextDouble() * 0.05,        // error rate
                        30 + random.nextDouble() * 25,     // temperature C
                        40 + random.nextDouble() * 60);    // battery %
                broker.publish(MessageBroker.TELEMETRY_TOPIC, event);
            }
        }
    }

    private static String deviceId(int i) {
        return String.format("dev-%06d", i);
    }
}
