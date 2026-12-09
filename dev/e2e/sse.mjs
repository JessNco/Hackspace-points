// Live updates (SSE) in real headless Chromium, JS on. Pages on APP_URL must update within seconds, without a reload
// and long before the 20 s fallback poll, when something changes through the API on CHANGE_URL (default: the same
// instance; point it at a second instance on the same database to test the broadcast transport).
// Anonymous browsing, so it needs public-read (the default). Creates its own task as bob and claims it as alice
// (after the 1-minute minimum dead time), so it takes about 80 s. Any database state is fine.
//
//   node --experimental-websocket --no-warnings dev/e2e/sse.mjs
//   APP_URL=http://localhost:8082 CHANGE_URL=http://localhost:8081 MAX_MS=3000 node ... dev/e2e/sse.mjs
import { launch } from './cdp.mjs';
import { execFileSync } from 'node:child_process';

const APP = process.env.APP_URL || 'http://localhost:8080';
const CHANGE = process.env.CHANGE_URL || APP;
const MAX_MS = Number(process.env.MAX_MS || 3000);
const sleep = ms => new Promise(r => setTimeout(r, ms));

let failures = 0;
const results = [], latencies = {};
function check(label, ok, detail = '') {
  results.push(`${ok ? 'PASS' : 'FAIL'}  ${label}${detail ? '  — ' + detail : ''}`);
  if (!ok) failures++;
}
const token = user => execFileSync(new URL('./tok.sh', import.meta.url).pathname, [user], { encoding: 'utf8' }).trim();
async function api(method, path, user, body) {
  const r = await fetch(CHANGE + path, { method, body: body && JSON.stringify(body),
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token(user)}` } });
  const text = await r.text();
  if (!r.ok) throw new Error(`${method} ${path}: ${r.status} ${text}`);
  return text ? JSON.parse(text) : null;
}
/** Polls a page expression every 25 ms; returns elapsed ms or -1. */
async function waitFast(b, expr, ms) {
  const t0 = Date.now();
  for (const end = t0 + ms; Date.now() < end; await sleep(25)) {
    try { if (await b.eval(expr)) return Date.now() - t0; } catch { /* navigating */ }
  }
  return -1;
}
const mark = b => b.eval(`window.__hpMarker = Math.random(); true`);
const marked = b => b.eval(`typeof window.__hpMarker === 'number'`);
async function openLive(b, path) {
  await b.goto(APP + path);
  const ok = await waitFast(b, `window.__sseOpen > 0`, 10000);
  check(`${path}: event stream open`, ok >= 0);
  await mark(b);
}

if (process.env.JS === 'off') {
  console.log('sse.mjs needs JavaScript (live updates are an enhancement); nothing to do with JS=off');
  process.exit(0);
}

const b = await launch({ port: Number(process.env.CDP_PORT || 9335) });
try {
  await b.send('Page.addScriptToEvaluateOnNewDocument', { source:
    `document.addEventListener('htmx:sseOpen', () => { window.__sseOpen = Date.now(); });` });
  const name = `Live update ${Date.now() % 100000}`;
  const body = { name, amount: 1, unit: 'DAYS', basePoints: 10, cap: 2, deadTimeSeconds: 0 };

  // 1. front page: a task created elsewhere appears (task.created)
  await openLive(b, '/');
  let t0 = Date.now();
  const created = await api('POST', '/api/v1/tasks', 'bob', body);
  const slug = created.slug;
  let ms = await waitFast(b, `document.querySelector('#task-list').innerText.includes(${JSON.stringify(name)})`, 15000);
  latencies['index task.created'] = ms < 0 ? -1 : Date.now() - t0; // from before the API call
  check(`index: new task listed within ${MAX_MS} ms, no reload`, ms >= 0 && latencies['index task.created'] <= MAX_MS
    && await marked(b), `${latencies['index task.created']} ms`);

  // 2. kiosk: a rename elsewhere shows up (task.updated)
  await openLive(b, '/kiosk');
  const renamed = name + ' (renamed)';
  t0 = Date.now();
  await api('PUT', `/api/v1/tasks/${slug}`, 'bob', { ...body, name: renamed });
  ms = await waitFast(b, `document.querySelector('#kiosk-live').innerText.includes(${JSON.stringify(renamed)})`, 15000);
  latencies['kiosk task.updated'] = ms < 0 ? -1 : Date.now() - t0;
  check(`kiosk: renamed task shown within ${MAX_MS} ms, no reload`, ms >= 0 && latencies['kiosk task.updated'] <= MAX_MS
    && await marked(b), `${latencies['kiosk task.updated']} ms`);

  // 3. task page: a claim elsewhere shows "Last done by alice" (task.claimed); wait out the minimum dead time
  for (let i = 0; i < 90; i++) {
    const t = await (await fetch(`${CHANGE}/api/v1/tasks/${slug}`)).json();
    if (t.claimable) break;
    await sleep(1000);
  }
  await openLive(b, `/t/${slug}`);
  t0 = Date.now();
  await api('POST', `/api/v1/tasks/${slug}/claim`, 'alice');
  ms = await waitFast(b, `/Last done by\\s*alice/.test(document.querySelector('#task-points').innerText)`, 15000);
  latencies['task page task.claimed'] = ms < 0 ? -1 : Date.now() - t0;
  check(`task page: claim shown within ${MAX_MS} ms, no reload`, ms >= 0 && latencies['task page task.claimed'] <= MAX_MS
    && await marked(b), `${latencies['task page task.claimed']} ms`);

  // clean up
  await api('DELETE', `/api/v1/tasks/${slug}`, 'carol');
} finally {
  await b.close();
}
console.log(results.join('\n'));
console.log('latencies (ms):', JSON.stringify(latencies));
console.log(`\n${results.length - failures}/${results.length} passed`);
process.exit(failures ? 1 : 0);
