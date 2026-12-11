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
  A task also stays locked until it's worth **at least 1 point**, so nobody can claim it for nothing and reset its
  timer (on the S-curve that's a while after dead time; a `STEP` task waits a full interval).
- **New tasks:** the form asks when the task was last done. *Just now* starts it at 0 points like a fresh claim;
  *Not yet* starts it due, worth its base points and claimable straight away (`"startDue": true` on the API).
- **Celebration page:** a claim redirects to `/t/<slug>/done/<id>`. It shows the points, your total for the
  leaderboard season (`HACKSPACE_SEASON`, same numbers as `/leaderboard`), your rank and how it changed, and when the task is next claimable. Each member picks a style
  (confetti, calm, stats nerd) on `/me/settings`. The confetti is CSS-only and is hidden when you prefer reduced
  motion. To add a style, write one `CelebrationStyle` `@Component` plus `templates/celebrate/<id>.html`.
- **Long-running tasks** (e.g. "Wash tea towels"): set the task type to *Long-running* with a time to finish
  (say 7 days). Instead of "I did it!" there's **Pick it up**: that locks in the task's current points and stops
  anyone else claiming or picking it up. The holder presses **Done!** when finished and gets the locked-in points
  (holding a task longer never earns more). If it isn't done in time it's released automatically; the holder, task
  managers and admins can also release it early. A release leaves the points timer alone: the task carries on from
  when it was last actually done. Picking up needs the `claim` permission and the task to be claimable.
- **One-off tasks** (rare, not time-sensitive jobs): set *Schedule* to *One-off*. A one-off is worth exactly its base
  points, with no ramp, cap, curve, dead time or calendar entry. Once claimed it drops off the task list, kiosk and QR
  sheet (its permanent link still works) and waits on the **One-offs** page (header link for task managers, `/one-offs`), where a manager
  can **Renew** it to put it back up for grabs. A one-off can also be long-running (pick it up, then mark it done).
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
- **Live updates.** The front-page task list and leaderboards, and a task's points block, re-render from their
  fragment endpoints (`/fragments/tasks`, `/fragments/leaderboards`, `/fragments/task/<slug>/points`) as soon as
  an event arrives on the server-sent event stream `GET /events` (htmx SSE extension, `hx-ext="sse"`,
  `hx-trigger="sse:task.claimed delay:200ms, ..."`). The kiosk and the current season's leaderboard re-render
  their boards the same way (the kiosk keeps its 30 s meta refresh). A claim on any instance shows up on every
  open page within about a second (see [Live updates](#live-updates-server-sent-events)).
- They also still poll every 20 s as a fallback; while the stream is open `app.js` lets only every third poll
  through, and after the stream recovers from an error it re-polls everything once (`hp:resync`). Without JS the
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
`static/js/htmx-ext-sse.min.js` is **htmx-ext-sse 2.2.4** (`https://registry.npmjs.org/htmx-ext-sse/-/htmx-ext-sse-2.2.4.tgz`,
for htmx 2.x), its `dist/sse.min.js` (sha256 `98a46496de0c3605fbffdce9167ba427bdd9553184f83f149c261891a92c0136`)
with a one-line banner comment added; licence (0BSD) in `htmx-ext-sse.LICENSE.txt`.

**Installable (PWA):** `/manifest.webmanifest`, icons in `static/icons/` (SVG; 192/512 PNG, normal and maskable;
the PNGs were rendered from the SVGs with headless Chromium), and a service worker `/sw.js`. The worker caches
**static assets only** (`/css`, `/js`, `/icons`, the manifest and `/offline.html`), network-first. Page
navigations always go to the network, with the offline page as fallback. It never stores pages, `/api/**`,
`/fragments/**` or the `/events` stream (not on the allowlist, so the worker leaves it to the browser). Browsers only install over HTTPS (or `localhost`).

### Screens and roles (development requirement)

Every page must work well on **both mobile and desktop**, for **every role**: admin, task manager and member
(plus anonymous visitors under public-read). When adding or changing a page, check it at phone width (~375 px) and
desktop width, logged in as each role that can see it (dev realm: **dave** member without claim, **alice** member,
**bob** task manager, **carol** admin), including the controls only some roles get (edit, release, renew, delete).

The **kiosk wall display** (`/kiosk`) is the exception: it's a fixed wall screen and doesn't need mobile or
per-role consideration.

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
| `HACKSPACE_EVENTS_SCHEDULER` / `HACKSPACE_EVENTS_SCAN_INTERVAL` | `true` / `30s` | Time-based events (claimable/due/maxed, automatic releases) |
| `HACKSPACE_EVENTS_LOG` | `false` | Log every event as JSON |
| `HACKSPACE_EVENTS_BROADCAST` | `local` | Live-update transport between instances: `local` (one instance), `jdbc` (any database, polled), `postgres` (LISTEN/NOTIFY). See [Live updates](#live-updates-server-sent-events) |
| `HACKSPACE_EVENTS_BROADCAST_POLL` | `1s` | `jdbc`: how often each instance reads new live updates (`postgres`: fallback re-read every 5×) |
| `HACKSPACE_EVENTS_POLL_INTERVAL` / `HACKSPACE_EVENTS_MAX_ATTEMPTS` | `1s` / `8` | Event delivery to sinks: outbox poll interval; attempts per event and sink before giving up |
| `HACKSPACE_EVENTS_REGION` | `hackspace-points` | Rows of this app in `INT_CHANNEL_MESSAGE`; must be the same on every instance |
| `HACKSPACE_SSE_ENABLED` / `HACKSPACE_SSE_MAX_CLIENTS` | `true` / `500` | Server-sent event streams `/events` and `/api/v1/events`; open streams per instance (more get 503) |
| `HACKSPACE_MQTT_ENABLED` | `false` | MQTT sink. Also `HACKSPACE_MQTT_URI` (`tcp://localhost:1883`), `_USERNAME`, `_PASSWORD`, `_CLIENT_ID`, `_TOPIC_PREFIX` (`hackspace/points`), `_QOS` (`1`), `_RETAIN_STATE` (`false`) |
| `HACKSPACE_EVENTS_WEBHOOKS_<n>_URL` / `_FORMAT` / `_EVENTS` | – / `generic` | Webhooks; format `generic`, `discord` or `slack`; events = comma-separated types (empty = all) |
| `HACKSPACE_PUBLIC_BASE_URL` | – | Absolute base for QR codes and calendar links, e.g. `https://points.example.org`. Empty = from the request (X-Forwarded-* honoured). **Set it in production**: then a forged `X-Forwarded-Host` can't change QR/calendar links, and calendar UIDs don't depend on the hostname used |
| `HACKSPACE_SEASON` | `QUARTER` | Leaderboard season: `QUARTER` (2026-Q4), `MONTH` (2026-11) or `YEAR` (2026) |
| `HACKSPACE_TIMEZONE` | `Europe/London` | Seasons roll over at local midnight here; also wall-clock times ("claimable at 14:05"), kiosk clock and date fields |

## Databases

| Database | `DATABASE_URL` example | Tested with |
|---|---|---|
| H2 (default, file) | `jdbc:h2:file:./data/points;AUTO_SERVER=FALSE;DB_CLOSE_ON_EXIT=FALSE` | H2 2.3 (bundled); fine for one instance |
| PostgreSQL | `jdbc:postgresql://db:5432/points` | PostgreSQL 17 |
| MySQL | `jdbc:mysql://db:3306/points` | MySQL 8.4 LTS (8.4.13) |
| MariaDB | `jdbc:mariadb://db:3306/points` | MariaDB 11.4 LTS (11.4.14) |

Keep `DB_CLOSE_ON_EXIT=FALSE` in your own H2 URLs: otherwise H2 closes the database from its own JVM shutdown hook
while the app is still finishing requests (open live-update streams end with one more request each), which logs
"Database is already closed" errors on every stop.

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
- Events go through a transactional outbox in the database; whichever instance polls first delivers each one to
  the sinks (see [Events](#events-and-notifications)). Configure the **same sinks on every instance**: an instance
  fans out the events it picks up to the sinks *it* has.
- Live updates (SSE) need a shared transport: set `HACKSPACE_EVENTS_BROADCAST=postgres` on PostgreSQL or `jdbc` on
  MySQL/MariaDB (the default `local` only reaches browsers connected to the instance that made the change). Clocks
  should be NTP-synced (the `jdbc` reader tolerates 10 s of skew).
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
| `task.started` | a long-running task was picked up (`participants`: the holder; `points`: what they'll get when done) |
| `task.renewed` | a task manager renewed a claimed one-off, so it's up for grabs again |
| `task.released` | a picked-up task was given back unfinished (`participants`: who had it): by hand, or by the scheduler once the hold time has passed (within one scan interval, `HACKSPACE_EVENTS_SCAN_INTERVAL`; exactly once across instances) |

```json
{"id":"…uuid…","type":"task.claimed","occurredAt":"2026-12-09T02:01:49.256Z",
 "task":{"slug":"empty-the-bins","name":"Empty the bins","url":null,"points":0,"basePoints":15,"maxPoints":45,
         "dueRatio":0.0,"claimable":false,"claimableAt":"…","lastDoneAt":"…","intervalSeconds":360,"archived":false},
 "participants":[{"sub":"…","name":"alice","points":15}],"points":15}
```

`task.url` is set when `hackspace.public-base-url` is configured.

**Delivery: transactional outbox, at least once.** All event traffic goes through
[Spring Integration](https://docs.spring.io/spring-integration/reference/) channels backed by its
`INT_CHANNEL_MESSAGE` table (Flyway `V22`):

1. **`events.delivery`** (JDBC queue, the outbox). The event is written *in the same transaction* as the claim or
   task change. A rollback writes nothing; a commit can't lose it, even if the process dies right after.
2. **Fan-out.** Any instance polls the outbox (every `1s`) and, in one transaction, copies each event into one queue
   per sink, `events.sink.<name>`.
3. **Delivery.** Every instance polls every sink's queue on a thread of its own and calls `deliver` *inside the
   poll's transaction*: the message is only removed when `deliver` returns. Polling uses
   `SELECT … FOR UPDATE SKIP LOCKED` (PostgreSQL, MySQL 8, MariaDB 10.6+), so instances compete for messages
   without blocking each other and each event reaches each sink once, unless a delivery fails or an instance dies
   mid-delivery (then it is delivered again). Poll transactions run at READ COMMITTED so a slow sink never holds
   locks that would delay a claim (tested on MySQL).
4. **Per-sink retries.** If `deliver` throws, only that sink's copy is re-queued (at the back, attempt + 1) and the
   sink pauses on this instance (5 s, doubling up to 5 min while it keeps failing). Other sinks are not affected and
   **never get an event twice because another sink failed**. Each configured webhook is its own sink
   (`webhook-<8 hex of the URL's SHA-256>`, logged at startup) for the same reason. After 8 attempts
   (`HACKSPACE_EVENTS_MAX_ATTEMPTS`) the event is given up for that sink (WARN). Undeliverable messages older than
   7 days (e.g. for a sink no instance has any more) are deleted.
5. **Live updates**: `events.broadcast`, see below.

So **sinks must tolerate duplicates**: de-duplicate on the event `id` (a UUID) if it matters. Ordering per sink is
best effort (FIFO on one instance; retries and several instances can reorder). On H2 (single instance) the same
queues are used without row locks. The time-based events come from a scheduler that runs on every instance. Each
transition is claimed with a compare-and-set `UPDATE` on `task_alert`, so exactly one instance emits it, and the
event is written to the outbox in that same transaction. Tasks are tracked from the first scan that sees them, so
levels a task had already reached are not announced (no alert flood on first deploy).
Delivery counts are in the `hackspace_events_delivered_total{sink,result="ok|retry|failed"}` metric on the
management port.

**Built-in sinks** (all off by default):

- **MQTT** (Eclipse Paho): each event goes to `<prefix>/<event>/<slug>`, e.g. `hackspace/points/claimed/empty-the-bins`
  (`<event>` without the `task.` prefix), not retained. With `HACKSPACE_MQTT_RETAIN_STATE=true` the task's current
  state is also published retained to `<prefix>/state/<slug>` (cleared when the task is removed). The sink connects in
  the background and reconnects by itself; events that arrive while it is disconnected fail and are retried.
- **Webhooks**: `generic` posts the event JSON; `discord` posts `{"content": "alice did **Empty the bins** for 15
  points"}`; `slack` posts `{"text": …}`. Filter with `events`. In YAML:
  ```yaml
  hackspace.events.webhooks:
    - url: https://discord.com/api/webhooks/…
      format: discord
      events: [task.claimed, task.maxed]
  ```
- **Log**: every event as JSON at INFO (logger `space.hackspace.points.events`).

### Live updates (server-sent events)

`GET /events` (for the pages) and `GET /api/v1/events` (API clients; in the OpenAPI spec) stream every event as
[server-sent events](https://html.spec.whatwg.org/multipage/server-sent-events.html):

```
id: 6f1c…
event: task.claimed
data: {"id":"6f1c…","type":"task.claimed","occurredAt":"…","task":{"slug":"empty-the-bins",…},"participants":[{"name":"alice","points":15}],"points":15}
```

- **Access** mirrors the pages and the read API: anonymous under public-read; otherwise a login session (`/events`,
  `401` without one, no login redirect) or a bearer token (`/api/v1/events`). The payload is the event JSON
  **without the participants' `sub`** (IdP ids the pages never show).
- A `: hb` comment every 25 s keeps proxies from closing idle streams; streams end after 30 min and browsers
  reconnect (`retry: 5000`). At most 500 streams per instance (`503` beyond). Behind nginx, `X-Accel-Buffering: no`
  is sent; turn proxy buffering off for `/events` with other proxies.
- **Best effort**: a missed live update only delays the page until the next event or fallback poll; reconnecting
  pages re-poll. API clients should re-read `/api/v1/tasks` after a reconnect.
- **Between instances** the events travel through the `events.broadcast` channel, transport set by
  `HACKSPACE_EVENTS_BROADCAST`:
  - `local` (default): in memory, for a single instance (H2).
  - `jdbc`: each event is also written to `INT_CHANNEL_MESSAGE` (in the publishing transaction); every instance reads
    new rows every second with a non-destructive query (its own cursor, re-reading a 10 s look-back window and
    de-duplicating by id, so rows committed out of order are not missed) and pushes them to its streams. Rows are
    deleted after 5 minutes. Works on every database; about 1–2 s latency.
  - `postgres`: the same rows, but the `V22` trigger sends `NOTIFY` on every insert and each instance `LISTEN`s, so
    updates arrive at once (polling every 5 s only as a fallback). The LISTEN connection is opened outside the
    connection pool (a dedicated JDBC connection from the same `DATABASE_URL`/user, kept for the app's lifetime and
    re-opened if it breaks), so give the database user one extra connection per instance.
  - MQTT as a transport is not implemented (possible future work: the MQTT sink already talks to a broker).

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
        // use timeouts; throwing means "retry later" (at least once: dedupe on e.id() if it matters)
    }
}
```

Add `META-INF/services/space.hackspace.points.spi.EventSink` containing `org.example.MatrixSink`, compile against the
app's classes (`javac -cp target/classes` or `-cp target/hackspace-points-0.2.0.jar.original`; the repackaged Boot
jar itself doesn't work as a compile classpath), package it as a jar,
put it in `HACKSPACE_PLUGIN_DIR` and restart. The log shows `Event sink 'matrix' started`. Plugins need a public no-arg
constructor; each sink is polled on a thread of its own, and a sink's `deliver` runs inside a database transaction,
so return within seconds (the transaction holds a pooled connection meanwhile). Inside the app (or a fork), any Spring bean implementing `EventSink` is picked up too.

## Metrics

- **Management port** (`MANAGEMENT_PORT`, default `9190` (not 9090, which Cockpit and Prometheus itself use), bound to `127.0.0.1`): `/actuator/prometheus` has
  everything (JVM, HTTP, DB pool, Spring Session, event delivery `hackspace_events_delivered_total{sink,result}`, open
  SSE streams `hackspace_sse_clients` and the task metrics), plus `/actuator/health`,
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
| `GET /api/v1/tasks` (claimed one-offs left out; `?spent=true` lists only those), `GET /api/v1/tasks/{slug}`, `GET /api/v1/leaderboard?days=30` or `?season=2026-Q4` (or `current`) | public (if public-read) |
| `POST /api/v1/tasks` `{"name","description","amount","unit":"HOURS|DAYS|WEEKS","basePoints","cap"}`, optional `curve`, `deadTimeSeconds`, `steepness`, `startMultiplier`, `extraFields`, `holdSeconds` (long-running: time to finish; 0 = one-step), `oneOff`, `startDue` (create only; on `PUT`, left-out optional fields stay unchanged) | manage |
| `PUT /api/v1/tasks/{slug}` | manage |
| `DELETE /api/v1/tasks/{slug}` | delete |
| `POST /api/v1/tasks/{slug}/claim`, optional body `{"coClaimers":["bob"],"data":{"use-by":"2026-12-12"}}`; `409` during dead time. Long-running tasks: only their holder, for the locked-in points (`409` otherwise) | claim |
| `POST /api/v1/tasks/{slug}/pick-up` (long-running tasks; `409` if someone has it or it isn't claimable) | claim |
| `POST /api/v1/tasks/{slug}/release` (`409` if nobody has it) | the holder, or manage / delete |
| `POST /api/v1/tasks/{slug}/renew`: put a claimed one-off back up for grabs (`409` if it already is, `400` if not a one-off) | manage |
| `GET /api/v1/me[?task=slug]` | any authenticated |
| `GET /api/v1/events`: live event stream (server-sent events, see [Live updates](#live-updates-server-sent-events)) | public (if public-read), else any authenticated |
