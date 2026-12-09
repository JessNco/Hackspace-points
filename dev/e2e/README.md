# Browser end-to-end test (headless Chromium)

This drives a real headless Chromium over the DevTools protocol. It logs in through the dev Keycloak's own login form
as alice, bob, dave and carol, and checks what each one can see and do. It saves a screenshot of every step to
`dev/e2e/shots/`.

It needs `chromium` on the PATH, Node 20+ (it uses `--experimental-websocket`), the dev Keycloak from
`dev/compose.yaml`, and the app running on :8080 in the default `roles` mode with an empty database.

```sh
dev/e2e/seed.sh                       # creates demo tasks as bob via the API
sleep 90                              # optional: let "Water the plants" (3-minute interval) build up a pot
node --experimental-websocket --no-warnings dev/e2e/scenario.mjs
# other instance: APP_URL=http://localhost:8081 CDP_PORT=9341 (seed.sh honours APP_URL too)
```

The scenario removes "Empty the bins" and creates "Clean the 3D printer bed", so reset the database before
running it again. New tasks start inside their dead time (at least one minute), so the scenario waits until
"Water the plants" and "Buy milk" are claimable. A run takes about three minutes. It also checks:
- the dead-time countdown and the 409
- the celebration page, including reduced motion and the stats style
- a joint claim
- extra data
It takes light and dark screenshots via `Emulation.setEmulatedMedia`, and uses `tok.sh` for the API claims.


Switches (read by `cdp.mjs`, so they work for every script):

- `JS=off`: disable page scripts (CDP `Emulation.setScriptExecutionDisabled`). The app must pass the whole scenario
  this way too; that is the progressive-enhancement acceptance test. DevTools evaluations still run.
- `THEME=dark` / `THEME=light`: emulate `prefers-color-scheme` for screenshots.
- `SHOTS=<name>` (scenario.mjs): write screenshots to `shots/<name>/` so runs don't overwrite each other.

`navAction` waits for either a real page load or an htmx swap of the whole `<body>` (boosted links/forms), so
the same scenario drives both modes.

```sh
JS=off SHOTS=js-off node --experimental-websocket --no-warnings dev/e2e/scenario.mjs   # fresh DB + seed first
SHOTS=js-on         node --experimental-websocket --no-warnings dev/e2e/scenario.mjs   # fresh DB + seed first
node --experimental-websocket --no-warnings dev/e2e/pages.mjs  # stream D pages; needs "Restock the tea", so before htmx.mjs
node --experimental-websocket --no-warnings dev/e2e/htmx.mjs   # same DB, last: it deletes "Restock the tea"
```

`sse.mjs` checks live updates (server-sent events, JS on, anonymous under public-read): the front page, the kiosk and
a task page must show a task created, renamed and claimed through the API within `MAX_MS` (default 3000 ms), without a
reload and long before the 20 s fallback poll. It creates and removes its own task and waits out the 1-minute dead
time once, so it takes about 80 s and works on any database state. `CHANGE_URL` makes the changes on another
instance (same database) to test the broadcast transport:

```sh
node --experimental-websocket --no-warnings dev/e2e/sse.mjs
APP_URL=http://localhost:8082 CHANGE_URL=http://localhost:8081 CDP_PORT=9345 node --experimental-websocket --no-warnings dev/e2e/sse.mjs
```

`htmx.mjs` checks the JS-only behaviour: boosted navigation without a reload, polling that updates points after
out-of-band API claims (it uses `tok.sh`), claim and delete via htmx, the boosted 403 page, an expired session
turning into a full-page reload, and the PWA (manifest and installability via CDP, service worker, cache contents,
offline page). It takes about 2.5 minutes, because it waits for real 20 s polls and for dead time: it waits until
"Water the plants" is claimable before each out-of-band claim, and creates two tasks of its own (as bob) for the
in-browser claims, which land on the celebration page (`/t/<slug>/done/<id>`).

Timing-based waits (dead time, polling) use wall-clock deadlines. If the machine suspends the run (e.g. the
GPU_MEASURING yield on the dev laptop), a wait can time out: rerun on a fresh database rather than debugging it.
