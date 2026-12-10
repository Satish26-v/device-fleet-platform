# device-fleet-platform

A device fleet telemetry & management platform in **Java 21**, modeled on the
kind of platform work behind a 50,000+ device connected-device fleet:
register devices, ingest their telemetry at scale, spot the ones that are
about to fail, and track their subscription billing — behind a versioned
REST API.

## The problem

A fleet of tens of thousands of devices reports health telemetry
continuously. Three things have to hold at that scale:

1. **Ingestion must be idempotent.** Devices retry sends after network
   flaps; a retry must never become a second record.
2. **Reads of device records are hot.** Telemetry, billing and support
   tooling all read the same registry rows all day, so reads need a cache
   in front of the store — with hit/miss visibility.
3. **Failures should be predicted, not discovered.** A device whose error
   rate is climbing while its signal quality falls is degrading; the
   platform should open a remediation ticket *before* it goes dark.

## What it does

- **Device registry** — CRUD over device records (model, firmware, plan,
  status, region) behind a repository interface.
- **TTL cache** — Redis-style time-to-live cache in front of registry
  reads, with hit/miss counters; writes invalidate.
- **Telemetry ingestion** — a broker-based pipeline (publish/poll,
  batched) with **idempotent ingestion**: the dedupe key is
  `deviceId + timestamp + sequence`, so retried sends collapse.
- **Telemetry store + queries** — per-device time series with time-range
  queries.
- **Predictive maintenance** — a degradation detector compares the halves
  of a device's recent telemetry window (error-rate trend × signal-quality
  trend) and raises alerts; each alert opens a **proactive remediation
  ticket** (field check / firmware diagnostics), with a per-device
  cooldown so a degrading device doesn't spam operations.
- **Billing events** — subscription/payment lifecycle as an append-only
  event stream (`SUBSCRIPTION_CREATED`, `PLAN_CHANGED`,
  `PAYMENT_SUCCEEDED`, `PAYMENT_FAILED`); plan changes are applied to the
  registry and emitted as events, REST-triggered.
- **REST API** — JDK `HttpServer`, `/v1/` versioned routes, bearer-token
  auth on writes, `/health`, and `/metrics` in Prometheus text format.

## Architecture

```
            publish                 poll batches
 devices ───────────▶ MessageBroker ───────────▶ IngestionService ──▶ TelemetryStore
 (simulated)          (Kafka-style)               │ dedupe on            │ time-range
                                                  │ deviceId+ts+seq      │ queries
                                                  ▼                      │
                                           DegradationDetector           │
                                                  │                        │
                                                  ▼                        │
                                     AlertService ──▶ remediation tickets  │
                                                                           │
 REST API (/v1) ──▶ DeviceService ──▶ TtlCache ──▶ DeviceRepository       │
                     │                                                     │
                     └────────────▶ BillingService ──▶ billing events ────┘
```

**Honest framing:** the shipped implementations are in-memory
(`InMemoryDeviceRepository`, `TtlCache`, `InMemoryBroker`), behind
interfaces shaped like their production counterparts — a PostgreSQL-style
repository, a Redis-style TTL cache, a Kafka-style publish/poll broker.
That keeps the whole system runnable and testable anywhere with zero
infrastructure, while the ports are exactly where JDBC / Redis / Kafka
adapters would plug in. `docker-compose.yml` includes the free
open-source PostgreSQL and Redis images for developing those adapters.

## Cost: $0 — free and open source only

No paid services, no API keys, no cloud dependencies, no commercial
libraries. Main code is **JDK-only** (REST is `com.sun.net.httpserver`);
the only dependency is **JUnit 5** (open source) for tests. The load
harness and the full test suite run entirely locally.

## Run it

```bash
# tests
mvn test

# run the API (port 8080; writes need the bearer token)
mvn package -DskipTests
FLEET_API_TOKEN=dev-token java -jar target/device-fleet-platform-1.0.0.jar

curl http://localhost:8080/health
curl -X POST http://localhost:8080/v1/devices \
  -H "Authorization: Bearer dev-token" \
  -d '{"deviceId":"dev-1","model":"gateway-x2","firmwareVersion":"4.2.1","plan":"STANDARD","region":"us-east"}'
curl -X POST http://localhost:8080/v1/telemetry \
  -H "Authorization: Bearer dev-token" \
  -d '{"deviceId":"dev-1","sequence":0,"signalQuality":91.5,"errorRate":0.01,"temperatureC":41.0,"batteryPercent":77.0}'
curl "http://localhost:8080/v1/telemetry?deviceId=dev-1"
curl http://localhost:8080/metrics

# or with Docker
docker compose up --build
```

Endpoints: `GET/POST /v1/devices`, `GET/DELETE /v1/devices/{id}`,
`GET/POST /v1/telemetry`, `GET /v1/alerts`, `GET/POST /v1/billing/events`,
`GET /health`, `GET /metrics`. Kubernetes manifests are in `k8s/`.

## Load test

`LoadHarness` registers 50,000 devices, then has 8 producer threads
publish telemetry for all of them through the broker while 4 consumer
threads run the ingestion pipeline (store + dedupe + detector):

```bash
java -cp target/classes com.satish.fleet.load.LoadHarness 50000 4
```

Measured on the development VM (shared vCPU, AMD EPYC host), 2026-12-10:

| Metric | Result |
|---|---|
| Devices registered | 50,000 |
| Events published / stored | 200,000 / 200,000 |
| Duplicates dropped | 0 (no retries were sent in this run) |
| Elapsed | 1.91 s |
| **Throughput** | **104,886 events/sec** |
| Ingest latency p50 (publish → stored) | 299 ms |
| **Ingest latency p95 (publish → stored)** | **415 ms** |
| Ingest latency p99 | 479 ms |

Latency here is publish→stored under full saturation: producers flood
200k events in well under a second, so most of the p95 is queue wait in
the in-memory broker while consumers drain — it is the honest end-to-end
number for this pipeline shape on this machine, not a per-event
processing time (per-event processing is what the throughput figure
reflects).

## Design decisions & trade-offs

- **Dedupe key = deviceId + timestamp + sequence.** Devices already
  number their samples; reusing that as the idempotency key costs no
  extra round-trip and makes retries free. The store keeps the key set
  in memory here; the production shape is a unique constraint / TTL'd
  key table.
- **Trend comparison instead of thresholds.** A single bad sample is
  noise. Splitting the window and requiring *both* a rising error rate
  *and* falling signal quality cuts false positives; a sustained high
  absolute error rate is still flagged on its own.
- **Alert cooldowns.** One degrading device raising an alert per batch
  would flood operations; repeat detections inside an hour are
  suppressed per device+type.
- **Cache invalidation on write, TTL as backstop.** Registry writes
  invalidate the entry immediately; the 30 s TTL bounds staleness if an
  invalidation is ever missed.
- **Append-only billing events.** Plan changes emit events with the
  price delta, so the billing history is auditable and replayable —
  the same shape a payment provider's webhook stream produces.
- **JDK-only HTTP + hand-rolled minimal JSON.** The API's payloads are
  flat; a small serializer/parser covers them and keeps the dependency
  count at zero for main code. The trade-off is real: nested payloads
  would call for a proper JSON library.
- **Virtual threads** for the HTTP executor (Java 21): request handling
  is blocking-IO shaped, so virtual threads give simple code with high
  concurrency.

## Tests

`mvn test` — 23 tests: registry + cache behavior (hit/miss, TTL expiry,
write invalidation), idempotent ingestion and broker pipeline,
time-range queries, degradation detection and alert cooldowns, billing
event emission, and an HTTP integration test that boots the real server
and exercises auth, device lifecycle, telemetry dedupe, billing and
`/metrics` end to end.
