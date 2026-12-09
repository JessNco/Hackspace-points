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
- Points: linear ramp with a cap (`domain/Points.java`). There's no dead time yet.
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

### Stream A: claim mechanics (owns Task/TaskService/Points)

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
