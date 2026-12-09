# Sensors: inbound signals and a sensor-source SPI

Status: design, P2. Flyway range `V50–V59`. Depends on timer-pausing.md for the `NEEDED_NOW` action.

## Problem

Some chores can be observed by machines:
- the dishwasher's power draw drops at the end of a cycle, so "unload the dishwasher" is **needed now**
- the dishwasher door is opened and closed after a cycle, so someone probably unloaded it, and the task is **done**
- the washing machine starts, so "hang the laundry" should **restart its cycle** and not be claimable until the
  wash is over

The ROADMAP already says:
- `POST /api/v1/tasks/{slug}/events` for machine clients, using Keycloak client-credentials with a `points:sensor`
  scope
- a Java SPI for source plugins (MQTT subscriber, Home Assistant, Shelly)

Hardware ideas: a Shelly plug with power metering, a Pi + MCP3008 + current clamp, a reed switch, ESP32/ESPHome.

The hard parts are attribution (who gets the points?), noisy signals, and the fact that **every instance receives
every MQTT message**.

## User-visible behaviour

- A manager adds **triggers** to a task on its edit page, one per line in the same style as A5's extra fields:
  ```
  mqtt:dishwasher-power  cycle-finished  -> needed-now
  mqtt:dishwasher-door   cycled          -> complete credit-next-human 30m
  http:washer            started         -> restart
  ```
- Actions:
  - **`complete`**: the sensor says the chore was done. The timer resets. Attribution is per trigger:
    - **`credit-next-human`** (recommended default): the task page and kiosk show "The sensor saw this done 4 min
      ago. Was it you? Claim +12". The pot is frozen at the moment of the signal. The first person with `claim`
      permission who claims within the window (default 30 min) gets it, through the normal claim flow (celebration,
      joint claims and extra data all work). After the window, it lapses quietly into a system completion.
    - **`system`**: no points and no `Completion` row. History shows "done (dishwasher-door sensor)".
  - **`restart`** ("start dead time"): restart the cycle with no claim and no points. Points go to 0, and dead time
    starts now. Recorded in the history as "restarted by sensor".
  - **`needed-now`**: set the task's needed-now flag (timer-pausing.md). It's cleared by the next claim as usual.
- The task page shows the last few signals (time, sensor, outcome: applied, debounced, ignored during dead time).
  That makes a flaky reed switch obvious.

## Attribution: why not a "system" member

`Completion.userSub` and `claimerSub` are NOT NULL, and every leaderboard query (`CompletionRepository`, D's
`SeasonCompletions`), A's rank in `CelebrationService`, the co-claimer picker (`members.claimers()`) and the metrics
counters read completions. A `system` user would show up in all of them unless each query excludes it. One missed
query means "dishwasher-door" appears on the season podium.

So **system attribution writes no `Completion` row**:
- The timer reset is `task.markDone(signalTime)`, plus a `sensor_signal` row that the task history merges in for
  display.
- Leaderboards, ranks, metrics' `claims_total` and badges are untouched by construction.

**Credit-next-human** stores the pending pot on the task: `pending_done_at`, `pending_points` and `pending_until`.
- A claim inside the window takes `pending_points` (not the current pot, which is about 0 since the reset), bypasses
  dead time for this one claim, and clears the pending fields.
- That claim does **not** call `markDone` again. The cycle already restarted at the signal time, so `lastDoneAt`
  stays at `pending_done_at` and the scanner's cycle is untouched.
- If someone claims the *new* cycle normally (outside the pending window, or after the credit was taken), that claim
  calls `markDone` as usual.
- The `Completion.doneAt` is the claim time. The completion's `data` records `{"sensorDoneAt": "…"}` for the curious.
- A manager can "dismiss" a pending credit (wrong person in the room, test signal).

## Inbound paths

All paths produce the same internal value and go through one `SensorService.submit(signal)`:

```java
public record SensorSignal(String source, String sensorId, String signal, Instant observedAt,
                           String dedupeKey, Map<String, String> attributes) {}
```

1. **HTTP API, primary, already promised:**
   - `POST /api/v1/sensor-signals` `{"sensorId","signal","observedAt?","dedupeKey?"}` with a Bearer JWT
     (client-credentials). `source` = `http:<client id>`. Triggers route it.
   - `POST /api/v1/tasks/{slug}/events` `{"action":"complete|restart|needed-now","dedupeKey?"}` is the direct form
     from the ROADMAP, for devices that know their task. It's an implicit trigger with `system` attribution unless
     `"attribution":"credit-next-human"` is given.
2. **Webhook-in with HMAC**, for things that can't do OAuth client-credentials but can sign (Node-RED, a script on
   the Pi):
   - `POST /hooks/sensor/{source}`
   - Headers `X-Hackspace-Timestamp: <unix seconds>` and `X-Hackspace-Signature: sha256=<hex HMAC-SHA256(secret,
     timestamp + "." + body)>`
   - Reject clock skew over 5 minutes. Compare with `MessageDigest.isEqual`.
   - Replays are caught by the dedupe below. Secrets are per source, in config/env
     (`hackspace.sensors.webhook.sources.<name>.secret`), never in the DB.
   - Shelly scripts and Home Assistant templates **can't** compute an HMAC easily. That's why MQTT is the path for
     them.
3. **MQTT subscribe** (built-in `SensorSource` `mqtt`):
   - It reuses stream C's Paho dependency and the broker settings in `hackspace.events.mqtt.*`, with its own client
     id (`…-sensors-<instance>`), because a sink's client lifecycle shouldn't be tied to a source's.
   - Config:
     ```yaml
     hackspace.sensors.mqtt:
       enabled: true
       subscriptions:
         - topic: shellies/dishwasher/status/switch:0     # Shelly Gen2 publishes JSON with apower
           sensor: dishwasher-power
           detector: power-cycle          # built-in: on above 5 W for ≥ 10 min, then below 2 W for ≥ 2 min
           params: {on-watts: 5, off-watts: 2, min-on: 10m, settle: 2m, json-path: apower}
         - topic: hackspace/points/in/#   # generic: payload {"sensor","signal","dedupeKey?"}
           detector: passthrough
     ```
   - Built-in detectors are deliberately few: `passthrough`, `edge` (value crossing a threshold, with hold time)
     and `power-cycle`.
   - Anything cleverer goes in Home Assistant or ESPHome (they're good at it), which then publish a discrete event to
     `hackspace/points/in/...`.
4. **Home Assistant:** no dedicated plugin in v1. An HA automation does `mqtt.publish` to `hackspace/points/in/<sensor>`
   (HA already speaks MQTT), or a `rest_command` with a client-credentials token. An HA websocket plugin can come
   later through the SPI.

## The SPI (mirrors `EventSink`)

```java
package space.hackspace.points.spi;

/** A source of sensor signals (MQTT subscriber, GPIO poller, HA websocket...). */
public interface SensorSource {
    String name();                                            // e.g. "mqtt", used as the signal's source prefix
    default void start(SensorContext context) throws Exception {}   // start threads/connections here
    default void stop() {}
}

public interface SensorContext {
    String property(String key);                              // same resolution as SinkContext
    String instanceId();
    /** Thread-safe. Runs the trigger logic in its own DB transaction and returns what happened. Never throws. */
    SignalOutcome submit(SensorSignal signal);
}

public enum SignalOutcome { APPLIED, DEBOUNCED, DUPLICATE, NO_TRIGGER, IGNORED_DEAD_TIME, IGNORED_STALE, IGNORED_DISABLED, FAILED }
```

- Discovery is exactly as in stream C's `EventDispatcher`: Spring beans plus `ServiceLoader` plus jars in the plugin
  directory.
- At integration, pull C's `URLClassLoader` setup out into a small shared `PluginLoader`, so both SPIs read the same
  `hackspace.events.plugin-dir` (or rename it to `hackspace.plugin-dir`, keeping the old name as an alias).
- Sources start on `ApplicationReadyEvent`. A failing `start` disables only that source.
- Sources own their threads. `submit` is synchronous: one short transaction.
- The `SensorSignal` and `SignalOutcome` types live in `spi/`, so plugins depend only on that package.

## Debouncing and multi-instance dedupe

**Debounce** is per trigger: `debounce` (default 5 min). A signal within the window of the last *applied* signal is
`DEBOUNCED`. On top of that:
- `complete`/`restart` during the task's dead time is `IGNORED_DEAD_TIME`. Somebody just claimed it, so the door
  opening again is them.
- Signals with `observedAt` older than 1 hour are ignored. This covers retained-message replays after a reconnect.
- Signals with `observedAt` at or before the task's `lastDoneAt` are `IGNORED_STALE`, so a late signal can never move
  the timer backwards past a human claim. `complete`/`restart` apply `markDone(observedAt)` only when
  `observedAt > lastDoneAt`.
- **Minimum debounce is 60 s**, whatever the trigger says. A source whose messages carry no timestamp gets a
  local-clock `observedAt`, so instances compute different dedupe keys. Then only the debounce window keeps the
  instances from double-applying, and a floor makes that safe.

**Dedupe across instances:**
- Without shared subscriptions, every instance gets every MQTT message and runs the same deterministic detector, so
  each emits the same signal.
- We deliberately **don't** use `$share/...` subscriptions. They would spread a stateful detector's input across
  instances.
- Exactly one instance must act. That's the `task_alert` CAS pattern on a per-trigger state row:

```sql
update sensor_trigger_state
   set last_applied_at = :observedAt, last_dedupe_key = :key
 where trigger_id = :id
   and last_dedupe_key <> :key
   and (last_applied_at is null or last_applied_at <= :observedAt - :debounce)
```

- One row changes: this instance applies the action **in the same transaction** (task row lock, as in `claim`).
- Zero rows: `DUPLICATE` or `DEBOUNCED`.
- `dedupeKey` defaults to `source|sensor|signal|observedAt truncated to the second`. Detectors set `observedAt` from
  the message where it has a timestamp (Shelly payloads do), so all instances compute the same key. Otherwise they
  fall back to the local clock, and the 60 s minimum debounce does the dedupe.
- The first signal for a trigger inserts the state row in its own transaction, catching the duplicate-key error
  exactly as `TaskAlertScanner.insert` does.
- **Detector state is in memory per instance**, the one exception to "no in-memory state". It's acceptable because:
  - every instance sees the same stream, so they agree
  - a restart mid-cycle loses at most one cycle
  - the outcome is deduped in the DB anyway

  For anything that must never miss, do the detection on the device or in HA.

## Data model and Flyway

```sql
-- V50__sensors.sql
create table sensor_trigger (
    id              bigint generated by default as identity,
    task_id         bigint       not null,
    source          varchar(64)  not null,      -- "mqtt", "http:<client>", "hook:<name>", or a plugin's name()
    sensor_id       varchar(128) not null,
    signal          varchar(64)  not null,
    action          varchar(16)  not null,      -- COMPLETE | RESTART | NEEDED_NOW
    attribution     varchar(16)  not null,      -- SYSTEM | CREDIT_NEXT_HUMAN (COMPLETE only)
    credit_window_s bigint       default 1800 not null,
    debounce_s      bigint       default 300  not null,
    enabled         boolean      default true not null,
    primary key (id),
    constraint sensor_trigger_task_fk foreign key (task_id) references task (id)
);
create index sensor_trigger_route on sensor_trigger (source, sensor_id, signal);

create table sensor_trigger_state (
    trigger_id      bigint      not null,
    last_applied_at timestamp(6) with time zone,
    last_dedupe_key varchar(200) default '' not null,
    primary key (trigger_id),
    constraint sensor_trigger_state_fk foreign key (trigger_id) references sensor_trigger (id) on delete cascade
);

-- Audit / history of received signals (kept 30 days; idempotent daily delete on every instance).
create table sensor_signal (
    id          bigint generated by default as identity,
    task_id     bigint,
    trigger_id  bigint,
    source      varchar(64)  not null,
    sensor_id   varchar(128) not null,
    signal      varchar(64)  not null,
    observed_at timestamp(6) with time zone not null,
    received_at timestamp(6) with time zone not null,
    outcome     varchar(20)  not null,
    instance    varchar(64)  not null,
    primary key (id)
);
create index sensor_signal_task on sensor_signal (task_id, received_at);

alter table task add column pending_done_at timestamp(6) with time zone;  -- credit-next-human
alter table task add column pending_points  integer;
alter table task add column pending_until   timestamp(6) with time zone;
alter table task add column pending_source  varchar(200);
```

Only the instance that applied the signal writes the `sensor_signal` row for `APPLIED`. Losers don't write
`DUPLICATE` rows (that would be N rows per message). Unmatched signals (`NO_TRIGGER`) are logged at debug level and
counted in a metric, not stored.

## Events

- `restart` and system `complete` emit **`task.reset`** (new type). The JSON carries `{"source","sensor","signal"}`.
  The task snapshot shows the new cycle.
- Credit-next-human emits `task.reset` at signal time, and later a normal `task.claimed` when a human claims.
- `needed-now` emits `task.needed` (timer-pausing.md).
- The scanner's cycle identity is `lastDoneAt`, which `markDone` updates, so claimable/due/maxed work unchanged for
  the new cycle.
- Loop guard: the MQTT sink publishes to `hackspace/points/<event>/…`. Inbound subscriptions must never match
  that prefix. Check at startup, and refuse a subscription like `hackspace/points/#`. Use `hackspace/points/in/#`.

## API and UI changes

- `GET/PUT /api/v1/tasks/{slug}/triggers`: a JSON list of triggers (manage). Task JSON gains `pendingCredit`
  (`{"points","until","source"}` or null).
- `POST /api/v1/sensor-signals` and `POST /api/v1/tasks/{slug}/events` (sensor permission).
- `POST /hooks/sensor/{source}` (HMAC, no session, CSRF-exempt, in a separate filter chain like the API chain).
- `GET /api/v1/tasks/{slug}/signals?limit=20` (manage): recent signals with outcomes.
- UI:
  - the triggers textarea on the task form (parsed like `ExtraField`, with errors shown inline)
  - a "recent signals" card for managers
  - the pending-credit banner and button on the task page
  - a pending badge on the kiosk tile

## Security and permissions

- **Sensor permission:** new `Perm.SENSOR`.
  - **roles mode:** `hackspace.security.permissions.sensor: [points-sensor, SCOPE_points:sensor]`.
  - **UMA mode:** **don't** add a per-task UMA scope. That would mean re-registering every task resource and writing
    policies per task for robots. Instead, check sensor permission **from the token's scope in both modes**
    (`SCOPE_points:sensor` on a client-credentials token). Sensors are machines that the admin configures in the
    IdP. Per-task granularity buys little, and triggers already scope what a signal can touch.
- A sensor token can **only** submit signals. It can't claim, manage or read anything beyond the public reads. It
  never gets points.
- HMAC webhook: a per-source secret, a timestamp window, constant-time comparison and a body size limit (4 KB).
  Without a valid signature it gets 401 and nothing is logged beyond the source name, to avoid log spam from
  scanners.
- MQTT: broker credentials as in open-questions.md (d). Give the app's broker user an ACL that can only **read**
  the configured subscription topics and `hackspace/points/in/#`. Anyone who can publish to those topics can fire
  triggers, so the broker ACL *is* the authorisation for MQTT signals. Document this loudly.
- Credit-next-human: anyone with `claim` in the window can take it. That's accepted. The history shows who, and a
  manager can dismiss a pending credit or (later) undo a claim.

## Multi-instance and stateless

- HTTP and webhook signals arrive at exactly one instance. They still go through the same CAS, which handles client
  retries and duplicate deliveries.
- MQTT is covered above: every instance subscribes, DB CAS, deterministic dedupe keys, no shared subscriptions.
- MQTT session: `cleanSession=true` by default. A persistent session needs a client id that is stable across
  restarts, but the default id comes from `SinkContext.instanceId()`, which is unique per process, so every restart
  would leave an orphaned session queueing messages on the broker.
  - Operators who want short disconnects not to drop signals can set a stable per-instance
    `hackspace.sensors.mqtt.client-id` (e.g. from the pod name), which turns on `cleanSession=false`.
  - Duplicates from either mode are handled by dedupe.
- Pending-credit expiry is a CAS in the alert scanner's loop:
  `update task set pending_*=null where id=? and pending_until <= ? and pending_done_at = <old>`.

## Test plan

- Unit tests:
  - trigger-line parser
  - `power-cycle` and `edge` detectors fed recorded Shelly payloads (fixtures), including a power blip mid-cycle,
    a missing `apower`, and out-of-order messages
  - dedupe-key derivation
- `SensorService`:
  - each action
  - debounce
  - ignore during dead time
  - ignore disabled tasks
  - stale `observedAt` (older than 1 h, and at or before `lastDoneAt` after a human claim)
  - credit-next-human: claim inside the window takes the frozen pot and bypasses dead time; claim after the window
    gets the normal pot; dismiss
- **Multi-instance:** two `SensorService`s on one DB (as in `TaskAlertScannerTest`) submit the same signal
  concurrently 50 times. Exactly one `APPLIED`, one `task.reset` event and one `sensor_signal` row.
- Leaderboards, rank and `claims_total` are unchanged after system completions (the regression test that justifies
  "no system member").
- MockMvc:
  - sensor endpoints with a `SCOPE_points:sensor` JWT (accepted) and a member's token (403)
  - a sensor token trying to claim (403)
  - HMAC: good signature, bad signature, skewed timestamp, replayed body (duplicate), oversized body
  - triggers API needs manage
  - UMA mode: the sensor scope is accepted without a Keycloak decision
- MQTT integration (manual, or Testcontainers with mosquitto if CPU allows): two instances, a retained message
  replayed on reconnect is ignored, and the subscription loop guard refuses `hackspace/points/#`.
- Browser: pending-credit banner, claim it, celebration shows the frozen pot, signals card.

## Size estimate

**L**, about 5 agent-days:
- SPI, plugin loader refactor and `SensorService` with CAS (1.5)
- HTTP and HMAC endpoints (0.5)
- MQTT source and detectors (1.5)
- triggers UI and API, credit-next-human (1)
- tests (0.5 extra)

A first slice that's useful on its own is the HTTP endpoints, triggers and `system`/`needed-now` (**M**, 2 days).
MQTT and credit-next-human come after.

## Open questions for the humans

- **Default attribution for `complete`?** Recommend **credit-next-human with a 30-minute window**, falling back to
  system (no points). It rewards the person who actually did it and nudges them to scan the QR code.
- **A "system" member with 0 points, or no completion row?** Recommend **no completion row**. Fewer places to get
  wrong.
- **Per-task UMA scope for sensors, or a global token scope?** Recommend **a global `points:sensor` token scope in
  both modes**.
- **Triggers in the DB (manager UI), or YAML config?** Recommend **the DB**, because whoever sets up the Shelly
  shouldn't need a redeploy. Detector parameters for MQTT stay in config (they're infrastructure).
- **HMAC only, or also a static bearer "sensor key" for dumb devices?** Recommend **no static keys**. Dumb devices
  use MQTT, and scripts use HMAC or client-credentials.
- **Built-in detectors beyond passthrough, edge and power-cycle?** Recommend **no**. Push cleverness to
  HA/ESPHome.
- **Should a sensor be able to *verify* a human claim** (the ROADMAP's "verify a claim")? Recommend **park it**.
  Credit-next-human covers the fun version.
