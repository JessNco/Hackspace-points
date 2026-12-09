# Hackspace Points: roadmap and open items

This is the hand-off for the next (multi-agent) session. Priorities: **P0** = do first, since it unblocks or touches
everything. **P1** = agreed and wanted next. **P2** = agreed but later. **Parked** = written down on purpose and not
scheduled. **Q** = open question for the humans: make a sensible default, note it, and don't block on it.

## State at hand-off (2026-12-09)

- Code lives on branch **`hackspace-points`** (8 commits). **`master` is empty.** To bring it over:
  `git -C /opt/malvm/hackspace-points merge --ff-only hackspace-points`. This should fast-forward the unborn branch,
  but it hasn't been tested. Afterwards the old worktree at `.claude/worktrees/hackspace-points` can be removed with
  `git worktree remove`. There's no remote.
- Stack: Spring Boot 3.5.7, Java 21, Maven, JPA (H2 file by default, Postgres driver included but untested),
  Thymeleaf (no JS framework), Spring Security (OIDC login for the UI, JWT resource server for `/api/**`).
- Authorization has two modes behind `TaskAuthz`: `roles` (token roles/groups/scopes → claim/manage/delete) and `uma`
  (Keycloak Authorization Services; hand-rolled client in `security/uma/KeycloakUmaClient`).
- Points: linear ramp with a cap (`domain/Points.java`). There's no dead time yet. (Stream A has since added curves and dead time; see below.)
- Light/dark themes are done. They follow the OS, with an Auto/Light/Dark toggle in the header (`static/js/theme.js`).
- Tests: `mvn test` (20 tests, no IdP needed). Browser e2e: `dev/e2e/` (headless Chromium over CDP, 37 checks,
  needs the dev Keycloak and the app running with an empty DB). Dev Keycloak: `podman compose -f "$PWD/dev/compose.yaml" up -d`.

### Gotchas the next session will hit

- The app does OIDC discovery **at startup**: start Keycloak first, or the app exits.
- MockMvc `oidcLogin()`/`jwt()` inject authorities directly. They bypass `ClaimsAuthorityMapper` and the API/browser
  chain separation, so check those against the real Keycloak (see `dev/e2e`).
- Keycloak realm import rejects unknown JSON fields (e.g. `_comment`).
- `podman compose -f dev/compose.yaml` failed on a relative path; use `"$PWD/dev/compose.yaml"`.
- Thymeleaf runs `th:replace` before `th:if` on the same element, so wrap it in `th:block`.
- springdoc **3.x is Spring Boot 4 only**. Use **springdoc 2.10.1** (built on Boot 3.5.16).
- Defining your own `PrometheusMeterRegistry` bean makes Boot's Prometheus auto-config back off (see P1 metrics).

## Decisions already made (by the user)

- Light **and** dark themes (done).
- Version the API now; enable springdoc-openapi.
- htmx as **progressive enhancement**: everything must fully work with JS off, and be dynamic with JS on.
- Make it installable (web manifest / PWA).
- Dead time: yes, and take all the suggestions (disabled button with countdown, server-side refusal, celebration page).
- Celebration page must be **customisable per member later** ("what's most dopaminey for me").
- Curve shape and dead time belong together. **Logistic is the default curve, with some dead time.** Exponential can be
  a "sudden jump" or a time-offset ramp. A single step is basically dead time.
- Emit events (MQTT suggested) when things happen. The backend should be **stateless** (scale out, no in-memory state).
- Notifications: pluggable via **Java SPI**.
- QR sheet generator: yes (it was the user's idea).
- Big alert/kiosk display, joint claiming, seasonal leaderboards, iCal feed, Prometheus: yes.
- Prometheus split: the **management/actuator port gets everything** (app + task metrics); the **public port only gets
  task-level metrics** ("what's actually running").
- Later / write down: image uploads, sensor integration, streaks & badges, timer pausing (with "needed now" + disable).

---

## P0: foundations: DONE (2026-12-09, branch `p0-foundations`)

Flyway (`V1__baseline.sql`, `ddl-auto=validate`, `baseline-on-migrate` for pre-Flyway DBs; verified on H2 and Postgres 17),
API moved to `/api/v1` (old paths removed), springdoc 2.10.1 (`/api/v1/openapi.json`, UI at `/api/docs` → `/api/swagger-ui/`),
dev realm accepts redirect URIs for ports 8080–8085, e2e takes `APP_URL`/`CDP_PORT`.

### P0.1 Flyway migrations
Schema changes are about to come thick and fast (curves, dead time, members, events state), and `ddl-auto=update`
can't add NOT NULL columns with defaults to existing rows. Add Flyway, baseline the current schema as `V1`, switch
`ddl-auto` to `validate`, and test on H2 and Postgres.

### P0.2 API v1 + OpenAPI
- Move `/api/**` → `/api/v1/**` (`web/ApiController`, `SecurityConfig.apiChain` matchers, tests, `dev/e2e/*.sh`,
  README). No external users yet, so **drop** the unversioned paths (no alias).
- Add `org.springdoc:springdoc-openapi-starter-webmvc-ui:2.10.1`. Serve the spec at `/api/v1/openapi.json` and
  Swagger UI at `/api/docs`. Declare the bearer-JWT security scheme. Permit the docs paths publicly (when public-read).
- Contract rule from now on: only add fields within v1; anything breaking goes to v2.

## P1: agreed features

Grouped into workstreams that can run in parallel once P0 is merged. Hotspots that cause merge conflicts:
`domain/Task.java`, `service/TaskService.java`, `templates/fragments.html`, `templates/task.html`, `SecurityConfig`,
`application.yml`, `pom.xml`. Give each one a single owning stream, or serialise the changes to it.

### Stream A: claim mechanics (owns Task/TaskService/Points): DONE (2026-12-09, branch `stream-a`)

A1–A5 are done. Migrations are V10–V13, verified on H2 and on Postgres 17, including an upgrade from a P0
database that already had rows. Tests: 48 in `mvn test`. The e2e scenario passes 60/60 on port 8081, with
light, dark and reduced-motion screenshots.

What was built, and where it deviates or makes a choice:
- **A1:** curve maths are in `domain/Points.Ramp`. The contract is `Task.claimableAt()` / `isClaimable(now)`.
  - The gate is `lastDoneAt + max(deadTime, 1 min)`. The configured dead time (not the 1-minute floor) is the
    exponential offset.
  - New tasks get LOGISTIC with dead time ≈12% of the interval, rounded to the minute (Q answered by default: 12%).
  - In the API's TaskForm, null curve fields mean "default" on create and "unchanged" on `PUT`, so old clients
    keep their curve.
  - Dead time can't be longer than the interval (400).
  - API 409 is a `ProblemDetail` with `claimableAt`.
  - The 8-arg `Task` constructor still means LINEAR with no dead time. Other streams' tests rely on that.
  - The preview SVG is server-rendered (`templates/curve.html`). `GET /fragments/curve` takes the task form's
    parameter names and clamps nonsense; it is permitted publicly in `SecurityConfig`. The form preview sits in
    `#curve-preview` so stream B can `hx-get` into it.
  - The index status shows "just done, claimable in …" during dead time. `TaskView` gained fields.
  - API refusals (400/404/409) are `ProblemDetail`s with a reason (handled in `ApiController`).
- **A2:** `Member` (`app_member` table, preferences as a JSON string map), backfilled from existing completions.
  - It is upserted by a `HandlerInterceptor` (`web/MemberTracking`) on every authenticated controller request
    (UI and bearer API), not by login events, because MockMvc bypasses those.
  - `lastSeen` writes are throttled to once every 5 minutes.
- **A3:** `/t/{slug}/done/{completionId}` is rebuilt from the DB, so it is reloadable and needs no session state.
  - The season is the **calendar quarter** containing the claim, in `HACKSPACE_TIME_ZONE`. Stream D can replace
    `CelebrationService.quarterStart`.
  - Rank is standard competition ranking over that quarter's totals. "Rank change" compares totals with and
    without this claim group, computed at view time. If others claim later, the "before" rank also reflects
    their claims.
  - Styles: `CelebrationStyle` beans (confetti, calm, stats) and `/me/settings`. `?style=<id>` previews a style.
  - The CSS lives in a new `static/css/claim.css`, linked from the `head` fragment.
- **A4:** `Completion.claimGroupId` and `claimerSub`. One row per participant, an equal split, remainder to the
  claimer.
  - Co-claimers are identified by sub or username. Naming yourself is ignored. At most 10.
  - History folds a group into one row.
- **A5:** `Task.extraFields` (JSON), edited as text on the form (`Label: type [required] [due]`) or as JSON on
  the API.
  - Values are normalised and stored as JSON on the **claimer's** completion row only.
  - A `due` date must be after today. The cycle it sets is never shorter than the dead-time gate, and dead time
    is never shortened, so a date can't be used to farm points.
  - Unknown keys or bad values give a 400. In the UI they give a message, and the typed values are lost (no-JS
    POST-redirect-GET).
  - A `due` date field sets `Task.dueOverrideAt` (start of that day). That cycle's effective interval is
    `lastDoneAt → that date`.

Hotspot edits outside stream A's area (all additive):
- `fragments.html`: one `<link>` to `claim.css`, one `th:replace` of `taskfields :: rampFields` in `taskForm`,
  and a "Settings" header link.
- `SecurityConfig`: `/fragments/curve` added to the public-read GET matcher.
- `TaskService`'s constructor gained `MemberRepository` and `LocalZone`. Stream C: merge with your
  event-publisher parameter.
- `dev/e2e/seed.sh` adds "Buy milk" and makes "Water the plants" LINEAR, so the demo pot isn't 0. The scenario
  now waits out dead time.

Open items from stream A:
- **Co-claimer permission gap:** co-claimers are checked only as "has claimed something themselves". Their
  current claim permission (roles or UMA) can't be checked without a token for them. Someone whose role was
  removed can still be credited. Options: record roles on the member at each login and check those, or have
  co-claimers confirm.
- Extra data is lost in the UI when a claim is refused (dead time or validation). Stream B's htmx could keep it.
- The no-JS curve preview on the form only updates on save. Live preview is stream B's job.
- 0-point claims are allowed (as parked). With logistic curves, a claim right after dead time is often 0.

The original plan for this stream follows.

**A1. Dead time + curve shapes.**
- New task fields: `curve` (`LOGISTIC` default for new tasks, `LINEAR` for existing rows), `deadTime`, `steepness`
  (logistic, default 6) and `startMultiplier` (exponential, default 1).
- Multiplier `m(t)`, where `s = elapsed / interval` and points = `round(base × min(m, cap))`:
  - `LINEAR`: `m = s` (today's behaviour).
  - `LOGISTIC`: `m = cap / (1 + (cap − 1)·e^(−k(s − 1)))`. Exactly 1 at due, tends to `cap`, near 0 at completion.
    When `cap ≤ 1`, fall back to linear.
  - `EXPONENTIAL`: `m = start · 2^((t − deadTime) / interval)` for `t ≥ deadTime`. The jump at the end of dead time is
    `start` (the "sudden jump"); dead time acts as the offset. With `start = 1, deadTime = 0` it's "×1 at completion,
    then grows".
  - `STEP`: `m = floor(s)`, one step per interval up to the cap. One step is effectively dead time.
- Dead time gates claiming for every curve: no points and no claims until it has passed. Enforce a server-side minimum
  of about 1 minute against double presses. A claim inside dead time gets 409 on the API and a friendly message in the UI.
- Defaults for new tasks: logistic, with dead time around 10–15% of the interval (Q: confirm).
- Curve preview: a server-rendered inline SVG on the task form and page, so it works with no JS.
  The htmx stream adds a live preview as fields change.

**A2. Members.** A `Member` entity (sub, displayName, firstSeen, lastSeen, preferences), upserted on UI login and on API
use. Joint claims and celebration preferences need it.

**A3. Celebration page.**
- After a claim, redirect (POST-redirect-GET) to `/t/{slug}/done/{completionId}`.
- It shows the points earned, new season total, rank and rank change, and the next time the task is claimable.
  Confetti should be CSS-only, so it works without JS.
- Make the **style pluggable**: a `CelebrationStyle` registry, plus a per-member preference with a small settings page.
  Ship 2–3 styles (confetti, calm, stats nerd) so the "per-member choice" hook is real from day one.

**A4. Joint claiming.**
- The claimer adds co-claimers from known members. Each participant gets a `Completion` row sharing a `claimGroupId`.
- Q: split the pot equally (remainder to the claimer), or full points each? Default: **equal split**.
- Q: who counts as an eligible co-claimer? There's no token for them, so their permission can't be checked live.
  Default: a member who has made at least one claim themselves. Note the gap.

**A5. Extra data per task** (e.g. "bought milk" → use-by date). This came from the first round of questions and wasn't
answered in the second, but it's clearly wanted.
- Each task defines optional extra fields (date/number/text/choice) filled in at claim time. Store them as JSON on the
  Completion and show them on the task page.
- Optionally, a date field drives "next due" (milk ramps up as the use-by date gets close).
- Q: confirm the priority (P1 assumed).

### Stream B: frontend (owns templates/static)

**B1. htmx progressive enhancement.**
- Vendor htmx 2.0.11 locally, with no CDN. npm integrity
  `sha512-Thx/WtpeOQqSrqBCw/A1cwGJGg4UrVa3+sW0GmrM3p4gJgO89ecH4qtbnyzDDWFvBTqjnIMCgELTNt636dtamA==`.
- `hx-boost` on body, so links and forms become AJAX with full fallback.
- Fragment endpoints for the task list, a task's points block and the leaderboards. They poll (`hx-trigger="every 20s"`)
  in place of the meta refresh. Keep the meta refresh inside `<noscript>`.
- Claim via `hx-post`, swapping in the celebration.
- Delete: `hx-confirm` with JS, and a GET confirmation page as the no-JS fallback (no blind POST).
- Live curve preview while editing.
- Acceptance: run the e2e scenario twice, once with JS disabled (CDP `Emulation.setScriptExecutionDisabled`) and once enabled.

**B2. Installable PWA.**
- Add `manifest.webmanifest` (name, theme colours for light and dark, an SVG icon plus 192/512 PNGs).
- Add a service worker that caches **static assets only**, with an offline fallback page. **Never cache authenticated
  HTML or API responses.**

**B3. Kiosk / "big alerty thing".** A `/kiosk` wall display:
- huge tiles sorted by urgency
- maxed and overdue tasks highlighted or flashing
- a QR code per urgent task to scan and claim
- season leaderboard
- auto-refresh (htmx, with meta refresh as the fallback)

Q: should it work anonymously (public-read) or need a kiosk login? Default: public-read.

**B4. QR sheet generator.**
- ZXing core 3.5.4, rendering SVG by hand from the BitMatrix.
- `/t/{slug}/qr.svg` plus a printable `/qr` sheet: a grid of cards with QR, name, interval and a short URL, with print CSS.
- Pick tasks and size per sheet.
- Needs `hackspace.public-base-url` config, falling back to the request URL behind forwarded headers.

### Stream C: platform (owns config/infra)

**C1. Events + notifications SPI.**
- One SPI: `space.hackspace.points.spi.EventSink`, discovered via `java.util.ServiceLoader` (drop-in jars) **and**
  Spring beans.
- Events: `task.created/updated/archived`, `task.claimed` (participants, points, extra data), `task.claimable`
  (dead time over), `task.due`, `task.maxed`.
- Deliver after commit (`@TransactionalEventListener(AFTER_COMMIT)`). A failing sink must never break a claim; consider
  an outbox table for at-least-once delivery.
- Built-in sinks:
  - **MQTT**: HiveMQ client 1.4.2 or Paho 1.2.5. Topic `hackspace/points/<event>/<slug>`, JSON payload, optional
    retained per-task state topic.
  - **Webhook**: generic JSON, or Discord/Slack payload formats.
  - **Log**.
- Time-based events (`claimable`/`due`/`maxed`) need a scheduler. It must be safe with several instances: claim the
  transition in the DB (conditional `UPDATE … WHERE alert_level < X`) so exactly one instance emits.
- Q: broker details, topic naming, QoS, and whether to retain state.

**C2. Metrics.**
- Add `micrometer-registry-prometheus`.
- Management server on its own port (`MANAGEMENT_PORT`, default 9090, bound to 127.0.0.1) exposing `prometheus`,
  `health`, `info` and `metrics`: **all** app + JVM + task metrics.
- Public `GET /metrics` on the main port exposing **only task metrics** (`hackspace_task_points{task}`,
  `…_due_ratio`, `…_claimable`, `hackspace_claims_total{task}`, `hackspace_points_awarded_total`).
- Implementation: keep a private `PrometheusMeterRegistry` inside a component (**not a bean**). Bind the same
  `MeterBinder`/`MultiGauge`s to both it and Boot's registry, refreshed on a schedule.
- Check that the security filter chains don't intercept the management port in a surprising way.
- Q: should public `/metrics` be anonymous, or need a token? Default: follow public-read.

**C3. Stateless backend.** Make any instance able to serve any request:
- Spring Session JDBC for HTTP sessions.
- Store OAuth2 authorized clients **in the session** (`HttpSessionOAuth2AuthorizedClientRepository`). Today UMA mode
  uses the in-memory `AuthorizedClientService`, which must change; `UserAccessTokens` should use
  `DefaultOAuth2AuthorizedClientManager`.
- Caches (UMA PAT, collection id) are fine to keep per instance.
- Acceptance: two app instances on different ports against one Postgres (podman). Log in via instance A and claim via
  instance B. This also closes "Postgres untested".

**C4. Seasonal leaderboards + iCal.**
- Seasons are computed from dates (no table). `hackspace.season = QUARTER|MONTH|YEAR` (Q: default QUARTER?).
  Add a season selector, previous-season winners, and keep all-time.
- `/calendar.ics`: RFC 5545 (CRLF, line folding, escaping), one VEVENT per task at its next due time, optionally a
  "claimable from" event. Public when public-read.

## P2: agreed, later

- **Image uploads**: task photos and optional or required "proof" photos on claim. Multipart, size and type limits,
  storage on disk or S3, served with safe headers, permission checks. Needs the stateless story (C3), so use shared
  storage, not local disk, when running more than one instance.
- **Sensor integration**: `POST /api/v1/tasks/{slug}/events` for machine clients (Keycloak client-credentials with a
  `points:sensor` scope). Plus a **Java SPI** for sensor-source plugins (MQTT subscriber, Home Assistant, Shelly). The
  user's "spi" may have meant Java SPI rather than the hardware bus; this design covers both.
  - Actions per task: open a task (dishwasher finished → "unload" becomes claimable), start dead time, verify a claim.
  - Hardware notes: Shelly plug with power monitoring (no wiring), Raspberry Pi + MCP3008 (hardware SPI ADC) + current
    clamp, a reed switch on the door, ESP32/ESPHome.
- **Streaks & badges**.
- **Timer pausing**: pause all timers while the space is closed or on holiday, together with a per-task **"needed now"**
  boost and a per-task **disable**.
- **Matrix notifier** (as an EventSink plugin).
- **Celebration customisation** beyond the starter styles: member-uploaded sounds/GIFs, etc.

## Parked / open items not yet decided

- **Co-claimer permission gap** (from A4): a co-claimer only has to have made a claim of their own at some point.
  Their current `claim` permission (roles or UMA) isn't checked, because there's no token for them, so someone
  who has lost the role can still be credited. Options: record roles on the member at each login and check
  those, or have co-claimers confirm.
- **Undo a claim** within N minutes (suggested; unanswered). Interacts with events (emit `task.claim_undone`).
- **Replace the hand-rolled UMA client** with Keycloak's `keycloak-authz-client` (suggested; unanswered).
- **0-point claims**: allow and log them, or refuse? Dead time mostly removes the problem. Default: allow.
- **Privacy**: with public-read, leaderboards show usernames to anonymous visitors. Add a config option to hide names?
- **Production deployment**: which IdP and realm, TLS / reverse proxy, real client secrets, backups.
- **Role changes in roles mode** only reach a browser session at the next login (documented). Revisit if it matters.
- **Renaming a task** doesn't update its UMA resource display name (cosmetic).

## Multi-agent coordination rules (in force)

- **Branches/worktrees:** stream-a, stream-b, stream-c and stream-d under `.claude/worktrees/`, all branched from `master` after P0.
  Agents commit on their own branch only. The coordinator integrates into `master`.
- **Shared dev infra (keep it running; don't stop or recreate it):** Keycloak at `http://localhost:8180` (realm `hackspace`,
  users alice/bob/carol/dave, password = username), Postgres 17 at `localhost:5432` (user/password `points`). Make your own
  database inside it if you need one.
- **Ports:** A → app 8081, CDP 9341 · B → app 8082, CDP 9342 · C → app 8083, CDP 9343, management 9093, MQTT 1883 ·
  D → app 8084, CDP 9344.
- **Flyway version ranges** (renumbered at integration if needed): A `V10–V19`, B none, C `V20–V29`, D `V30–V39`.
- **Contract between A and C/D:** `Task` gains `Instant claimableAt()` (end of dead time) and `boolean isClaimable(Instant now)`.
  If you're not stream A, add a trivial version (`lastDoneAt + 1 min`) if you need it, and expect A's version to win.
- **Hotspot ownership:** A owns `domain/*`, `service/TaskService`, `task.html`'s claim block and the celebration templates.
  B owns `fragments.html`, `static/**` and htmx attributes. C owns `SecurityConfig` session/authorized-client wiring,
  `security/uma/*`, `application.yml` platform sections and `pom.xml` platform deps. D owns the new controllers/templates
  for QR, kiosk, seasons and iCal. Outside your area, keep edits minimal and additive.

## Suggested execution order for a multi-agent session

1. One agent: P0.1 Flyway → P0.2 API v1 + springdoc. Merge.
2. In parallel, each in its own worktree:
   - **A** (A1 → A2 → A3 → A4 → A5)
   - **B** (B1 → B2 → B4 → B3). Coordinate with A on `task.html`; A3's celebration template is shared.
   - **C** (C3 → C1 → C2 → C4). C3 first, because sessions affect UMA token handling.
3. Integration pass: run the full `mvn test`, `dev/e2e` with JS on and off, UMA-mode e2e, the two-instance Postgres
   test, and screenshots in light and dark.
