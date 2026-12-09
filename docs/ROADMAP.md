# Hackspace Points: roadmap and open items

This is the hand-off for the next (multi-agent) session. Priorities: **P0** = do first, since it unblocks or touches
everything. **P1** = agreed and wanted next. **P2** = agreed but later. **Parked** = written down on purpose and not
scheduled. **Q** = open question for the humans: make a sensible default, note it, and don't block on it.

## State at hand-off (2026-12-09)

- Code lives on branch **`hackspace-points`** (8 commits). **`master` is empty.** To bring it over:
  `git -C /opt/malvm/hackspace-points merge --ff-only hackspace-points`. This should fast-forward the unborn branch,
  but it hasn't been tested. Afterwards the old worktree at `.claude/worktrees/hackspace-points` can be removed with
  `git worktree remove`. There's no remote.
- Stack: Spring Boot 3.5.7, Java 21, Maven, JPA (H2 file by default; PostgreSQL, MySQL and MariaDB supported since, see below),
  Thymeleaf (no JS framework), Spring Security (OIDC login for the UI, JWT resource server for `/api/**`).
- Authorization has two modes behind `TaskAuthz`: `roles` (token roles/groups/scopes → claim/manage/delete) and `uma`
  (Keycloak Authorization Services; hand-rolled client in `security/uma/KeycloakUmaClient`).
- Points: linear ramp with a cap (`domain/Points.java`). There's no dead time yet. (Stream A has since added curves and dead time; see below.)
- Light/dark themes are done. They follow the OS, with an Auto/Light/Dark toggle in the header (`static/js/theme.js`).
- Tests: `mvn test` (20 tests at hand-off; 33 on `stream-b`, no IdP needed). Browser e2e: `dev/e2e/` (headless Chromium over CDP, 37 checks at hand-off; 38 on `stream-b`, run with JS on and off, plus 32 htmx/PWA checks in `htmx.mjs`,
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
- `@SpringBootTest` disables metrics export (no `/actuator/prometheus`) unless the test has `@AutoConfigureObservability`.
- Actuator lives on `MANAGEMENT_PORT` (default 9190; it was 9090 until the post-merge fixes, which clashed with Cockpit and Prometheus). Two instances on one host need different management ports.
- Don't `mvn package` while an app is running from `target/*.jar`: it overwrites the jar under the JVM.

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
database that already had rows. Tests: 49 in `mvn test`. The e2e scenario passes 61/61 on port 8081, with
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
  - The season is the **calendar quarter** containing the claim, in `HACKSPACE_TIMEZONE`. Stream D can replace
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

**B1 + B2: DONE (2026-12-09, branch `stream-b`).** `mvn test` is 33 green (12 new: `HtmxFrontendTest`, `HtmxPrivateReadTest`).
The e2e scenario passes 38/38 with JS on and with JS off (`JS=off`), and also dark with JS off and with JS on. `dev/e2e/htmx.mjs` passes 32/32 (run in dark mode).
That covers polling, claim/delete via htmx, the expired-session HX-Redirect, PWA manifest and installability via CDP
(`Page.getAppManifest` and `Page.getInstallabilityErrors` both empty), SW cache contents, and the offline page.
What was built, and how it deviates from the plan below:
- **Claim/edit use `hx-boost`, not `hx-post` with a targeted swap.** The boosted form follows the server's PRG redirect
  and swaps the body. So A3's celebration redirect (`/t/{slug}/done/{id}`) will show up with no extra htmx work, and
  `task.html`'s claim block only gained attributes (`hx-disabled-elt`, plus `hx-boost="false"` on "Log in to claim").
- **Fragments render the page's own `th:fragment`s.** These are `index :: taskList`, `index :: leaderboards` and
  `task :: points` (wrapper elements added in place), rather than copies in `fragments.html`, so markup can't drift.
  `task :: points` covers points, bar, status and "last done" only. It deliberately excludes the claim form (A's block)
  and anything with inputs (a poll would wipe typing). **Open:** the claim button label "I did it! (+N)" isn't polled,
  so it can lag the big number by up to a poll. At integration, A could move the label into the points block or
  render it from an OOB swap.
- **Delete:** the button is now a `method=get` form to `/t/{slug}/delete` (a new confirmation page, `delete.html`)
  carrying `hx-post` + `hx-confirm` + `hx-target=body`. The old `onsubmit=confirm()` is gone (with no JS it was a blind POST).
- **Security (`HtmxSecurityHandlers`; `SecurityConfig` +12 lines, additive).** The web chain now has an explicit entry point:
  htmx requests get `HX-Redirect`, everything else still gets `LoginUrlAuthenticationEntryPoint(/oauth2/authorization/oidc)`.
  There is also an access-denied handler: a CSRF failure on an htmx request gets `HX-Redirect` to the current page.
  The saved request is dropped for htmx requests, and redirect targets are same-origin paths only.
  `/fragments/{tasks,leaderboards,task/*/points}` are permitted only under public-read. The PWA static paths are always permitted.
- htmx config: `historyCacheSize: 0` + `refreshOnHistoryMiss` (no authenticated HTML in localStorage), `allowEval: false`.
  `app.js` sends `Accept: text/html`, because otherwise Boot renders boosted 403/404 pages as JSON, and swaps
  4xx pages only for whole-body requests.
- PWA: `PwaConfig` maps `.webmanifest` to `application/manifest+json` (a web-server customizer rather than
  `application.yml`, to stay out of C's hotspot). The SW is network-first for static assets. Assets aren't
  fingerprinted, so cache-first would serve stale CSS after a deploy. A SW can't read `Set-Cookie`, so "never cache
  anything with Set-Cookie" is enforced by the path allowlist, and a test proves those paths create no session.
- **Live curve preview is not done:** stream A provides `/fragments/curve`, and the coordinator wires it up
  (`hx-get` on the task form with `hx-trigger="input changed delay:300ms"`).
- **Q:** the manifest has a single `theme_color`/`background_color` (`#1e2127`, the dark card colour, so the splash
  screen is dark in both modes). Per-scheme colours are `<meta name="theme-color" media=…>` in the page head.
  Change it if a light splash is preferred.
- **Q:** the task page still has no auto-refresh without JS (as before), because a meta refresh would clobber an open edit form.
- **Pages that need a full load under boost (stream D: `/kiosk`, `/qr`, `/leaderboard`, `/calendar.ics`, `qr.svg`).**
  `app.js` has a generic rule. For a boosted GET whose response is not `text/html`, needs a stylesheet the current
  `<head>` lacks (D's `features.css`), has an active meta refresh (the kiosk) or has different `<body>` attributes
  (`class="kiosk"`, `qr-body`), htmx skips the swap and does a real navigation (`htmx.mjs` checks the non-HTML and
  extra-stylesheet cases). So D's markup works unchanged after the merge, at the cost of one extra request per such
  click. Optional polish at integration: `hx-boost="false"` on links to `/kiosk`, `/qr`, `/calendar.ics` and
  `qr.svg` saves that request. D's pages have their own `<head>` without htmx/app.js/manifest, so they don't poll or
  register the SW. To change that, give `fragments :: head` an extra-stylesheet parameter (or add `features.css` there),
  and replace the kiosk's refresh with `<noscript>` refresh + `hx-trigger="every 20s"`.
- **Integration touchpoints with stream A (expect edits once A lands):** `htmx.mjs` claims `water-the-plants` twice
  via the API within seconds, then claims `clean-the-laser-cutter-lens` and re-clicks "I did it" on it. Dead time will
  answer with 409 / a disabled button, so space those claims out or use tasks past their dead time. It also asserts
  the "Nice one" flash and that the URL stays on the task after a claim; A3's celebration page changes both.
  `HtmxFrontendTest` only asserts "some 3xx" for claims.
- **Open (minor):** `/sw.js`, the manifest's `start_url`/`scope` and app.js's SW URL assume the app runs at the root
  context path. Offline, a boosted link click does nothing (only full navigations get the offline page). A task-page
  poll keeps polling (and 404ing) after someone removes the task. A boosted POST that returns 403 pushes the POST URL
  (a reload then gives 405).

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

**B3. Kiosk / "big alerty thing".** DONE by stream D (see "Stream D: done" below). A `/kiosk` wall display:
- huge tiles sorted by urgency
- maxed and overdue tasks highlighted or flashing
- a QR code per urgent task to scan and claim
- season leaderboard
- auto-refresh (htmx, with meta refresh as the fallback)

Q: should it work anonymously (public-read) or need a kiosk login? Default: public-read.

**B4. QR sheet generator.** DONE by stream D (see "Stream D: done" below).
- ZXing core 3.5.4, rendering SVG by hand from the BitMatrix.
- `/t/{slug}/qr.svg` plus a printable `/qr` sheet: a grid of cards with QR, name, interval and a short URL, with print CSS.
- Pick tasks and size per sheet.
- Needs `hackspace.public-base-url` config, falling back to the request URL behind forwarded headers.

### Stream C: platform (owns config/infra)

**C1–C3: DONE (2026-12-09, branch `stream-c`).** See README "Running several instances", "Events and notifications"
and "Metrics". Verified: `mvn test` (38 tests); e2e 37/37 on :8083 (Postgres); two instances (:8083/:8085) on one
Postgres DB in `roles` and `uma` mode (login on A, claim on B; in UMA, an access-token refresh done on B was persisted
to the session and used by A); MQTT (mosquitto_sub) + webhook receiver + a real drop-in plugin jar, with both instances
scanning every 5s: every time-based transition was emitted exactly once, split across the instances; metrics split with curl.

Decisions and deviations:
- **Delivery: `@TransactionalEventListener(AFTER_COMMIT)`, not an outbox.** At most once, no retries, in-flight events
  are lost on a crash. That's fine for notifications. Requests never wait on sinks (a bounded single-thread queue per
  sink). The time-based events are still exactly once across instances, via a CAS `UPDATE` on `task_alert` (V21). An
  outbox can come later (rows written in the same TX, dispatcher claims rows with a CAS `UPDATE`) if at-least-once
  is ever needed.
- **MQTT client: Paho 1.2.5** (no transitive deps; HiveMQ pulls in Netty/RxJava). Topic `hackspace/points/<event>/<slug>`
  uses the short event name (`claimed`, not `task.claimed`); retained state at `…/state/<slug>`. QoS 1 by default.
- Plugin drop-in uses `hackspace.events.plugin-dir` with our own `URLClassLoader` (`java -jar` ignores `-cp`).
- `TaskService`: a field-injected `TaskEvents` plus four one-line publish calls. `Task.claimableAt()`/`isClaimable()`
  are placeholders (`lastDoneAt + 1 min`) for stream A to replace. `task.claimed` carries a one-element `participants`
  list until A4.
- Tasks are tracked from the first scan that sees them: levels already reached at that point are not announced.
- Metrics are **DB-derived** (gauges and function counters over a cached aggregate refreshed every 15s), so they agree
  across instances and survive restarts. Aggregate with `max`, not `sum`. An extra per-task
  `hackspace_task_points_awarded_total{task}` is exposed too.
- **Management port surprise:** Boot applies the main filter chain on the management port too, and the browser chain
  redirected `/actuator/prometheus` to the OIDC login. `EndpointRequest.toAnyEndpoint()` didn't match those requests in
  the test (still a 302). Probably its lazily cached context came from a main-port request; not confirmed. The fix is a dedicated chain matching the
  management server by web-server namespace. No auth there, so it relies on the loopback bind.
- `/actuator/health` is **no longer on the main port** (actuator moved to the management port, and Boot only allows
  single-segment additional paths). It's replaced by a status-only `GET /healthz` on the main port. Update any
  probes that used `/actuator/health` on the app port.
- UMA refresh was proven with a configurable refresh skew (`HACKSPACE_TOKEN_REFRESH_SKEW=280s` against the realm's
  300s lifespan), so the shared realm's token lifespan was never changed.
- Spring Session's JDBC tables come from Flyway `db/vendor/{vendor}/V20__spring_session.sql` (H2 and Postgres
  differ only in the binary column type); `spring.session.jdbc.initialize-schema=never`.

Open questions / follow-ups:
- Q: MQTT broker details, auth/TLS, QoS and whether to retain state (defaults: no auth, QoS 1, no retain).
- ~~Q: is at-most-once delivery acceptable for webhooks/Discord, or do we want the outbox?~~ Resolved: outbox built,
  see "Events via Spring Integration" below.
- Spring Session serialises with JDK serialization: Spring Security upgrades can invalidate stored sessions (users log in
  again). Consider the JSON serializer if that becomes annoying.
- Stream A: when dead time lands, `TaskAlertScanner.level()` picks up the real `isClaimable`. Joint claims should call
  `TaskEvents.claimed(task, total, participants)`. Stream B/D: when `hackspace.public-base-url` exists, events and
  Discord/Slack messages include task URLs.
- Integration: the second instance on the same host needs its own `MANAGEMENT_PORT` (or `-1`).
- Integration: the session cookie is now **`SESSION`** (Spring Session), not `JSESSIONID`. Curl login scripts that grep
  for `JSESSIONID` need updating.
- Integration: `HackspaceSecurityProperties.Uma` gained a third component (`tokenRefreshSkew`), which affects anyone
  constructing it in tests. `TaskService` has a field-injected `TaskEvents`, which is null if a test news up `TaskService`
  by hand.
- Untested: `MANAGEMENT_PORT` equal to `PORT` (actuator on the main port; health public, the rest bearer-only).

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
- Management server on its own port (`MANAGEMENT_PORT`, default 9090 at the time, now 9190, bound to 127.0.0.1) exposing `prometheus`,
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

**C4. Seasonal leaderboards + iCal.** DONE by stream D (see "Stream D: done" below).
- Seasons are computed from dates (no table). `hackspace.season = QUARTER|MONTH|YEAR` (Q: default QUARTER?).
  Add a season selector, previous-season winners, and keep all-time.
- `/calendar.ics`: RFC 5545 (CRLF, line folding, escaping), one VEVENT per task at its next due time, optionally a
  "claimable from" event. Public when public-read.

### Stream D: done (2026-12-09, branch `stream-d`)

D owned B3, B4 and C4 (they moved out of streams B and C).

- **Seasons (C4):** `season/Season` computes the season from dates (no table). Config: `hackspace.season`
  (`QUARTER` default | `MONTH` | `YEAR`) and `hackspace.timezone` (default `Europe/London`). Ranges are half-open and
  roll over at local midnight, BST included. The index sidebar shows "This season (2026-Q4)" in place of "Last 30 days".
  `/leaderboard` has a season selector, previous seasons' podiums and all-time. `GET /api/v1/leaderboard?season=2026-Q4|current`
  is additive: `days` still works, `season` wins if both are given, and a bad label gives 400. The queries live in
  `season/SeasonCompletions` (a separate repository), so `CompletionRepository` and `TaskService` are untouched.
- **QR (B4):** ZXing core 3.5.4. `qr/QrSvg` writes the SVG by hand from the module matrix: black on white, with a
  4-module quiet zone (not `currentColor`, because inverted codes scan badly). Routes: `/t/{slug}/qr.svg` and `/qr`
  (tasks, size S/M/L = 30/45/65 mm shrunk to fit the cell, 1/2/4/6/8/9/12/20 cards per page, A4 print CSS, dashed cut lines).
  `web/PublicUrls`: `hackspace.public-base-url`, else the request URL (forwarded headers). The task page links to its
  QR code and print sheet.
- **Kiosk (B3):** `/kiosk`. Tiles are sorted by due ratio. Overdue tiles get a red edge and a QR code; maxed tiles are
  solid red and pulse, with a static outline under `prefers-reduced-motion`. There's a season leaderboard and the local
  "updated" time. Meta refresh defaults to 30 s (`?refresh=10..600`); B can swap in htmx later.
- **iCal (C4):** `/calendar.ics`. One VEVENT per task at `lastDoneAt + interval`. All times are UTC, so there's no
  VTIMEZONE. `UID = due-<slug>@<public host>`, DTSTAMP comes from the clock, and lines use CRLF with 75-octet
  UTF-8-safe folding and TEXT escaping.
- **Access:** all five routes are public with public-read, otherwise they need login (one additive line in
  `SecurityConfig`). CSS is in a new `static/css/features.css`; D's templates have their own `<head>`, so the shared
  `head` fragment is untouched.
- **Shared-file edits:** `pom.xml` (zxing), `application.yml` (3 keys), `fragments.html` (one header link),
  `index.html` (season heading plus a links card), `task.html` (QR/print links on the permalink line, outside the claim
  block), `UiController`/`ApiController` (season wiring), `SecurityConfig` (one matcher line), and `dev/e2e/scenario.mjs`
  line 74 (its "Last 30 days" check now matches the season heading).
- **Tests:** `SeasonTest` (boundaries, BST, year rollover, labels), `QrSvgTest` (rasterises the emitted SVG and
  decodes it with ZXing's reader), `TaskCalendarTest` plus a strict test parser (CRLF, folding at every emoji
  alignment, escaping, round-trip), `FeaturePagesIntegrationTest` and `PrivateReadIntegrationTest` (pages with
  public-read on and off, forwarded headers, `public-base-url`). Browser: `dev/e2e/pages.mjs` (30 checks; it seeds
  two 1-minute tasks and waits about 75 s).

Deviations / open questions:
- **"Claimable from" iCal event skipped:** `Task.claimableAt()` isn't on this branch. Once A's A1 is merged, add a
  second VEVENT (`UID claimable-<slug>@…`) in `ical/TaskCalendar`.
- **Overdue tasks' calendar events sit in the past**, at their real due time. An "overdue: still open" all-day event
  for today might be more useful. Q.
- **Calendar with public-read off** needs a login that calendar apps can't do. Possible fix: a per-user secret feed
  token. Q.
- **UIDs use the host:** without `public-base-url`, accessing the app via two hostnames gives two sets of UIDs. Set
  `public-base-url` in production.
- **Kiosk "urgent" = overdue** (ratio ≥ 1). After A1's curves land, consider "claimable and ≥ base points".
- `/qr` is public under public-read (it only shows public task URLs). Restrict it to managers if wanted. Q.
- **htmx note for stream B:** D's pages (`/leaderboard`, `/qr`, `/kiosk`) have their own `<head>` with
  `css/features.css` (and the kiosk's meta refresh). If `hx-boost` only swaps body/title, boosted navigation to them
  arrives unstyled: either add `features.css` to the shared head fragment or `hx-boost="false"` those links. Please confirm.
- `pastWinners` runs one query per past season (capped at 40). Fine at hackspace scale.

## Post-merge fixes (2026-12-09, branch `integration-fixes`)

Known issues after merging streams A–D, each fixed in its own commit with a test:

1. **QR/calendar caching:** `Cache-Control: max-age=…, private` with public-read, `no-store` without (was public
   `max-age`, which also dropped Spring Security's no-store). README recommends `HACKSPACE_PUBLIC_BASE_URL` in production.
2. **Slack/Discord injection:** names are escaped (`& < >` for Slack; markdown, `<` and `@` for Discord, plus
   `allowed_mentions: {parse: []}`).
3. **Webhook secrets in logs:** URLs are parsed once; malformed ones are skipped and logged as `scheme://host/…` only.
4. **Actuator on the main port** (`MANAGEMENT_PORT == PORT`): prometheus/metrics/info need the admin permission
   (`PERM_DELETE`); health and `/healthz` stay public. That mode also **failed to start** (Boot rejects a management
   address without a separate port, and `application.yml` always sets one), so the address is now dropped in that case.
5. **Alert scanner stale events:** the CAS `UPDATE` also requires `task.last_done_at` to be unchanged.
6. **Scanner noise:** `task.claimable` only for tasks with a configured dead time > 0.
7. **Claims metric:** `hackspace_claims_total` counts claim groups, not participant rows.
8. **iCal:** due events use `Task.dueAt()` (due-date overrides), plus a `claimable-<slug>@host` event while a
   configured dead time is running.
9. **Celebration season:** total, claim count and rank come from `SeasonService` (`HACKSPACE_SEASON`), so they agree with
   the index and `/leaderboard`. The season is named "Q4 2026", "December 2026" or "2026".
10. **htmx e2e:** waits out dead time, claims its own tasks and expects the celebration page.
11. **Management port default 9190** (9090 clashes with Cockpit and Prometheus).

Verified: `mvn test` 160 tests green (142 before). On :8082 with a fresh H2 DB: `seed.sh`, then `scenario.mjs` 62/62,
then `htmx.mjs` 38/38. Same-port mode (`PORT=MANAGEMENT_PORT=8082`) checked with real Keycloak tokens: prometheus,
metrics and info gave 401 anonymous, 403 for alice and 200 for carol; health was 200 for everyone.
`MANAGEMENT_ADDRESS` now goes through `hackspace.management-address` plus `metrics/SamePortManagementAddress`
(an `EnvironmentPostProcessor`), because Boot refuses any management address on the main port.

## MySQL / MariaDB support: DONE (2026-12-09, branch `db-mysql`)

Verdict: feasible, no feature lost. The app now runs on H2, PostgreSQL, MySQL 8.4 and MariaDB 11.4 (README "Databases").

- **Drivers**: `mysql-connector-j`, `mariadb-java-client` and `flyway-mysql` (covers MariaDB), versions from Boot.
- **Migrations**: only V10/V12 are portable and stay in `db/migration`. V1, V11, V13, V21 moved to `db/vendor/{h2,postgresql}`
  (byte-identical, so checksums and the H2/Postgres schemas are unchanged: verified by diffing `pg_dump` / H2 `SCRIPT`
  and `flyway_schema_history` before and after), with MySQL versions in `db/vendor/{mysql,mariadb}` (identical pair).
  `MigrationLayoutTest` keeps both pairs identical and versions unique.
- **Types**: `datetime(6)` holding UTC (what Hibernate 6.6 maps `Instant` to on MySQL; `timestamp` would stop in 2038),
  `auto_increment`, `boolean` = `tinyint(1)`, `float(53)` = `double`, `curve` stays `varchar(16)` (Hibernate would
  generate a native `enum`; `validate` accepts varchar). InnoDB, `utf8mb4` + `utf8mb4_bin` per table (the server
  defaults are case-insensitive collations, which would merge slugs/subjects differing in case). Spring Session from
  upstream `schema-mysql.sql` with `MEDIUMBLOB` attributes (login tokens live in the session).
- **Time zones**: `db/UtcDriverTimeZone` adds `connectionTimeZone=UTC` (and `preserveInstants=true` for MariaDB
  Connector/J, where it defaults to false and `connectionTimeZone`/`timezone` alone change nothing) to the pool unless
  the URL sets `connectionTimeZone`. Without it, in a non-UTC JVM, `TaskAlertScanner`'s plain-JDBC `OffsetDateTime`s are
  converted to the JVM zone while Hibernate writes UTC, the CAS `last_done_at = ?` never matches and no time-based
  event fires (seen in tests with `-Duser.timezone=Asia/Kolkata`). No change to `TaskAlertScanner`/`TaskMetrics`.
- **Ordering**: task history and the recent feed order by `doneAt desc, id asc`. Rows of one joint claim share
  `doneAt`; MySQL returned them in a different order ("with kim, jon").
- Tests: `db/ExternalDatabaseTest` (UTC storage via Hibernate and JDBC, Unicode, case sensitivity, leaderboard/season/
  metrics queries) runs only when `SPRING_DATASOURCE_URL` is a MySQL/MariaDB URL; then the whole suite runs there.

Verified (MySQL 8.4.13, MariaDB 11.4.14, rootless podman): `mvn test` 170 tests (3 DB-gated ones skipped) green on H2.
The whole suite against an empty MySQL database: 170/170. On MariaDB the first run gave 169/170 (a QR decode flake,
see below) and the rerun 170/170. With `-Duser.timezone=Asia/Kolkata`, 168/170
on both; the two failures are the `ClaimMechanicsTest` zone issue below, which fails on H2 the same way. The app started
with `validate` on fresh H2, PostgreSQL 17, MySQL and MariaDB. The H2 and Postgres schemas and checksums are unchanged.
e2e with the JVM in Asia/Kolkata: `seed.sh` + `scenario.mjs` gave 62/62 on MySQL and 62/62 on MariaDB. No scanner or
metrics errors in the logs. `task.claimable` was emitted, `task_alert.cycle_start` equals `task.last_done_at` (both
UTC), and `/metrics` served the task metrics. Two instances on one MySQL database (8083/8084): the
`two-instance.sh` login, session sharing and cross-instance claim gave 8/8, and each time-based event was emitted
once across both.

Open items:
- `FeaturePagesIntegrationTest` QR checks are flaky on any database. The test decoder (ZXing without PURE_BARCODE)
  misses some QR codes depending on the random slug. Measured with QrSvg + QrDecode alone, no database: 47/3000 for
  the kiosk's `http://localhost/t/ko-xxxxxxxx`, 25/3000 for the proxied URL and 6/3000 for `.../empty-the-bins-xxxxxxxx`.
  The slug that failed on MariaDB fails the same way without a database. Fix: fixed slugs in the test, or a different
  QR mask/decoder hint.
- Two `ClaimMechanicsTest` tests use `ZoneId.systemDefault()` where the app uses `HACKSPACE_TIMEZONE`, so they fail
  when the JVM isn't in Europe/London (on any database). Use the configured zone in the test.
- Flyway 11.7 warns that MySQL 8.4 / MariaDB 11.4 are newer than it has tested; goes away with a newer Flyway (Boot 4).
- No CI runs the MySQL/MariaDB suite yet (needs containers).

## Events via Spring Integration: outbox + live updates (SSE): DONE (2026-12-09, branch `sse-integration`)

Resolves the outbox question (C, [open questions (c)](design/open-questions.md)). README "Events and notifications"
and "Live updates" describe the behaviour; this is the hand-off.

- **Channels** (`events/EventChannelsConfig`): `events.delivery` = `QueueChannel` over a `JdbcChannelMessageStore`
  (table `INT_CHANNEL_MESSAGE`, Flyway V22 per vendor; `spring.integration.jdbc.initialize-schema=never`), written by
  `TaskEvents` inside the business transaction. `EventDispatcher` (started on `ApplicationReadyEvent`, after the sinks)
  registers via `IntegrationFlowContext` a fan-out poller (outbox → `events.sink.<name>` JDBC queues) and one poller
  per sink, each on its own single-thread `ThreadPoolTaskScheduler` (Boot's shared scheduler has one thread).
  Poll transactions: a private `DataSourceTransactionManager` (not a bean, so the JPA one stays the only
  `PlatformTransactionManager`), READ COMMITTED.
- **Per-sink semantics**: failure → re-queue that sink's copy with `hp_attempt + 1` in the same transaction, and pause
  the sink on this instance (`BackoffTrigger`, 5 s doubling to 5 min). Later messages of the same poll roll back
  untouched (`SinkPaused`). Given up after `max-attempts` (8): WARN + `result="failed"`. Healthy sinks never see
  duplicates; each webhook is its own sink (`WebhookSink.perHook`, `EventDispatcher.SinkGroup`). The SPI is unchanged
  (javadoc now says at least once, dedupe on `PointsEvent.id`; the name is the queue identity).
- **Query providers**: Postgres = stock (`DELETE … RETURNING` with SKIP LOCKED); H2 = stock (no locks, single
  instance); MySQL **and MariaDB** = `MySqlEventQueryProvider`: stock `… LIMIT 1 FOR UPDATE SKIP LOCKED`, but the
  DELETE forces `INT_CHANNEL_MSG_DELETE_IDX`. Without it MariaDB 11.4 deleted via the primary-key range of the whole
  queue and waited for the other consumer's locked row (found by `EventChannelsDatabaseTest`).
- **Broadcast**: `events.broadcast` = in-memory `PublishSubscribeChannel` on every instance; `SseHub` subscribes.
  `BroadcastTransport` = `local` (after commit) or `JdbcBroadcast` (`jdbc`/`postgres`: row in the business
  transaction, per-instance non-destructive reader with a 10 s look-back + id dedupe, 5 min retention; `postgres` adds
  `PostgresChannelMessageTableSubscriber` LISTEN on a `DriverManager` connection, outside Hikari, as a wake-up).
  Postgres' `PostgresSubscribableChannel` was **not** used: it consumes destructively (one instance per message).
  MQTT transport not built.
- **SSE** (`web/SseHub`, `web/EventStreamController`): `/events` + `/api/v1/events`, `SseEmitter`, per-client
  bounded queue drained on a virtual thread, heartbeat comment, timeout → complete, cap → 503, all streams completed
  in `SmartLifecycle.stop()` (otherwise graceful shutdown waits for them). Security: `DispatcherType.ASYNC` permitted
  in both chains; `/events` unauthenticated → 401 (not the login redirect); EventSource requests are not saved as the
  post-login target (Spring Security already ignores `text/event-stream`). Payload drops participants' `sub`.
- **Pages**: htmx-ext-sse 2.2.4 vendored; `hx-trigger="every 20s, sse:task.* delay:200ms, …, hp:resync from:body"`.
  `app.js` lets only every third poll through while the stream is open and fires `hp:resync` after a reconnect.
  Kiosk and current-season leaderboard load htmx now (re-render with `hx-select`); kiosk keeps meta refresh 30.
- Test profile: random `hackspace.events.region` per context (cached contexts share the DB and would take each
  other's messages), 50 ms polls, small Hikari pools (the full suite on Postgres exhausted `max_connections=100`).

Verification (2026-12-09):
- `mvn package` on H2: 185 tests, 0 failures, 5 skipped (DB-gated). Whole suite against external databases
  (before `MemberTrackingTest` was added, so 184): PostgreSQL 17 184/0 failures (3 skipped:
  `ExternalDatabaseTest`, MySQL/MariaDB only), MySQL 8.4 184/0 (1 skipped: the Postgres LISTEN test), MariaDB 11.4 184/0 (1 skipped: same).
- Two instances on one database, webhook + log sinks, SSE readers on both, headless Chromium (`dev/e2e/sse.mjs`) on
  B while changing on A:
  - PostgreSQL, `postgres` transport: create on A → event on B's stream 84–358 ms after the request was sent (first,
    cold: 1.95 s), often before A's HTTP response; claim 276 ms. Chromium on B: index 731 ms, kiosk 642 ms, task page
    341 ms (6/6). 15 events: 15 webhook POSTs, 15 distinct ids, 0 duplicates, log sink split A 13 / B 2; both streams
    saw all 15; 0 ERROR lines. `kill -9` of the instance inside a (slow) webhook call: the other instance delivered the
    same event id again 1 s later (2 POSTs, same id: at least once, as documented).
  - MySQL 8.4, `jdbc` transport: B's stream 476–498 ms after create (first 1.18 s), claim 586 ms; Chromium on B
    1138 / 666 / 977 ms (6/6). 15 events, 15 POSTs, 0 duplicates; 0 ERROR lines.
- The two-instance and external-database runs predate two small fixes (poll thinning in `app.js`, no member upsert on
  async dispatch) and the H2 `DB_CLOSE_ON_EXIT=FALSE` default; the H2 runs include them.
- e2e on H2: scenario.mjs 62/62 with JS and 62/62 with `JS=off`, pages.mjs 32/32, htmx.mjs 38/38, sse.mjs 6/6; 0 ERROR
  lines in the app logs, shutdown included.

Open items:
- MQTT broadcast transport (only documented as future).
- No dead-letter table: given-up deliveries are only logged/counted. No "at most once" fast path per sink.
- A sink's `deliver` runs inside a DB transaction holding a pooled connection; a sink that hangs without a timeout
  holds it (and its queue) on that instance. Built-in sinks have timeouts.
- `jdbc` broadcast tolerates 10 s clock skew between instances (CREATED_DATE is the writer's clock).
- Postgres LISTEN: if the database is down, Spring Integration's subscriber logs an ERROR per reconnect attempt (we
  throttle attempts to one per 5 s).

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

## P2 designs

Design docs for the P2 items and for the streams' open questions are in [docs/design/](design/README.md). They're
written against `master` plus the unmerged stream-a…d branches, and reserve Flyway `V40–V89`. Each one ends with
questions for the humans, each with a recommended answer.

- [Image uploads](design/image-uploads.md): task and proof photos stored in the DB by default, re-encoded server-side with metadata stripped, and proof photos visible to members only.
- [Sensors SPI](design/sensors-spi.md): HTTP, HMAC and MQTT signals plus a `SensorSource` SPI that can complete a task, restart its cycle or flag it "needed now", with credit-next-human attribution and per-trigger CAS dedupe.
- [Streaks & badges](design/streaks-badges.md): streaks computed from completions, badge awards materialised per completion for the celebration page, and a new `task.badge` event.
- [Timer pausing](design/timer-pausing.md): global and per-task pauses through paused-time accounting (`lastDoneAt` never shifts), plus "needed now" and "disable".
- [Open questions](design/open-questions.md): recommendations on feed tokens, `/qr`, the outbox, MQTT defaults, co-claimer eligibility and kiosk urgency.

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
