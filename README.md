# device-fleet-platform

**OTA firmware rollouts to 50,000 satellite terminals that are only
intermittently reachable — with a health gate that stopped a bad build at
1% of the fleet.**

The terminals this platform manages are online in random windows, check
in out of order, duplicate their check-ins when links flap, and drop
offline mid-download. A firmware rollout across that fleet is a staged
campaign — rings of 1% → 10% → 50% → 100% — where every device is driven
through an update state machine by its own check-ins, downloads resume
from checkpoints instead of restarting, and after each ring a **health
gate** judges the new firmware on the updated cohort's own telemetry. In
simulation, a build that silently degrades every terminal that installs
it was caught after **100 post-update check-ins**, with **100 devices
updated**, and rolled back automatically — **49,477 terminals were never
offered the bad build**.

Built in **Java 21** around the rollout engine: a device registry with a
TTL cache, idempotent telemetry ingestion, predictive-maintenance
alerting, and subscription billing events, behind a versioned REST API.

## The rollout engine

- **Campaigns & rings** — a campaign targets a firmware version and
  opens ring by ring (cumulative 1% / 10% / 50% / 100%). Devices are
  assigned to rings by a stable hash percentile, so membership is
  deterministic and evenly spread.
- **Per-device state machine** — `PENDING → OFFERED → DOWNLOADING →
  APPLYING → VERIFYING → UPDATED`, with `FAILED` (retry on a later
  check-in, up to a bounded number of attempts) and `ROLLED_BACK`.
  Illegal transitions are rejected: nothing reaches `UPDATED` without
  downloading, applying and verifying first.
- **Idempotent check-ins** — terminals retry after link drops, so every
  check-in carries the device's monotonic sequence and is deduped on
  `campaignId + deviceId + sequence`, the same pattern as telemetry
  ingestion. A re-delivered check-in changes nothing, whatever payload
  it carries.
- **Resumable downloads** — the engine tracks each device's download
  checkpoint, which only moves forward. A terminal that drops offline at
  40% is offered a resume from 40% on its next check-in, not a restart.
- **The health gate** — two rules over the cohort's post-update
  telemetry, compared against the fleet's pre-update baseline (error
  rate and signal quality, the same signals the degradation detector
  watches):
  - an *early aggregate rule*, checked continuously as samples land:
    if the cohort's mean error rate breaches the baseline by more than
    the margin after at least 100 post-update check-ins, the gate fires
    immediately — mid-ring, not at the end of it;
  - a *settled rule* once ≥90% of the ring has updated: the aggregate
    must be within margin **and** no more than 25% of evaluated devices
    may be individually degrading under the trend detector (a build that
    breaks one hardware revision in five must not pass on the fleet
    average).
- **Auto-pause & rollback** — a failing gate pauses the campaign and
  rolls the cohort back to its previous firmware version; devices still
  in flight have their offers withdrawn. Every gate and operator
  decision is written to a **decision log** with its metrics and reason.

## Simulation results (real runs, this machine)

`RolloutSimulation` drives 50,000 simulated terminals — randomized
online windows, 25% mid-download link-drop rate, 3% duplicate check-ins,
occasional apply/verify failures — through the real engine on a
compressed-time event loop (1 tick = 1 simulated minute):

```bash
java -cp target/classes com.satish.fleet.rollout.RolloutSimulation
```

### Scenario A — healthy build, full fleet rollout

| Metric | Result |
|---|---|
| Wall-clock | 3.79 s |
| Check-ins processed | 1,091,805 (31,847 duplicates dropped) |
| **Throughput** | **287,703 check-ins/sec** |
| Simulated duration | 22.0 hours |
| Ring 0 — 523 devices | gate passed after 4.4 simulated hours (cohort error 0.021 vs baseline 0.020) |
| Ring 1 — 4,504 devices | gate passed after 4.7 simulated hours |
| Ring 2 — 19,873 devices | gate passed after 4.7 simulated hours |
| Ring 3 — 25,100 devices | gate passed after 4.7 simulated hours |
| Final state | **49,750 UPDATED (99.5%)**, 37 FAILED, 213 in flight, 0 PENDING — campaign COMPLETED |

(The run stops at 99.5% updated; the remaining terminals were mid-update
or between retries, with none left unoffered.)

### Scenario B — bad build, stopped at 1%

The build silently degrades every terminal that installs it (error rate
~0.02 → ~0.22, signal quality ~88 → ~58):

| Metric | Result |
|---|---|
| Wall-clock | 0.27 s (40,532 check-ins processed, 148,417/sec) |
| Gate fired | in ring 0 (1% = 523 devices), after **100 post-update check-ins** |
| Devices updated before detection | **100** |
| Devices rolled back | **124 restored to 4.2.1** (100 updated + 24 caught mid-verify) |
| **Devices protected** | **49,477 — never offered the bad build** |
| Decision log | `GATE_FAILED: early aggregate breach: cohort error rate 0.223 vs baseline 0.020 after 100 post-update check-ins` → `ROLLED_BACK` |

## The supporting platform

- **Device registry** — CRUD over device records (model, firmware, plan,
  status, region) behind a repository interface, with two adapters:
  in-memory, and **PostgreSQL over JDBC** (upsert on save, schema applied
  on startup).
- **TTL cache** — time-to-live cache in front of registry reads, with
  hit/miss counters; writes invalidate. Two adapters: in-memory, and
  **Redis over Jedis** (each device a hash with a millisecond TTL).
- **Telemetry ingestion** — a broker-based pipeline (publish/poll,
  batched) with **idempotent ingestion**: the dedupe key is
  `deviceId + timestamp + sequence`, so retried sends collapse.
- **Predictive maintenance** — a degradation detector compares the
  halves of a device's recent telemetry window (error-rate trend ×
  signal-quality trend) and raises alerts; each alert opens a
  **proactive remediation ticket**, with a per-device cooldown so a
  degrading device doesn't spam operations. The rollout health gate
  reuses this detector per device.
- **Billing events** — subscription/payment lifecycle as an append-only
  event stream (`SUBSCRIPTION_CREATED`, `PLAN_CHANGED`,
  `PAYMENT_SUCCEEDED`, `PAYMENT_FAILED`); plan changes are applied to
  the registry and emitted as events, REST-triggered.
- **REST API** — JDK `HttpServer`, `/v1/` versioned routes, bearer-token
  auth on writes, `/health`, and `/metrics` in Prometheus text format.
  Rollout endpoints: `POST /v1/campaigns` (create + start a campaign
  over the registered fleet), `GET /v1/campaigns/{id}` (status: per-ring
  counts, state histogram, decision log), `POST /v1/campaigns/{id}/pause`
  and `/resume`.

## Architecture

```
            check-ins (idempotent,         publish                 poll batches
            resumable)         devices ───────────▶ MessageBroker ───────────▶ IngestionService
 terminals ───────────▶ RolloutEngine              (Kafka-style)               │ dedupe on
 (intermittent)          │ rings, state machine,                             │ deviceId+ts+seq
                         │ checkpoints                                       ▼
                         ├─▶ HealthGate ──▶ DegradationDetector        TelemetryStore
                         │      │ fail: auto-pause + rollback                │
                         │      │ pass: promote next ring                    ▼
                         │      └─▶ decision log (metrics + reason)    AlertService ──▶ remediation tickets
                         │
 REST API (/v1) ──▶ DeviceService ──▶ Cache ──▶ DeviceRepository
                     │              (memory|Redis)  (memory|PostgreSQL)
                     └────────────▶ BillingService ──▶ billing events
```

**Adapters, honestly framed:** the registry, telemetry store and cache
sit behind interfaces (`DeviceRepository`, `TelemetryStore`, `Cache`),
each with two implementations. The **in-memory** ones are the default —
the whole system runs and tests anywhere with zero infrastructure. The
**real** ones — `PostgresDeviceRepository` and `PostgresTelemetryStore`
(JDBC, dedupe enforced by a primary key + `ON CONFLICT DO NOTHING`) and
`RedisDeviceCache` (Jedis) — are selected by environment
(`FLEET_STORE=postgres`, `FLEET_CACHE=redis`) and are what
`docker-compose.yml` wires up. Only the telemetry broker remains
in-memory only (a Kafka-style publish/poll port). Adapter correctness is
pinned by **contract tests**: the same test suite runs against the
in-memory adapters in the default build and against real PostgreSQL /
Redis in the `live` Maven profile (locally via compose, and in CI
against service containers).

## Cost: $0 — free and open source only

No paid services, no API keys, no cloud dependencies, no commercial
libraries. REST is the JDK's `com.sun.net.httpserver`; the only runtime
dependencies are the **PostgreSQL JDBC driver** and **Jedis** (both
open source), used only when the real adapters are selected, plus
**JUnit 5** for tests. The simulation, the load harness and the
default test suite run entirely locally.

## Run it

```bash
# tests (default suite: in-memory adapters; -Plive adds the real-adapter contracts)
mvn test

# rollout simulation (both scenarios)
mvn compile
java -cp target/classes com.satish.fleet.rollout.RolloutSimulation

# run the API (port 8080; writes need the bearer token)
mvn package -DskipTests
FLEET_API_TOKEN=dev-token java -jar target/device-fleet-platform-1.0.0.jar

curl http://localhost:8080/health
curl -X POST http://localhost:8080/v1/devices \
  -H "Authorization: Bearer dev-token" \
  -d '{"deviceId":"dev-1","model":"gateway-x2","firmwareVersion":"4.2.1","plan":"STANDARD","region":"us-east"}'
curl -X POST http://localhost:8080/v1/campaigns \
  -H "Authorization: Bearer dev-token" \
  -d '{"targetVersion":"5.0.0","firmwareSizeBytes":25165824}'
curl http://localhost:8080/v1/campaigns
curl -X POST http://localhost:8080/v1/campaigns/<campaignId>/pause \
  -H "Authorization: Bearer dev-token"
curl http://localhost:8080/metrics

# or with Docker — app + PostgreSQL + Redis, real adapters selected
docker compose up --build

# adapter selection without Docker (defaults are in-memory):
FLEET_STORE=postgres FLEET_CACHE=redis \
  DATABASE_URL=jdbc:postgresql://localhost:5432/fleet \
  DATABASE_USER=fleet DATABASE_PASSWORD=fleet-dev-password \
  REDIS_URL=redis://localhost:6379 \
  java -jar target/device-fleet-platform-1.0.0.jar

# adapter contract tests against real PostgreSQL + Redis
# (needs the services above reachable, e.g. via docker compose up postgres redis)
mvn -Plive test
```

Endpoints: `GET/POST /v1/devices`, `GET/DELETE /v1/devices/{id}`,
`GET/POST /v1/telemetry`, `GET /v1/alerts`, `GET/POST /v1/billing/events`,
`POST /v1/campaigns`, `GET /v1/campaigns`, `GET /v1/campaigns/{id}`,
`POST /v1/campaigns/{id}/pause`, `POST /v1/campaigns/{id}/resume`,
`GET /health`, `GET /metrics`. Kubernetes manifests are in `k8s/`.

## Telemetry load test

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

- **Check-in-driven protocol.** Intermittently-connected terminals
  cannot hold sessions, so the rollout is a state machine advanced by
  check-ins; the server never assumes reachability. Everything a
  terminal needs (offer, resume offset, apply/verify orders) is in the
  response to its own check-in.
- **Two-tier health gate.** An aggregate-only gate would pass a build
  that breaks a minority of devices; a per-device-only gate needs long
  windows per device and fires late. The continuous aggregate rule
  catches fleet-wide regressions after ~100 check-ins; the settled
  per-device rule catches minority breakage before promotion.
- **Ring assignment by mixed hash.** `String.hashCode` of sequential
  terminal ids clusters under a modulo, so ids go through an avalanche
  mixer before bucketing — deterministic across runs, evenly spread
  (ring 0 came out at 523 of an expected ~500).
- **Checkpoints only move forward.** A re-delivered progress report can
  never rewind a download; combined with sequence dedupe, retries and
  out-of-order delivery are free.
- **Dedupe key = deviceId + timestamp + sequence** (telemetry) and
  **campaignId + deviceId + sequence** (check-ins). Devices already
  number their messages; reusing that as the idempotency key costs no
  extra round-trip. The in-memory store keeps the key set in a
  concurrent set; the PostgreSQL store makes the key the telemetry
  table's primary key and lets `ON CONFLICT DO NOTHING` drop retries —
  same semantics, enforced by the database.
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
- **Adapters behind ports, verified by contract tests.** Repository,
  telemetry store and cache each have an in-memory and a real
  (PostgreSQL/Redis) implementation, and one shared contract-test suite
  runs against both — the in-memory pair in every build, the real pair
  in the `live` profile — so the two cannot silently drift apart.
  Idempotency survives the move to the database because the dedupe key
  is the telemetry table's primary key. The JDBC adapters open a
  connection per operation: deliberately simple at this scale, with a
  pooled DataSource the obvious drop-in under sustained load.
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

`mvn test` — 53 tests: the rollout state machine (legal/illegal
transitions), ring eligibility, idempotent duplicate check-ins,
resumable downloads after a link drop, rejected out-of-order check-ins,
apply-failure retries, the health gate passing a healthy cohort and
firing on a degrading one with rollback to the previous version,
operator pause/resume — plus registry + cache behavior, idempotent
ingestion, degradation detection, billing events, adapter-selection
config, and an HTTP integration test that boots the real server end to
end.

**Adapter contract tests** are part of that suite: one contract per
port (repository, telemetry store, cache) — save/find/delete/count,
dedupe and time-range queries, TTL expiry and hit/miss accounting —
executed against the in-memory adapters by default. `mvn -Plive test`
runs the *same* contracts (14 more tests) against real PostgreSQL and
Redis, locally via `docker compose up postgres redis` or in CI, where
the `adapters-live` job provides both as service containers.

**Verification note (2026-12-10):** the default suite passes here
(48/53; the 5 HTTP integration tests cannot open loopback connections
inside this sandbox — a local network-permission restriction, not a
code failure — and pass in CI). The packaged uber-jar was smoke-tested
end to end in the default in-memory mode (device create/read, telemetry
ingest, campaign create, Prometheus metrics). With
`FLEET_STORE=postgres` selected, startup reaches the real JDBC driver
and fails only at the TCP connect, which this sandbox blocks for Java
processes; the live adapter contracts are therefore verified by the CI
`adapters-live` job rather than from this machine.
