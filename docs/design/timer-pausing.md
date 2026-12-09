# Timer pausing, "needed now" and disabling a task

Status: design, P2. Flyway range `V70–V79`. Other docs depend on this one: sensors-spi.md (the `NEEDED_NOW`
action) and open-questions.md (f) (urgency).

## Problem

1. **Pause.** When the space is closed (Christmas, a move, a flood), timers keep ramping, so everyone comes back to
   a wall of maxed tasks and a points bonanza for whoever arrives first. Some tasks *should* keep running even then
   ("water the plants"), and milk's use-by date doesn't care that we're closed.
2. **Needed now.** Sometimes a task needs doing *now*, whatever its timer says: the bin is overflowing after a
   party, or the dishwasher finished (a sensor, see sensors-spi.md). It should jump to the top, alert on the kiosk,
   and be worth claiming.
3. **Disable.** A task that's temporarily irrelevant (the 3D printer is away for repair) should disappear from lists
   without being archived. Archiving is permanent: slug lookups 404 and the UMA resource is removed. Its QR code
   stays stuck on the machine, though, and should say something friendly.

## Key constraint from the code

Everything derives from `Task.lastDoneAt`:
- `Points.Ramp` takes `Duration.between(lastDoneAt, now)`.
- `dueRatio()`, `dueAt()` and `claimableAt()` use it.
- Stream C's `TaskAlertScanner` uses `cycle_start == lastDoneAt` as the identity of a cycle.
- Stream D's `CalendarController` uses `getLastDoneAt() + getInterval()`.

So **pausing must not shift `lastDoneAt`**. Shifting it would look like a new cycle to the scanner (it would
re-announce claimable/due/maxed), and it would make "last done" lie. Instead, track paused time and subtract it.

## User-visible behaviour

**Pause (global, scheduled or immediate)**
- A manager opens `/pauses`, enters "Closed for the holidays, 23 Dec → 2 Jan" (or "pause now", open-ended) and saves.
- While a pause is active:
  - Points and due ratios freeze at their current value.
  - The index and kiosk show a banner: "Timers paused until Thu 2 Jan: Closed for the holidays".
  - Paused task cards are greyed out, with "paused".
- **Claims still work** during a pause and award the frozen pot. The new cycle starts frozen at 0 and stays frozen
  until the pause ends. (Someone who pops in to empty the fridge gets credit.)
- Per task, `pausable` (default **true**). Tasks with `pausable=false` ("water the plants") keep ramping during
  global pauses.
- A cycle with a due date from an extra field (stream A's `dueOverrideAt`, e.g. milk use-by) **isn't paused**:
  the date is absolute.
- A manager can also pause a single task ("pause this task": the same mechanism, scoped to one task).

**Needed now**
- A "Needed now!" button on the task page (manage permission, see open questions), with an optional reason ("bin
  overflowing after the party"). Sensors can trigger it too.
- Effects until it's cleared:
  - The task sorts first on the index and the kiosk.
  - The kiosk tile flashes with a QR code (respecting `prefers-reduced-motion`).
  - It is **claimable immediately**, overriding the remaining dead time but keeping the 1-minute double-press floor.
  - Points are **at least base points**: the pot is `max(current, basePoints)`, or `maxPoints` if the task is set
    to `needed-boost: CAP`.
- It clears automatically on the next claim. It can also be cleared manually, or expire after an optional "until"
  (default 24 h, so a forgotten flag doesn't sit there for ever).
- If the task is paused, "needed now" overrides the pause for that cycle (someone has to do it now). A disabled
  task can't be flagged (409): switch it on first.

**Disable**
- "Switch off" on the task's edit page (manage), with an optional reason.
- A disabled task:
  - disappears from the index, kiosk, iCal, QR sheet, `/metrics` and the default API list
  - stays reachable at `/t/{slug}`, which shows "Switched off for now: 3D printer away for repair", with no claim
    button
  - refuses claims with a 409 (ProblemDetail `type …/task-disabled`) on the API
- Its timer is **paused** while disabled.
- "Switch on" resumes where it left off, with an optional "start from zero" checkbox.
- Managers see a collapsed "Switched off (2)" section at the bottom of the index.

## Model: effective (active) elapsed time

Each task stores:
- `paused_since`: when it last entered the paused state, or null
- `paused_seconds`: total paused time **within the current cycle**, reset to 0 by `markDone`

```
activeElapsed(now) = (now − lastDoneAt) − paused_seconds − (paused_since != null ? now − max(paused_since, lastDoneAt) : 0)
```

- `Task.ramp().points`, `dueRatio`, `dueAt`, `claimableAt` and the exponential's dead-time offset all switch from
  `Duration.between(lastDoneAt, now)` to `activeElapsed(now)`.
- `dueAt()` = `lastDoneAt + interval + paused_seconds` while running. While paused, it's the projected time if the
  pause has a known end (`paused_until + remaining`), and otherwise null.
  - `paused_until` is stored on the task by `syncPause`, so `Task` doesn't need to look up `pause_period`. It is the
    end of the global period when the task is paused only by a global pause with an `ends_at`, and null otherwise
    (open-ended, manual pause or disabled).
  - With overlapping periods, it's the latest `ends_at` among the active ones.
- `claimableAt()` likewise. **Dead time counts active time only**, which is consistent. With `MIN_DEAD_TIME`, the
  1-minute floor is always wall-clock, so double presses are still blocked.
- `Task` stays self-contained: no service lookups inside the entity, and every caller that goes through `Task`
  methods is correct automatically.

**Whether a task should be paused** is one function, re-evaluated whenever any of its inputs changes:

```
shouldPause = disabled || (!neededNow && (taskPaused || (globalPauseActive && pausable && dueOverrideAt == null)))
```

`TaskService.syncPause(task, now)`:
- if `shouldPause` and `paused_since == null`: set `paused_since = now`
- if `shouldPause`: (re)compute `paused_until` as above
- if `!shouldPause` and `paused_since != null`: `paused_seconds += now − max(paused_since, lastDoneAt)`, then
  `paused_since = null` and `paused_until = null`

It's called on:
- pause start and end (for all tasks, in one transaction)
- disable/enable
- task pause/unpause
- needed-now set and clear
- task create (a task created during a pause starts paused)
- claim (`markDone` resets `paused_seconds`, then `syncPause` sets `paused_since = now` if we're still paused)

## Data model and Flyway

```sql
-- V70__pausing.sql
alter table task add column pausable boolean default true not null;
alter table task add column paused boolean default false not null;           -- per-task manual pause
alter table task add column disabled boolean default false not null;
alter table task add column disabled_reason varchar(200);
alter table task add column paused_since timestamp(6) with time zone;        -- derived state, see syncPause
alter table task add column paused_seconds bigint default 0 not null;        -- within the current cycle
alter table task add column paused_until timestamp(6) with time zone;        -- known end of a global pause, for dueAt()
alter table task add column needed_at timestamp(6) with time zone;           -- null = not needed now
alter table task add column needed_until timestamp(6) with time zone;
alter table task add column needed_by varchar(255);                          -- sub, or "sensor:<source>"
alter table task add column needed_reason varchar(200);
alter table task add column needed_boost varchar(8) default 'BASE' not null; -- BASE | CAP

create table pause_period (
    id          bigint generated by default as identity,
    starts_at   timestamp(6) with time zone not null,
    ends_at     timestamp(6) with time zone,              -- null = until someone ends it
    reason      varchar(200) not null,
    state       varchar(8)   not null,                    -- PLANNED | ACTIVE | ENDED
    created_by  varchar(255) not null,
    created_at  timestamp(6) with time zone not null,
    primary key (id)
);
create index pause_period_state on pause_period (state, starts_at);
```

Overlapping periods are allowed. `globalPauseActive` = any row in state `ACTIVE`.

## Interactions

| Area | Behaviour |
|---|---|
| **Curves (A1)** | All four shapes take `activeElapsed`. The curve preview SVG is unaffected. STEP and EXPONENTIAL freeze mid-step. |
| **Dead time (A1)** | It counts active time. "Needed now" overrides it, down to the 1-minute floor. |
| **Due-date fields (A5)** | A cycle with `dueOverrideAt` ignores global pauses. A manual per-task pause or disable still pauses it (the manager asked for it). |
| **Alert scanner (C1, `task_alert`)** | The cycle identity is unchanged (`lastDoneAt`). `level()` reads the paused-aware `dueRatio`, so nothing fires during a pause, and transitions resume afterwards. The scanner only moves *up* within a cycle, and a pause never lowers the level, so no spurious events. `level()` must use the **unboosted** ratio, or setting "needed now" (boost CAP) would fire `task.due` + `task.maxed`. "Needed now" has its own event. The scanner skips disabled tasks (`findByArchivedFalse` → also `disabled = false`). Their `task_alert` row is kept, so re-enabling doesn't re-announce. |
| **Events** | New `task.needed` (set, carrying `neededReason`/`neededBy` in the JSON). Disable, enable, per-task pause and needed-cleared are `task.updated`. A global pause does **not** emit one event per task (that would flood MQTT with N messages). It emits nothing in v1; see open questions. |
| **iCal (D4)** | `CalendarController` must use `t.dueAt()` (paused-aware), not `lastDoneAt + interval`. A paused task with a known pause end gets its projected due time; open-ended paused and disabled tasks get no VEVENT. A "needed now" task gets an all-day event today titled "Needed now: …". |
| **Kiosk (D2)** | Pause banner. Needed tiles first (flashing with a QR code), then by urgency (see open-questions.md (f)). Paused tiles greyed with no QR code. Disabled tasks hidden. |
| **Metrics (C2)** | New gauges `hackspace_task_paused{task}` (0/1) and `hackspace_task_needed{task}` (0/1), plus `hackspace_paused` (global, 0/1). Points and due-ratio gauges show the frozen values. Disabled tasks drop out of the `MultiGauge` rows (series go stale, which Prometheus handles). The counters (`claims_total`, `points_awarded_total`) still include their history. |
| **Seasons (D3)** | Seasons are calendar ranges and don't move. A season that's mostly a closure just has fewer claims. |
| **Celebration (A3)** | "Next claimable in …" uses the paused-aware `claimableAt`. During a pause it says "after the pause" when there's no end date. |
| **Joint claims (A4)** | No change. The boosted pot is split as usual. |
| **htmx polling (B1)** | The polled fragments pick up the paused/needed state with no extra work. |

## API and UI changes

- `TaskForm` gains `pausable`, `paused`, `disabled`, `disabledReason` and `neededBoost` (null means default or
  unchanged, per A's convention).
- Task JSON gains `pausable`, `paused` (effective: true if it's frozen for any reason), `pauseReason` (`DISABLED`,
  `TASK`, `GLOBAL` or null), `disabled`, `disabledReason`, `neededNow`, `neededReason`, `neededUntil` and `dueAt`
  (nullable).
- `GET /api/v1/tasks`: whether to leave out disabled tasks by default is an open question (below), because it
  changes what an existing endpoint returns. `?includeDisabled=true` (manage) or `?includeDisabled=false` works
  either way.
- `POST /api/v1/tasks/{slug}/needed` `{"reason","until"}` and `DELETE /api/v1/tasks/{slug}/needed`.
- `GET /api/v1/pauses` (public under public-read: the banner is public anyway), `POST /api/v1/pauses`
  `{"startsAt","endsAt","reason"}` and `DELETE /api/v1/pauses/{id}` (ends an active pause now, or deletes a planned
  one).
- UI:
  - `/pauses` page: list, create and end.
  - Task edit gets `pausable`, "switch off" and needed-boost.
  - Task page gets the needed-now button, a reason field and a clear button.
  - Banner in `fragments :: header`. Stream B owns that file, so the edit there is one `th:replace`.

## Security and permissions

| Action | roles mode | uma mode |
|---|---|---|
| Set or clear needed-now on a task | `manage` (see open questions) | `manage` scope on `task:<slug>` |
| Disable/enable, per-task pause, `pausable`, boost | `manage` | `manage` on the task |
| Create, end or delete a global pause | `manage` roles list (global) | new scope **`pause`** on the existing static resource `hackspace-points-tasks` (one resource, so cheap to add; `UmaTaskRegistry` adds the scope at startup) |
| Needed-now from a sensor | sensor permission (sensors-spi.md) | same |
| View pauses and banner | public under public-read | same |

A disabled task is still readable at `/t/{slug}` with the same read rules as before. Disabling isn't a secrecy
feature.

## Multi-instance and stateless

- **Scheduled pauses** need someone to flip `PLANNED → ACTIVE → ENDED` at the right time. The scheduler (on every
  instance, with the alert scanner's cadence) claims each flip with CAS:
  `update pause_period set state='ACTIVE' where id=? and state='PLANNED' and starts_at <= ?`. Only the instance
  whose update hits one row runs `syncPause` over all tasks, **in the same transaction**. So all tasks change
  together or not at all.
- Flips are applied at the period's own `starts_at`/`ends_at`, not at scan time: `syncPause(task, period.startsAt)`.
  A 30-second scan lag doesn't leak 30 seconds of ramp.
- Needed-now expiry works the same way: `update task set needed_at=null … where id=? and needed_until <= ? and
  needed_at = <old>`, plus `syncPause`.
- Claims already take a pessimistic row lock on the task. `syncPause` for a single task runs under the same lock.
  Bulk syncs touch every task row. They take row locks in id order to avoid deadlocks with concurrent claims, and
  `@Version` makes stale writers retry.
- No in-memory pause state. Every instance reads `task.paused_since` and the pause tables.

## Test plan

- `Task` unit tests with a fixed clock:
  - each curve frozen during a pause, including the exponential offset
  - dead time spanning a pause
  - `MIN_DEAD_TIME` still wall-clock
  - claim during a pause gives a frozen pot, and the next cycle starts frozen at 0
  - pause end resumes the ramp exactly where it stopped
  - `dueOverrideAt` cycles ignore global pauses
  - `pausable=false` tasks ignore global pauses
  - overlapping pauses
- `syncPause` truth table over (disabled, taskPaused, global, pausable, dueOverride, neededNow).
- Scanner tests:
  - no events during a pause
  - transitions after resume
  - needed-now with boost CAP fires `task.needed` only (no `task.due`/`task.maxed`)
  - re-enabling a disabled task doesn't re-announce
- Scheduler CAS: two scanner instances against one DB (as in `TaskAlertScannerTest`), with exactly one flip per
  period; the flip is applied at `starts_at`, not at scan time.
- MockMvc:
  - claim on a disabled task gives 409 with a ProblemDetail
  - `/t/{slug}` for a disabled task shows the friendly page
  - API list excludes disabled
  - needed-now endpoints with the right and wrong permissions
  - pause endpoints in roles mode
  - UMA-mode tests for `pause` and `manage`
- iCal: paused task with an end date gets its projected VEVENT; open-ended and disabled tasks get none; needed now
  gets an all-day event.
- Metrics: paused and needed gauges; disabled tasks drop out.
- Browser: pause banner on index and kiosk, needed tile first and flashing (and static under reduced motion), JS on
  and off.

## Size estimate

**M**, about 3 agent-days:
- the `Task` model and `syncPause` (1 day, with tests)
- the scheduler and API (0.5)
- UI, kiosk and iCal (1)
- metrics, events and UMA scope (0.5)

## Open questions for the humans

- **Who may press "needed now"?** Recommend **manage only** to start, because it raises points and self-dealing
  is the obvious game. If members want it, add a "flag it" variant for `claim` holders that alerts the kiosk
  **without** the points boost.
- **Boost size: at least base points, or straight to the cap?** Recommend **at least base** by default, with
  `CAP` as a per-task option.
- **Do claims work during a pause?** Recommend **yes, at the frozen pot.**
- **Does dead time pause too?** Recommend **yes** (active time), with the 1-minute floor still wall-clock.
- **Do milk-style due dates (`dueOverrideAt`) pause?** Recommend **no**. A date is a date.
- **Re-enabling a disabled task: resume or start from zero?** Recommend **resume**, with a "start from zero"
  checkbox.
- **Events for a global pause?** Recommend **none in v1**. If someone wants "space closed" on MQTT, add a
  `space.paused`/`space.resumed` event once `PointsEvent` allows a null task (a small SPI change, and a v2-ish
  decision for plugins).
- **Needed-now auto-expiry default?** Recommend **24 hours**.
- **Should `GET /api/v1/tasks` hide disabled tasks by default?** Hiding them changes the response of an existing v1
  endpoint, which the contract rule ("only add fields") arguably forbids. The alternative is to include them, with
  `"disabled": true`, and let clients filter. Recommend **hide by default**: "disabled" didn't exist before, so no
  current client can depend on seeing disabled tasks, and a client that doesn't know the new field would otherwise
  show switched-off tasks as claimable. If you read the contract strictly, include them instead and add
  `?includeDisabled=false`.
