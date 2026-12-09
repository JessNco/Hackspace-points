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
