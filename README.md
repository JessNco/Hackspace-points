# Hackspace Points

Semi-regular hackspace chores whose points **ramp up the longer they're left undone**.
It's Spring Boot 3.5 + JPA, with OAuth2/OIDC login, a bearer-token API, proper permissions,
and optionally Keycloak UMA if you're feeling silly.

- **Points:** each task has a **curve**. The points are `base × min(m(t), cap)`, where `s = time since last done ÷ interval`:
  - `LOGISTIC` (default for new tasks): an S-curve. It's near 0 after a claim, exactly `base` when due, and levels off at `cap × base`.
  - `LINEAR` (tasks created before curves existed): `m = s`.
  - `EXPONENTIAL`: jumps to `start × base` when dead time ends, then doubles every interval.
  - `STEP`: `m = floor(s)`, one step per interval.

  Whoever claims it takes the pot, and the timer resets. Claims run under a row lock, so two people can't both
  take the same pot. A server-rendered SVG on the task page and form shows the curve; `GET /fragments/curve`
  takes the form's fields and returns just the SVG, for live previews.
- **Dead time:** after a claim there are no points and no claims for a while (default about 12% of the interval;
  at least one minute is always enforced against double presses). The task page shows a disabled button with an
  "available in …" countdown. A claim inside dead time gets `409` on the API and a friendly message in the UI.
- **Celebration page:** a claim redirects to `/t/<slug>/done/<id>`. It shows the points, your total for the
  leaderboard season (`HACKSPACE_SEASON`, same numbers as `/leaderboard`), your rank and how it changed, and when the task is next claimable. Each member picks a style
  (confetti, calm, stats nerd) on `/me/settings`. The confetti is CSS-only and is hidden when you prefer reduced
  motion. To add a style, write one `CelebrationStyle` `@Component` plus `templates/celebrate/<id>.html`.
- **Joint claims:** the claimer can tick co-claimers. The pot is split equally and the claimer gets the remainder.
  Every participant gets their own completion row, so the leaderboards just work. Co-claimers must have made a
  claim of their own before. This is a stand-in for permission, since there's no token for them.
- **Extra data:** a task can ask for fields at claim time, one per line on the form:
  `Use by: date required due`, `Brand: choice(Tesco|Lidl)`, `Litres: number`, `Notes: text`.
  The values are shown on the task page, in its history and on the celebration page. A `due` date sets the next
  due time, so milk ramps up towards its use-by date.
- **Per-task URLs:** each task has a permanent URL, `/t/<slug>`, which works on a QR code stuck on the bin.
  Renaming a task never changes its URL.
- **Front page:** tasks sorted by current points, leaderboards (this season / all time) and recent activity.
  Leaderboards group by the IdP's `sub`, so renaming yourself doesn't split your score.
- **Seasons:** leaderboards reset every quarter (or month/year, `HACKSPACE_SEASON`), rolling over at local midnight
  in `HACKSPACE_TIMEZONE`. `/leaderboard` has a season selector, previous seasons' winners and all-time.
- **Kiosk:** `/kiosk` is a wall display: big tiles, most urgent first; overdue tiles turn red and show a QR code to
  scan and claim, maxed-out tiles pulse (not with reduced motion). Refreshes every 30 s (`?refresh=10..600`).
- **QR codes:** `/t/<slug>/qr.svg` per task, and `/qr` builds a printable A4 sheet (pick tasks, QR size, cards per
  page; dashed cut lines). Codes are black on white with a quiet zone, so they scan from any theme and on paper.
  QR codes and the calendar feed are only cacheable by the browser (`Cache-Control: private`), and not at all
  (`no-store`) when public-read is off.
- **Calendar:** `/calendar.ics` is an iCal feed with one event per task at its next due time (a `due` date field
  counts), plus a "claimable again" event while a task's configured dead time is running. Subscribe to it from
  your calendar app.

## Auth model

| Path | How you authenticate |
|---|---|
| `/`, `/t/**`, `/new` (HTML) | OIDC authorization-code login (session + CSRF). `GET /` and `GET /t/<slug>` are public unless `HACKSPACE_PUBLIC_READ=false`. |
| `/kiosk`, `/leaderboard`, `/qr`, `/t/<slug>/qr.svg`, `/calendar.ics` | Public with public-read, otherwise login (calendar apps can't log in, so the feed needs public-read). |
| `/fragments/**` (HTML snippets for htmx polling) | Same as the page they belong to: public with public-read, otherwise login. Never contain claim/edit controls. |
| `/api/v1/**` (JSON) | `Authorization: Bearer <JWT>` from the same issuer. Stateless; session cookies are ignored. |
| `/metrics` (Prometheus text) | Public when public-read, otherwise bearer JWT. |
| `/actuator/**` | Only on the management port (`MANAGEMENT_PORT`, loopback by default), no auth. |

Tokens are validated for issuer, signature and expiry, plus audience (`HACKSPACE_REQUIRED_AUDIENCE`,
default `hackspace-points`; set it empty to skip the audience check).

### Permissions

There are three permissions, enforced in the service layer for both the UI and the API (hiding buttons is just cosmetic):

| Permission | Allows |
|---|---|
| `claim` | claiming a task's points |
| `manage` | creating and editing tasks |
| `delete` | removing (archiving) tasks; earned points are kept |

**`roles` mode (default).** Permissions come from the token. Role and group names are read from
`realm_access.roles`, `resource_access.<client>.roles`, `roles` and `groups` (configurable), and token scopes count as
`SCOPE_<name>`. The mapping is in `application.yml`:

```yaml
hackspace.security.permissions:
  claim:  [points-claim, points-manage, points-admin, SCOPE_points:claim]
  manage: [points-manage, points-admin, SCOPE_points:manage]
  delete: [points-admin, SCOPE_points:delete]
```

So a Keycloak realm role, a group like `/members`, or a scope granted to a bot client all work. In the browser
flow, roles are read from the **access token**, because Keycloak doesn't put them in the ID token by default.
`GET /api/v1/me?task=<slug>` shows what the app thinks your token allows.

**`uma` mode (`HACKSPACE_AUTHZ_MODE=uma`).** Every decision is made by Keycloak Authorization Services:

- Each task is registered as a UMA resource `task:<slug>` (type `urn:hackspace-points:task`) with scopes
  `claim`, `manage` and `delete`. A static resource, `hackspace-points-tasks`, has scope `create` and guards new tasks.
- Resources are created and removed through the Protection API using the client's service account. Tasks that existed
  before UMA was switched on are registered at startup.
- Decisions use the uma-ticket grant with the user's own access token (`response_mode=permissions`).
- If Keycloak is unreachable, everything is denied (fail closed). Public reads keep working.
- You can write any policy you like in Keycloak (per-task user policies, groups, time-of-day "only during open
  hours"...) without touching the app. For example, give a visitor claim rights on just "Water the plants".

Client requirements for UMA: confidential client, *Authorization* enabled, *Service accounts* enabled with the
`uma_protection` client role, and policies/permissions for the scopes above. `dev/keycloak/hackspace-realm.json`
has a working example.

## Run it locally

```sh
# 1. Throwaway Keycloak with a dev realm (users alice/bob/carol/dave, password = username)
podman compose -f "$PWD/dev/compose.yaml" up -d   # or docker compose; http://localhost:8180 (admin/admin)

# 2. The app (Java 21)
mvn package
OIDC_CLIENT_SECRET=dev-only-not-a-secret java -jar target/hackspace-points-0.2.0.jar
# open http://localhost:8080   (add HACKSPACE_AUTHZ_MODE=uma for UMA mode)
```

Dev users: **alice** `points-claim`, **bob** `points-manage`, **carol** `points-admin`, **dave** nothing.
The dev realm has a fixed secret, plain HTTP and password grants enabled. Don't use it for real.

The app fetches the issuer's discovery document at startup, so start Keycloak first.

Tests: `mvn test` (no IdP needed).

## Frontend: htmx and PWA

The UI is server-rendered Thymeleaf with plain HTML forms and works **completely without JavaScript**. With JS,
[htmx](https://htmx.org) makes it dynamic:

- `hx-boost` on `<body>`: links and forms load via AJAX and swap the body; the server still answers with
  POST-redirect-GET, so the no-JS path is the same code. Login/logout opt out (they redirect to the IdP).
- The front-page task list and leaderboards, and a task's points block, poll their fragment endpoints
  (`/fragments/tasks`, `/fragments/leaderboards`, `/fragments/task/<slug>/points`) every 20 s. Without JS the
  front page has a 60 s `<meta refresh>` inside `<noscript>`.
- Delete asks with `hx-confirm`; without JS, "Remove task" opens a confirmation page (`GET /t/<slug>/delete`)
  whose form does the POST.
- CSRF: forms carry `_csrf`; `static/js/app.js` also sends it as `X-CSRF-TOKEN` on htmx requests.
- Sessions: an htmx request that needs a login (expired session) or fails CSRF gets `HX-Redirect` to the page
  the user is on (or the boosted link's URL), so the normal full-page login flow runs. A fragment URL is never
  stored as the post-login target.
- htmx's history snapshots are off (`historyCacheSize: 0`), so authenticated pages never land in localStorage.
- Pages that need a real page load are detected automatically: a boosted GET whose response isn't HTML, needs a
  stylesheet the current page lacks, has an active meta refresh or different `<body>` attributes (e.g. a kiosk or
  print page, an `.ics` download) becomes a normal navigation instead of a body swap.

htmx is vendored, no CDN: `static/js/htmx.min.js` is **htmx.org 2.0.11** from the npm tarball
(`https://registry.npmjs.org/htmx.org/-/htmx.org-2.0.11.tgz`, integrity
`sha512-Thx/WtpeOQqSrqBCw/A1cwGJGg4UrVa3+sW0GmrM3p4gJgO89ecH4qtbnyzDDWFvBTqjnIMCgELTNt636dtamA==`, verified),
`dist/htmx.min.js` sha256 `d6fdc75f204e6bdefa99b69bf1e6d4ac69b8a364f77929f45c13476b4000f717`. Licence alongside.

**Installable (PWA):** `/manifest.webmanifest`, icons in `static/icons/` (SVG; 192/512 PNG, normal and maskable;
the PNGs were rendered from the SVGs with headless Chromium), and a service worker `/sw.js`. The worker caches
**static assets only** (`/css`, `/js`, `/icons`, the manifest and `/offline.html`), network-first. Page
navigations always go to the network, with the offline page as fallback. It never stores pages, `/api/**` or
`/fragments/**`. Browsers only install over HTTPS (or `localhost`).

## Configuration

| Env var | Default | |
|---|---|---|
| `OIDC_ISSUER_URI` | `http://localhost:8180/realms/hackspace` | Same URL the browser uses, or `iss` validation fails |
| `OIDC_CLIENT_ID` / `OIDC_CLIENT_SECRET` | `hackspace-points` / – | Confidential client |
| `HACKSPACE_AUTHZ_MODE` | `roles` | `roles` or `uma` |
| `HACKSPACE_PUBLIC_READ` | `true` | Anonymous can view lists/task pages |
| `HACKSPACE_REQUIRED_AUDIENCE` | `hackspace-points` | Empty disables the audience check |
| `DATABASE_URL` / `DATABASE_USER` / `DATABASE_PASSWORD` | H2 file in `./data` | H2, PostgreSQL, MySQL or MariaDB: see [Databases](#databases) |
| `BIND_ADDRESS` / `PORT` | `127.0.0.1` / `8080` | Put it behind a TLS reverse proxy for real use |
| `SESSION_TIMEOUT` | `8h` | HTTP session idle timeout (sessions are stored in the database) |
| `HACKSPACE_TOKEN_REFRESH_SKEW` | `60s` | UMA mode: refresh the login access token this long before it expires |
| `MANAGEMENT_PORT` / `MANAGEMENT_ADDRESS` | `9190` / `127.0.0.1` | Actuator (all metrics, health, info). No auth there: keep it internal. `-1` disables it |
| `HACKSPACE_PLUGIN_DIR` | – | Directory of drop-in `EventSink` jars |
| `HACKSPACE_EVENTS_SCHEDULER` / `HACKSPACE_EVENTS_SCAN_INTERVAL` | `true` / `30s` | Time-based events (claimable/due/maxed) |
| `HACKSPACE_EVENTS_LOG` | `false` | Log every event as JSON |
| `HACKSPACE_MQTT_ENABLED` | `false` | MQTT sink. Also `HACKSPACE_MQTT_URI` (`tcp://localhost:1883`), `_USERNAME`, `_PASSWORD`, `_CLIENT_ID`, `_TOPIC_PREFIX` (`hackspace/points`), `_QOS` (`1`), `_RETAIN_STATE` (`false`) |
| `HACKSPACE_EVENTS_WEBHOOKS_<n>_URL` / `_FORMAT` / `_EVENTS` | – / `generic` | Webhooks; format `generic`, `discord` or `slack`; events = comma-separated types (empty = all) |
| `HACKSPACE_PUBLIC_BASE_URL` | – | Absolute base for QR codes and calendar links, e.g. `https://points.example.org`. Empty = from the request (X-Forwarded-* honoured). **Set it in production**: then a forged `X-Forwarded-Host` can't change QR/calendar links, and calendar UIDs don't depend on the hostname used |
| `HACKSPACE_SEASON` | `QUARTER` | Leaderboard season: `QUARTER` (2026-Q4), `MONTH` (2026-11) or `YEAR` (2026) |
| `HACKSPACE_TIMEZONE` | `Europe/London` | Seasons roll over at local midnight here; also wall-clock times ("claimable at 14:05"), kiosk clock and date fields |

## Databases

| Database | `DATABASE_URL` example | Tested with |
|---|---|---|
| H2 (default, file) | `jdbc:h2:file:./data/points;AUTO_SERVER=FALSE` | H2 2.3 (bundled); fine for one instance |
| PostgreSQL | `jdbc:postgresql://db:5432/points` | PostgreSQL 17 |
| MySQL | `jdbc:mysql://db:3306/points` | MySQL 8.4 LTS (8.4.13) |
| MariaDB | `jdbc:mariadb://db:3306/points` | MariaDB 11.4 LTS (11.4.14) |

All four drivers are bundled. The schema is managed by Flyway and checked by Hibernate (`ddl-auto: validate`) at
startup: create an empty database and a user that may create tables in it, and the app does the rest.

```sql
-- MySQL / MariaDB
create database points character set utf8mb4 collate utf8mb4_bin;
create user 'points'@'%' identified by 'change-me';
grant all on points.* to 'points'@'%';
```

MySQL and MariaDB notes:

- **Time zones.** Timestamps are `datetime(6)` columns holding UTC (Postgres and H2 use `timestamp with time zone`).
  The app tells the driver to work in UTC: `connectionTimeZone=UTC` unless the URL sets it, and for MariaDB
  Connector/J also `preserveInstants=true` unless the URL sets it (it defaults to false there, and then the connection
  time zone is ignored). See `db/UtcDriverTimeZone`. No URL parameters are needed, and the server's and JVM's time
  zones don't matter. Don't set a non-UTC `connectionTimeZone` or `preserveInstants=false`.
- **Text** is `utf8mb4` with the binary collation `utf8mb4_bin` (set per table by the migrations, whatever the database
  default), so emoji work and slugs and IdP subjects compare case-sensitively, as on PostgreSQL. One difference stays:
  `utf8mb4_bin` ignores trailing spaces when comparing.
- **MySQL 8 authentication.** No URL parameters were needed in testing (the `mysql:8.4` image enables TLS, which
  Connector/J uses by default). Untested: a server without TLS may refuse with "Public Key Retrieval is not allowed";
  then enable TLS, or add `allowPublicKeyRetrieval=true` on a trusted network only.
- **Use the matching driver**: `jdbc:mariadb:` for MariaDB, `jdbc:mysql:` for MySQL. (Both use the same migrations.)
- Flyway 11.7 (from Spring Boot 3.5) logs "Flyway upgrade recommended: MySQL 8.4 is newer than this version"
  (MariaDB: 11.4). The migrations are plain DDL and were run on both versions; the warning is harmless.
- The default isolation level is REPEATABLE READ (Postgres and H2: READ COMMITTED). Claims take a row lock
  (`select ... for update`), so concurrent claims are safe on all four (tested).

Migration layout (`src/main/resources/db`): `migration/` holds the scripts every database runs (V10, V12);
`vendor/{vendor}/` holds the ones with vendor-specific types (timestamps, identity columns, the Spring Session
tables). `h2` and `postgresql` share byte-identical copies (except Spring Session's V20), as do `mysql` and `mariadb`;
`MigrationLayoutTest` keeps the pairs in sync and version numbers unique.

Testing against MySQL or MariaDB: point the whole test suite at an empty database (the MySQL/MariaDB-only checks in
`db/ExternalDatabaseTest` switch on by themselves):

```bash
podman run -d --name hp-mysql -p 127.0.0.1:3306:3306 -e MYSQL_ROOT_PASSWORD=root -e MYSQL_DATABASE=points_test \
  -e MYSQL_USER=points -e MYSQL_PASSWORD=points docker.io/library/mysql:8.4
SPRING_DATASOURCE_URL=jdbc:mysql://127.0.0.1:3306/points_test SPRING_DATASOURCE_USERNAME=points \
  SPRING_DATASOURCE_PASSWORD=points mvn test -DargLine=-Duser.timezone=Asia/Kolkata
```

(`jdbc:mariadb://...` and `docker.io/library/mariadb:11.4` likewise. A non-UTC `user.timezone` proves the time zone
handling; two tests in `ClaimMechanicsTest` use the JVM's zone where the app uses `HACKSPACE_TIMEZONE`, so they fail
unless the JVM runs in Europe/London, on every database including H2.) Plain `mvn test` uses in-memory H2 and needs no containers.

## Running several instances

The backend is stateless, so any instance can serve any request:

- HTTP sessions live in the database (Spring Session JDBC, tables `spring_session*`), including the OAuth2 login
  tokens (access + refresh). A token refreshed by one instance is written back to the session and used by the others.
- Point every instance at the same PostgreSQL, MySQL or MariaDB database, put them behind any load balancer (no sticky sessions needed),
  and give each its own `MANAGEMENT_PORT` if they share a host.
- Time-based events are claimed in the database, so each one is emitted by exactly one instance.
- Per-instance caches (the UMA protection-API token, resource ids) are fine to keep.

## Events and notifications

Events, all with a JSON payload:

| Event | When |
|---|---|
| `task.created`, `task.updated`, `task.archived` | the task was added, edited or removed |
| `task.claimed` | someone claimed it (`participants` with their points, total `points`) |
| `task.claimable` | dead time is over, so it can be claimed again (only for tasks with a configured dead time) |
| `task.due` | the interval has elapsed (points reached the base value) |
| `task.maxed` | points reached the cap |

```json
{"id":"…uuid…","type":"task.claimed","occurredAt":"2026-12-09T02:01:49.256Z",
 "task":{"slug":"empty-the-bins","name":"Empty the bins","url":null,"points":0,"basePoints":15,"maxPoints":45,
         "dueRatio":0.0,"claimable":false,"claimableAt":"…","lastDoneAt":"…","intervalSeconds":360,"archived":false},
 "participants":[{"sub":"…","name":"alice","points":15}],"points":15}
```

`task.url` is set when `hackspace.public-base-url` is configured.

**Delivery.** Events are handed to the sinks *after the database transaction commits*, so nothing is sent for a
change that rolled back. Each sink has its own background thread and bounded queue: a slow, failing or unreachable
sink never slows down or breaks a request, and never affects the other sinks. Delivery is **at most once**: an event
is not retried if a sink fails (webhooks get one immediate retry on connection-level failures, not on HTTP error statuses or timeouts), and events still queued when the
process stops are lost. The time-based events come from a scheduler that runs on every instance. Each transition is
claimed with a compare-and-set `UPDATE` on `task_alert`, so exactly one instance emits it. Tasks are tracked from the
first scan that sees them, so levels a task had already reached are not announced (no alert flood on first deploy).
Delivery counts are in the `hackspace_events_delivered_total{sink,result}` metric on the management port.

**Built-in sinks** (all off by default):

- **MQTT** (Eclipse Paho): each event goes to `<prefix>/<event>/<slug>`, e.g. `hackspace/points/claimed/empty-the-bins`
  (`<event>` without the `task.` prefix), not retained. With `HACKSPACE_MQTT_RETAIN_STATE=true` the task's current
  state is also published retained to `<prefix>/state/<slug>` (cleared when the task is removed). The sink connects in
  the background and reconnects by itself; events published while disconnected are dropped.
- **Webhooks**: `generic` posts the event JSON; `discord` posts `{"content": "alice did **Empty the bins** for 15
  points"}`; `slack` posts `{"text": …}`. Filter with `events`. In YAML:
  ```yaml
  hackspace.events.webhooks:
    - url: https://discord.com/api/webhooks/…
      format: discord
      events: [task.claimed, task.maxed]
  ```
- **Log**: every event as JSON at INFO (logger `space.hackspace.points.events`).

### Writing a notification plugin

Implement `space.hackspace.points.spi.EventSink` (it only depends on the classes in `space.hackspace.points.spi`):

```java
package org.example;

public class MatrixSink implements EventSink {
    private String room;

    @Override public String name() { return "matrix"; }

    @Override public void start(SinkContext ctx) {          // optional; throwing disables the sink
        room = ctx.property("hackspace.events.matrix.room"); // or env HACKSPACE_EVENTS_MATRIX_ROOM
    }

    @Override public void deliver(PointsEvent e) throws Exception {
        // e.type(), e.task().name(), e.participants(), e.points(), e.json() ...
        // use timeouts; throwing just logs and drops this event for this sink
    }
}
```

Add `META-INF/services/space.hackspace.points.spi.EventSink` containing `org.example.MatrixSink`, compile against the
app's classes (`javac -cp target/classes` or `-cp target/hackspace-points-0.2.0.jar.original`; the repackaged Boot
jar itself doesn't work as a compile classpath), package it as a jar,
put it in `HACKSPACE_PLUGIN_DIR` and restart. The log shows `Event sink 'matrix' started`. Plugins need a public no-arg
constructor and run on their own thread. Inside the app (or a fork), any Spring bean implementing `EventSink` is picked up too.

## Metrics

- **Management port** (`MANAGEMENT_PORT`, default `9190` (not 9090, which Cockpit and Prometheus itself use), bound to `127.0.0.1`): `/actuator/prometheus` has
  everything (JVM, HTTP, DB pool, Spring Session, event delivery and the task metrics), plus `/actuator/health`,
  `/actuator/info` and `/actuator/metrics`. There's no auth on that port, so don't expose it publicly.
- **Public `GET /metrics`** on the main port has **only task-level metrics**. It's anonymous when public-read is on,
  otherwise it needs a bearer token (`401` without one):

  | Metric | |
  |---|---|
  | `hackspace_task_points{task}` | points a claim would earn now |
  | `hackspace_task_due_ratio{task}` | time since last done ÷ interval (1 = due) |
  | `hackspace_task_claimable{task}` | 1 if claimable now |
  | `hackspace_claims_total{task}` | claims of this task |
  | `hackspace_task_points_awarded_total{task}` | points awarded for this task |
  | `hackspace_points_awarded_total` | points awarded overall (including removed tasks) |

  The values come from the database (refreshed every 15s), so all instances report the same numbers and they survive
  restarts. When scraping several instances, aggregate with `max`, not `sum`.
- Actuator is no longer served on the main port. For load balancers there's a status-only health check at
  `GET /healthz` on the main port.
- If you set `MANAGEMENT_PORT` to the same value as `PORT`, actuator moves onto the main port (and its bind address;
  `MANAGEMENT_ADDRESS` is then ignored). There, `/actuator/health` stays public, and `/actuator/prometheus`,
  `/metrics` and `/info` need a bearer token with the `delete` (admin) permission.

## Roadmap

See [docs/ROADMAP.md](docs/ROADMAP.md) for the prioritised open items, decisions so far and hand-off notes.

## Known limitations

- In `roles` mode, a browser session keeps the permissions it had at login. Role changes in Keycloak apply on the next
  login. API tokens pick them up when they're reissued, and UMA mode asks Keycloak on every action.
- Renaming a task doesn't update the display name of its UMA resource in Keycloak. The resource name `task:<slug>`
  is stable, and that's what policies refer to.

## API (v1)

OpenAPI spec: `/api/v1/openapi.json`, interactive docs: `/api/docs`. Within v1 fields are only added; breaking changes go to `/api/v2`.

| | Permission |
|---|---|
| `GET /api/v1/tasks`, `GET /api/v1/tasks/{slug}`, `GET /api/v1/leaderboard?days=30` or `?season=2026-Q4` (or `current`) | public (if public-read) |
| `POST /api/v1/tasks` `{"name","description","amount","unit":"HOURS|DAYS|WEEKS","basePoints","cap"}`, optional `curve`, `deadTimeSeconds`, `steepness`, `startMultiplier`, `extraFields` (on `PUT`, left-out optional fields stay unchanged) | manage |
| `PUT /api/v1/tasks/{slug}` | manage |
| `DELETE /api/v1/tasks/{slug}` | delete |
| `POST /api/v1/tasks/{slug}/claim`, optional body `{"coClaimers":["bob"],"data":{"use-by":"2026-12-12"}}`; `409` during dead time | claim |
| `GET /api/v1/me[?task=slug]` | any authenticated |
