# P2 design notes

Design documents for the P2 items in [../ROADMAP.md](../ROADMAP.md). They were written on 2026-12-09, against
`master` (P0) plus the unmerged branches `stream-a` (curves, dead time, members, celebration, joint claims, extra
data), `stream-b` (htmx, PWA), `stream-c` (stateless sessions, EventSink, task_alert scanner, metrics) and `stream-d`
(QR, kiosk, seasons, iCal). They assume those four branches have been merged.

| Doc | Topic |
|---|---|
| [image-uploads.md](image-uploads.md) | Task photos and proof-of-claim photos |
| [sensors-spi.md](sensors-spi.md) | Sensor plugins that complete tasks, restart a cycle or flag "needed now" |
| [streaks-badges.md](streaks-badges.md) | Streaks and badges |
| [timer-pausing.md](timer-pausing.md) | Pausing timers, "needed now", disabling a task |
| [open-questions.md](open-questions.md) | Recommendations for the open questions the streams raised |

## Conventions shared by all the designs

- **Flyway numbers:** streams A, C and D used V10–V39. These designs reserve image uploads `V40–V49`, sensors
  `V50–V59`, streaks/badges `V60–V69`, timer pausing `V70–V79` and open questions `V80–V89`. Renumber at
  integration if needed. Binary or vendor-specific DDL goes in `db/vendor/{h2,postgresql}/`, following stream C's
  `V20__spring_session.sql`.
- **API:** `/api/v1` is additive only. New fields on `TaskForm` follow stream A's convention: on create, null means
  "default"; on `PUT`, null means "unchanged".
- **Permissions:** every check goes through `TaskAuthz` in the service layer, in `roles` mode **and** `uma` mode.
  New per-task UMA scopes mean re-registering existing resources. These designs avoid that unless they say otherwise.
- **Stateless:** no in-memory state that changes behaviour between instances. Time-based or "exactly once" work
  claims its transition with a compare-and-set `UPDATE`, as stream C's `task_alert` does.
- **Events:** new event types are constants in `PointsEvent`, published through `TaskEvents` inside the
  transaction. They keep the `task.<name>` form, because `shortType()` and the MQTT topic
  `hackspace/points/<event>/<slug>` depend on it.
- **One time zone:** stream A reads `hackspace.time-zone` (`LocalZone`) and stream D reads `hackspace.timezone`
  (`SeasonService`). Merge them into one property at integration. Night-owl badges, day streaks and pause schedules
  all need it.
