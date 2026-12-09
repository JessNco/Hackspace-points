// htmx + PWA checks in real headless Chromium (JS on). Run after scenario.mjs on the same database
// (it uses "Water the plants" and removes "Restock the tea"). Needs dev/e2e/tok.sh (password grant) for
// out-of-band claims via the API. Dead time: every claim is followed by at least a minute in which the task
// can't be claimed again, so the script waits for claimability before each claim of the same task, and creates
// two tasks of its own (as bob) for the in-browser claims.
import { launch } from './cdp.mjs';
import { execFileSync } from 'node:child_process';
import { mkdirSync, rmSync } from 'node:fs';

const APP = process.env.APP_URL || 'http://localhost:8080';
const OUT = new URL('./shots/htmx/', import.meta.url).pathname;
rmSync(OUT, { recursive: true, force: true }); mkdirSync(OUT, { recursive: true });
const sleep = ms => new Promise(r => setTimeout(r, ms));

let n = 0, failures = 0;
const results = [];
function check(label, ok, detail = '') {
  results.push(`${ok ? 'PASS' : 'FAIL'}  ${label}${detail ? '  — ' + detail : ''}`);
  if (!ok) failures++;
}
const js = s => JSON.stringify(s);
async function shot(b, name) { await b.shot(`${OUT}${String(++n).padStart(2, '0')}-${name}.png`); }

const token = user => execFileSync(new URL('./tok.sh', import.meta.url).pathname, [user], { encoding: 'utf8' }).trim();
function apiClaim(user, slug) {
  const out = execFileSync('curl', ['-s', '-o', '/dev/null', '-w', '%{http_code}', '-X', 'POST',
    `${APP}/api/v1/tasks/${slug}/claim`, '-H', `Authorization: Bearer ${token(user)}`], { encoding: 'utf8' });
  return Number(out);
}
/** Creates a task as bob; returns its slug. */
async function apiCreate(body) {
  const r = await fetch(`${APP}/api/v1/tasks`, { method: 'POST', body: JSON.stringify(body),
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token('bob')}` } });
  const j = await r.json();
  if (!r.ok) throw new Error(`create ${body.name}: ${r.status} ${JSON.stringify(j)}`);
  return j.slug;
}
/** Waits until the task's dead time is over (public read API). */
async function waitClaimable(slug, maxMs = 150000) {
  for (const end = Date.now() + maxMs; Date.now() < end;) {
    const t = await (await fetch(`${APP}/api/v1/tasks/${slug}`)).json();
    if (t.claimable) return true;
    await sleep(Math.min(5000, Math.max(500, Date.parse(t.claimableAt) - Date.now() + 300)));
  }
  return false;
}
/** A marker on window: survives htmx swaps, gone after a real page load. */
const mark = b => b.eval(`window.__hpMarker = Math.random(); true`);
const marked = b => b.eval(`typeof window.__hpMarker === 'number'`);
async function waitFor(b, expr, ms = 30000) {
  for (const end = Date.now() + ms; Date.now() < end; await sleep(500)) {
    try { if (await b.eval(expr)) return true; } catch { /* navigating */ }
  }
  return false;
}
async function login(b, user) {
  await b.goto(APP + '/');
  await b.navAction(`[...document.querySelectorAll('header a')].find(a => a.textContent.trim()==='Log in').click()`);
  check(`[${user}] login link is a real navigation to Keycloak`, b.lastNav === 'load' && (await b.url()).startsWith('http://localhost:8180/'), await b.url());
  await b.eval(`document.querySelector('#username').value=${js(user)}; document.querySelector('#password').value=${js(user)}; true`);
  await b.navAction(`document.querySelector('#kc-login, [type=submit]').click()`);
}
async function logout(b) {
  await b.navAction(`document.querySelector('header form button').click()`);
  for (let i = 0; i < 20 && !(await b.url()).startsWith(APP); i++) await sleep(200);
}

const b = await launch({ port: Number(process.env.CDP_PORT || 9333) });
try {
  // two fresh tasks for the in-browser claims; they become claimable a minute after creation (the polling
  // checks below take longer than that)
  const stamp = Date.now().toString(36);
  const claimTask = await apiCreate({ name: `Htmx claim ${stamp}`, amount: 1, unit: 'HOURS', basePoints: 10, cap: 3,
    curve: 'LINEAR', deadTimeSeconds: 0 });
  const sessionTask = await apiCreate({ name: `Htmx session ${stamp}`, amount: 1, unit: 'HOURS', basePoints: 10, cap: 3,
    curve: 'LINEAR', deadTimeSeconds: 0 });

  // ---- htmx present, boosted navigation
  await b.goto(APP + '/');
  check('htmx 2.0.11 loaded (vendored, no CDN)', (await b.eval(`typeof htmx === 'object' && htmx.version`)) === '2.0.11'
    && (await b.eval(`[...document.scripts].every(s => !s.src || s.src.startsWith(location.origin))`)));
  check('index: no meta refresh active with JS (only inside <noscript>)',
    (await b.eval(`[...document.querySelectorAll('meta[http-equiv=refresh]')].every(m => m.closest('noscript'))`)));
  await mark(b);
  await b.navAction(`[...document.querySelectorAll('a')].find(a => a.textContent.includes('Water the plants')).click()`);
  check('boosted link: body swapped, no page load', b.lastNav === 'swap' && await marked(b), b.lastNav);
  check('boosted link: URL and title updated', (await b.url()).endsWith('/t/water-the-plants')
    && (await b.eval('document.title')) === 'Water the plants', await b.url());
  await b.eval(`document.getElementById('theme-toggle').click(); true`);
  const themed = await b.eval(`document.documentElement.dataset.theme + '|' + document.getElementById('theme-toggle').textContent`);
  check('theme toggle still works after a boosted swap', themed.startsWith('light|') && themed.includes('Light'), themed);
  await b.eval(`localStorage.removeItem('hp-theme'); document.documentElement.removeAttribute('data-theme'); true`);
  // no htmx history snapshots (historyCacheSize 0): Back must do a real reload of the previous page
  await b.navAction(`history.back(); true`);
  check('back button after a boosted link: full reload of the previous page', b.lastNav === 'load'
    && (await b.url()) === APP + '/' && (await b.eval(`!!document.querySelector('#task-list')`)), `${b.lastNav} ${await b.url()}`);
  check('no htmx history snapshot in localStorage', (await b.eval(`localStorage.getItem('htmx-history-cache')`)) === null);
  // pages that need a real load under a boosted body: non-HTML (e.g. calendar.ics, qr.svg) ...
  const addLink = href => b.eval(`(() => { const a = document.createElement('a'); a.id = 'probe'; a.href = ${js(href)};
      a.textContent = 'probe'; document.querySelector('main').append(a); htmx.process(a); return true; })()`);
  await addLink('/icons/icon.svg');
  await b.navAction(`document.getElementById('probe').click(); true`);
  check('boosted link to a non-HTML resource becomes a real navigation', b.lastNav === 'load' && (await b.url()).endsWith('/icons/icon.svg'),
    `${b.lastNav} ${await b.url()}`);
  // ... and pages whose <head> needs something the current page lacks (stream D: features.css, kiosk refresh)
  await b.goto(APP + '/');
  await b.eval(`document.querySelector('link[href$="app.css"]').setAttribute('href', '/css/app.css?old'); true`);
  await addLink('/t/water-the-plants');
  await b.navAction(`document.getElementById('probe').click(); true`);
  check('boosted link to a page needing another stylesheet becomes a real navigation', b.lastNav === 'load'
    && (await b.url()).endsWith('/t/water-the-plants'), `${b.lastNav} ${await b.url()}`);

  // ---- polling: index list + leaderboards, then task points, update without reload after out-of-band claims
  await b.goto(APP + '/');
  await mark(b);
  await b.eval(`window.__swaps = {}; document.addEventListener('htmx:afterSwap', e => {
      const id = e.detail.target && e.detail.target.id; window.__swaps[id] = (window.__swaps[id] || 0) + 1; }); true`);
  check('water the plants claimable before the out-of-band claim', await waitClaimable('water-the-plants'));
  check('API claim as bob (out of band)', apiClaim('bob', 'water-the-plants') === 200);
  check('index: leaderboards poll shows bob within 25s, no reload',
    await waitFor(b, `/Recently done[\\s\\S]*bob/.test(document.querySelector('#leaderboards').innerText)`, 25000) && await marked(b));
  check('index: task list re-polled and swapped in place', await waitFor(b, `window.__swaps['task-list'] >= 1`, 25000) && await marked(b),
    JSON.stringify(await b.eval('window.__swaps')));
  await shot(b, 'index-after-poll');

  await b.goto(APP + '/t/water-the-plants');
  await mark(b);
  check('task page: last done by bob', (await b.eval(`document.querySelector('#task-points').innerText`)).includes('Last done by bob'));
  // bob's claim started dead time: wait it out (the page keeps polling meanwhile)
  check('water the plants claimable again after bob', await waitClaimable('water-the-plants'));
  check('task page: no reload while waiting', await marked(b));
  check('API claim as alice (out of band)', apiClaim('alice', 'water-the-plants') === 200);
  check('task page: points block polled to "Last done by alice" within 25s, no reload',
    await waitFor(b, `document.querySelector('#task-points').innerText.includes('Last done by alice')`, 25000) && await marked(b));
  await shot(b, 'task-after-poll');

  // ---- alice: claim via htmx, boosted 403 page, expired session
  await login(b, 'alice');
  check('own claim task is claimable', await waitClaimable(claimTask));
  await b.goto(APP + '/t/' + claimTask);
  await mark(b);
  await b.navAction(`document.querySelector('form.claim-form button:not([disabled])').click()`);
  let t = await b.text();
  // style-independent markers (scenario.mjs switched alice to the stats style)
  check('claim via htmx: celebration swapped in, no reload', b.lastNav === 'swap' && await marked(b)
    && t.includes('Back to the task') && t.includes('Next claimable'), b.lastNav);
  check('claim via htmx: URL is the celebration page (PRG followed)',
    new RegExp(`/t/${claimTask}/done/\\d+$`).test(await b.url()), await b.url());
  await shot(b, 'claim-via-htmx');
  await b.goto(APP + '/t/' + claimTask);
  check('straight after the claim: button disabled with a countdown',
    (await b.eval(`!!document.querySelector('button[disabled]')`)) && (await b.text()).includes('Available in'));
  await b.navAction(`htmx.ajax('GET', '/new', {target: 'body', source: document.body}); true`);
  check('boosted request to a forbidden page shows the 403 page', (await b.text()).includes('Not allowed'));
  check('session task is claimable', await waitClaimable(sessionTask));
  await b.goto(APP + '/t/' + sessionTask);
  // the session disappears (expiry / server restart); the user then presses a button
  await b.send('Network.enable');
  await b.send('Network.deleteCookies', { name: 'SESSION', url: APP + '/' });
  await mark(b);
  await b.navAction(`document.querySelector('form.claim-form button:not([disabled])').click()`);
  t = await b.text();
  check('expired session + htmx POST: full-page reload (HX-Redirect), not a swapped login page', b.lastNav === 'load' && !(await marked(b)), b.lastNav);
  check('expired session: lands on the task page (logged out), never on a fragment',
    (await b.url()).endsWith('/t/' + sessionTask) && t.includes('Log in to claim'), await b.url());
  const hxAnon = await b.eval(`fetch('/fragments/task/water-the-plants/points', {headers: {'HX-Request': 'true'}}).then(r => r.status)`);
  check('public-read: fragment polls still work anonymously', hxAnon === 200, `status ${hxAnon}`);
  await b.send('Network.clearBrowserCookies'); // also drop alice's Keycloak SSO session

  // ---- carol: delete via hx-confirm
  await login(b, 'carol');
  await b.goto(APP + '/t/restock-the-tea');
  const frag = await b.eval(`fetch('/fragments/task/restock-the-tea/points').then(r => r.text())`);
  check('fragment has no controls even for an admin', !frag.includes('<form') && !frag.includes('_csrf'));
  await b.eval(`document.querySelector('details').open = true; true`);
  await mark(b);
  const dialogs = b.dialogs.length;
  await b.navAction(`document.querySelector('button.bad').click()`);
  t = await b.text();
  check('delete via htmx: hx-confirm dialog shown and accepted', b.dialogs.slice(dialogs).some(d => d.includes('Remove this task')), b.dialogs.slice(dialogs).join(' / '));
  check('delete via htmx: back on index with flash, no reload, URL pushed', b.lastNav === 'swap' && await marked(b)
    && (await b.url()) === APP + '/' && t.includes('Task removed') && !t.includes('Restock the tea'), `${b.lastNav} ${await b.url()}`);
  await shot(b, 'delete-via-htmx');

  // ---- PWA
  const man = await b.send('Page.getAppManifest');
  check('PWA: manifest found, Page.getAppManifest reports no errors', man.url.endsWith('/manifest.webmanifest') && man.errors.length === 0,
    JSON.stringify(man.errors));
  const parsed = JSON.parse(man.data);
  check('PWA: manifest has name, short_name, start_url, standalone, colours, 192/512 + maskable icons',
    parsed.name && parsed.short_name && parsed.start_url === '/' && parsed.display === 'standalone' && parsed.theme_color
    && parsed.background_color && ['192x192', '512x512'].every(s => parsed.icons.some(i => i.sizes === s && i.purpose === 'maskable'))
    && ['192x192', '512x512'].every(s => parsed.icons.some(i => i.sizes === s && i.purpose === 'any')));
  const sw = await b.eval(`navigator.serviceWorker.ready.then(r => r.active && r.active.scriptURL)`);
  check('PWA: service worker registered and active', sw === APP + '/sw.js', sw);
  try {
    const inst = await b.send('Page.getInstallabilityErrors');
    check('PWA: Page.getInstallabilityErrors is empty', inst.installabilityErrors.length === 0, JSON.stringify(inst.installabilityErrors));
  } catch (e) {
    check('PWA: Page.getInstallabilityErrors available', false, e.message);
  }
  // browse a few authenticated pages through the worker, then inspect what it stored
  await b.goto(APP + '/t/water-the-plants'); await b.goto(APP + '/');
  await b.eval(`fetch('/fragments/tasks').then(r => r.text())`);
  const cached = await b.eval(`caches.keys().then(ks => Promise.all(ks.map(k => caches.open(k).then(c => c.keys()))))
      .then(ls => ls.flat().map(r => new URL(r.url).pathname))`);
  const bad = cached.filter(p => !/^\/(css|js|icons)\/|^\/(offline\.html|manifest\.webmanifest)$/.test(p));
  check('PWA: cache holds static assets only (no pages, /api, /fragments)', cached.length > 0 && bad.length === 0,
    bad.length ? 'unexpected: ' + bad.join(', ') : `${cached.length} entries`);
  // offline for the page AND the service worker (a separate CDP target with its own network stack)
  const { targetInfos } = await b.send('Target.getTargets', {}, null);
  const swTarget = targetInfos.find(x => x.type === 'service_worker' && x.url.startsWith(APP));
  const { sessionId: swSession } = await b.send('Target.attachToTarget', { targetId: swTarget.targetId, flatten: true }, null);
  const offline = on => Promise.all([b.session, swSession].map(async s => {
    await b.send('Network.enable', {}, s);
    await b.send('Network.emulateNetworkConditions', { offline: on, latency: 0, downloadThroughput: -1, uploadThroughput: -1 }, s);
  }));
  await offline(true);
  try {
    await b.goto(APP + '/t/water-the-plants');
    check('PWA: offline navigation shows the offline fallback page', (await b.text()).includes("You're offline"));
    await shot(b, 'offline');
  } finally {
    await offline(false);
  }
  await b.goto(APP + '/');
  await logout(b);
} catch (e) {
  check('htmx checks ran to completion', false, e.stack);
  try { await shot(b, 'crash'); } catch {}
} finally {
  await b.close();
}
console.log(results.join('\n'));
console.log(`\n${results.length - failures}/${results.length} checks passed; screenshots in ${OUT}`);
process.exit(failures ? 1 : 0);
