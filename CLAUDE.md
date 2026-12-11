# Hackspace Points: notes for Claude

See README.md for the architecture, configuration and API.

## Development requirements

- **Mobile and desktop, every role.** Every page must work well on phone (~375 px wide) and desktop, for admins,
  task managers and members (and anonymous visitors under public-read). When you add or change a page, check it at
  both widths as each role that can see it, including role-only controls (edit, release, renew, delete).
  Dev realm users: dave (no claim), alice (member), bob (task manager), carol (admin); password = username.
- **Exception: the kiosk wall display** (`/kiosk`) is a fixed wall screen. It doesn't need mobile or per-role
  consideration.
- The UI must keep working without JavaScript (server-rendered forms, POST-redirect-GET); htmx only enhances.

## Working in this repo

- Tests: `mvn test` (no IdP needed). Two `ClaimMechanicsTest` tests assume the JVM runs in Europe/London:
  pass `-DargLine=-Duser.timezone=Europe/London` elsewhere.
- Schema changes are Flyway migrations: shared DDL in `src/main/resources/db/migration`, vendor-specific types in
  `db/vendor/{h2,postgresql,mysql,mariadb}`; add the new version to `MigrationLayoutTest`.
