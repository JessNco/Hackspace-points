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
  calendar quarter, your rank and how it changed, and when the task is next claimable. Each member picks a style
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
- **Front page:** tasks sorted by current points, leaderboards (30 days / all time) and recent activity.
  Leaderboards group by the IdP's `sub`, so renaming yourself doesn't split your score.

## Auth model

| Path | How you authenticate |
|---|---|
| `/`, `/t/**`, `/new` (HTML) | OIDC authorization-code login (session + CSRF). `GET /` and `GET /t/<slug>` are public unless `HACKSPACE_PUBLIC_READ=false`. |
| `/api/v1/**` (JSON) | `Authorization: Bearer <JWT>` from the same issuer. Stateless; session cookies are ignored. |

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

## Configuration

| Env var | Default | |
|---|---|---|
| `OIDC_ISSUER_URI` | `http://localhost:8180/realms/hackspace` | Same URL the browser uses, or `iss` validation fails |
| `OIDC_CLIENT_ID` / `OIDC_CLIENT_SECRET` | `hackspace-points` / – | Confidential client |
| `HACKSPACE_AUTHZ_MODE` | `roles` | `roles` or `uma` |
| `HACKSPACE_PUBLIC_READ` | `true` | Anonymous can view lists/task pages |
| `HACKSPACE_REQUIRED_AUDIENCE` | `hackspace-points` | Empty disables the audience check |
| `DATABASE_URL` / `DATABASE_USER` / `DATABASE_PASSWORD` | H2 file in `./data` | e.g. `jdbc:postgresql://db/points` (migrations verified on PostgreSQL 17) |
| `BIND_ADDRESS` / `PORT` | `127.0.0.1` / `8080` | Put it behind a TLS reverse proxy for real use |
| `HACKSPACE_TIME_ZONE` | JVM zone | Wall-clock times ("claimable at 14:05"), quarter boundaries, date fields |

The schema is managed by Flyway (`src/main/resources/db/migration`). It has been checked on H2 and PostgreSQL 17.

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
| `GET /api/v1/tasks`, `GET /api/v1/tasks/{slug}`, `GET /api/v1/leaderboard?days=30` | public (if public-read) |
| `POST /api/v1/tasks` `{"name","description","amount","unit":"HOURS|DAYS|WEEKS","basePoints","cap"}`, optional `curve`, `deadTimeSeconds`, `steepness`, `startMultiplier`, `extraFields` (on `PUT`, left-out optional fields stay unchanged) | manage |
| `PUT /api/v1/tasks/{slug}` | manage |
| `DELETE /api/v1/tasks/{slug}` | delete |
| `POST /api/v1/tasks/{slug}/claim`, optional body `{"coClaimers":["bob"],"data":{"use-by":"2026-12-12"}}`; `409` during dead time | claim |
| `GET /api/v1/me[?task=slug]` | any authenticated |
