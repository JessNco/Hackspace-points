// End-to-end UI walk-through in real headless Chromium against the app + dev Keycloak.
import { launch } from './cdp.mjs';
import { mkdirSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';

const APP = process.env.APP_URL || 'http://localhost:8080';
const OUT = new URL(process.env.SHOTS ? `./shots/${process.env.SHOTS}/` : './shots/', import.meta.url).pathname;
rmSync(OUT, { recursive: true, force: true }); mkdirSync(OUT, { recursive: true });

let n = 0, failures = 0;
const results = [];
function check(label, ok, detail = '') {
  results.push(`${ok ? 'PASS' : 'FAIL'}  ${label}${detail ? '  — ' + detail : ''}`);
  if (!ok) failures++;
}
const js = s => JSON.stringify(s);

async function shot(b, name) { const f = `${OUT}${String(++n).padStart(2, '0')}-${name}.png`; await b.shot(f); return f; }

async function keycloakLogin(b, user) {
  check(`[${user}] reached Keycloak login`, (await b.url()).startsWith('http://localhost:8180/realms/hackspace/'), await b.url());
  await b.eval(`document.querySelector('#username').value=${js(user)}; document.querySelector('#password').value=${js(user)}; true`);
  await b.navAction(`document.querySelector('#kc-login, [type=submit]').click()`);
}

async function logout(b) {
  await b.navAction(`document.querySelector('header form button').click()`);
  // RP-initiated logout bounces via Keycloak back to the app
  for (let i = 0; i < 20 && !(await b.url()).startsWith(APP); i++) await new Promise(r => setTimeout(r, 200));
}

async function loginViaHeader(b, user) {
  await b.goto(APP + '/');
  await b.navAction(`[...document.querySelectorAll('header a')].find(a => a.textContent.trim()==='Log in').click()`);
  await keycloakLogin(b, user);
}

// ---- stream A helpers: dead time, API claims, emulated media for theme / motion screenshots
const TOK = new URL('./tok.sh', import.meta.url).pathname;
const token = user => execFileSync(TOK, [user]).toString().trim();
async function apiTask(slug) { return (await fetch(`${APP}/api/v1/tasks/${slug}`)).json(); }
async function apiClaim(user, slug, body) {
  const r = await fetch(`${APP}/api/v1/tasks/${slug}/claim`, { method: 'POST',
    headers: { Authorization: `Bearer ${token(user)}`, ...(body ? { 'Content-Type': 'application/json' } : {}) },
    body: body ? JSON.stringify(body) : undefined });
  return { status: r.status, json: await r.json().catch(() => null) };
}
async function waitClaimable(slug, maxMs = 150000) {
  const t0 = Date.now();
  while (Date.now() - t0 < maxMs) {
    const t = await apiTask(slug);
    if (t.claimable) return true;
    await new Promise(r => setTimeout(r, Math.min(5000, Math.max(500, Date.parse(t.claimableAt) - Date.now() + 300))));
  }
  return false;
}
async function media(b, scheme, motion = 'no-preference') {
  await b.send('Emulation.setEmulatedMedia', { features: [
    { name: 'prefers-color-scheme', value: scheme }, { name: 'prefers-reduced-motion', value: motion }] });
}

const b = await launch({ port: Number(process.env.CDP_PORT || 9333) });
try {
  // ---- anonymous
  await b.goto(APP + '/');
  let t = await b.text();
  check('anon: index lists seeded tasks', t.includes('Water the plants') && t.includes('Empty the bins'));
  check('anon: no "+ New task" link', !t.includes('+ New task'));
  check('anon: header offers Log in', t.includes('Log in'));
  check(`page scripts ${b.jsOff ? 'off (htmx not loaded)' : 'on (htmx loaded)'}`, (await b.eval(`typeof htmx`)) === (b.jsOff ? 'undefined' : 'object'));
  await shot(b, 'index-anonymous');

  await b.navAction(`[...document.querySelectorAll('a')].find(a => a.textContent.includes('Water the plants')).click()`);
  t = await b.text();
  check('anon: task page via link', (await b.url()).endsWith('/t/water-the-plants'), await b.url());
  check('anon: shows "Log in to claim", no claim button', t.includes('Log in to claim') && !t.includes('I did it'));
  await shot(b, 'task-anonymous');

  // ---- alice (points-claim): log in from the task page, get bounced back, claim
  await b.navAction(`[...document.querySelectorAll('a')].find(a => a.textContent.includes('Log in to claim')).click()`);
  await shot(b, 'keycloak-login');
  await keycloakLogin(b, 'alice');
  t = await b.text();
  check('alice: bounced back to the task after login', (await b.url()).endsWith('/t/water-the-plants'), await b.url());
  check('alice: header shows alice', t.includes('alice') && t.includes('Log out'));
  check('alice: no edit/remove panel', !t.includes('Edit / remove'));
  check('alice: task page shows the curve preview (inline SVG)', await b.eval(`!!document.querySelector('figure.curve svg path.curve-line')`));

  // dead time: "Restock the tea" (2 days, auto dead time ~6h) was only just created
  await b.goto(APP + '/t/restock-the-tea');
  t = await b.text();
  check('alice: tea in dead time: disabled button + countdown', (await b.eval(`!!document.querySelector('button[disabled]')`))
      && /Available in \d/.test(t) && !t.includes('I did it! (+'), (t.match(/Available in[^\n]*/) || [''])[0]);
  await shot(b, 'task-dead-time-light');
  await media(b, 'dark');
  await shot(b, 'task-dead-time-dark');
  await media(b, 'light');
  const early = await apiClaim('alice', 'restock-the-tea');
  check('API: claim inside dead time is 409 with claimableAt', early.status === 409 && !!early.json?.claimableAt, `status ${early.status}`);
  // forge a UI claim during dead time: friendly message, no error page
  await b.eval(`(async () => { const tok = document.querySelector('header form [name=_csrf]').value;
      const f = document.createElement('form'); f.method = 'post'; f.action = '/t/restock-the-tea/done';
      f.innerHTML = '<input name=_csrf value="' + tok + '">'; document.body.append(f); f.submit(); })(), true`);
  await new Promise(r => setTimeout(r, 1200));
  t = await b.text();
  check('alice: UI claim inside dead time shows a friendly message', t.includes('Too soon') && (await b.url()).endsWith('/t/restock-the-tea'), (t.match(/Too soon[^\n]*/) || [''])[0]);
  await shot(b, 'task-too-soon');
  await media(b, 'dark');
  await shot(b, 'task-too-soon-dark');
  await media(b, 'light');

  // claim "Water the plants" once its (1-minute minimum) dead time is over
  check('water the plants becomes claimable', await waitClaimable('water-the-plants'));
  await b.goto(APP + '/t/water-the-plants');
  t = await b.text();
  const before = await b.eval(`document.querySelector('.pts.big').textContent.trim()`);
  check('alice: claim button visible once claimable', t.includes('I did it! (+'));
  await shot(b, 'task-alice-before-claim');
  await b.navAction(`[...document.querySelectorAll('button')].find(x => x.textContent.includes('I did it')).click()`);
  t = await b.text();
  check('alice: claim lands on the celebration page', /\/t\/water-the-plants\/done\/\d+$/.test(await b.url()), await b.url());
  check('alice: celebration shows points, quarter total, rank, next claimable',
      /Nice one alice!/.test(t) && /\+\d+/.test(t) && /Q\d \d{4} total/.test(t) && t.includes('Rank') && t.includes('Next claimable'),
      t.replace(/\s+/g, ' ').slice(0, 300) + ` (pot was ${before})`);
  check('alice: CSS confetti present (default style)', (await b.eval(`document.querySelectorAll('.confetti i').length`)) >= 30);
  await shot(b, 'celebration-confetti-light');
  await media(b, 'dark');
  await shot(b, 'celebration-confetti-dark');
  await media(b, 'light', 'reduce');
  check('alice: reduced motion hides the confetti', (await b.eval(`getComputedStyle(document.querySelector('.confetti')).display`)) === 'none');
  await shot(b, 'celebration-reduced-motion');
  await media(b, 'light');
  const celebrationUrl = await b.url();
  await b.goto(celebrationUrl);
  check('alice: celebration page is reloadable', (await b.status()) === 200 && (await b.text()).includes('Nice one alice!'));
  await b.goto(APP + '/t/water-the-plants');
  t = await b.text();
  check('alice: points reset to 0', (await b.eval(`document.querySelector('.pts.big').textContent.trim()`)) === '0');
  check('alice: straight after the claim the button is disabled with a countdown', (await b.eval(`!!document.querySelector('button[disabled]')`)) && t.includes('Available in'));
  check('alice: history shows alice', /History[\s\S]*alice/.test(t));
  await shot(b, 'task-alice-after-claim');

  // settings: pick another celebration style
  await b.navAction(`[...document.querySelectorAll('header a')].find(a => a.textContent.trim()==='Settings').click()`);
  t = await b.text();
  check('alice: settings page lists the celebration styles', t.includes('Confetti') && t.includes('Calm') && t.includes('Stats nerd'));
  await shot(b, 'settings');
  await media(b, 'dark');
  await shot(b, 'settings-dark');
  await media(b, 'light');
  await b.navAction(`document.querySelector('input[value=stats]').click(); document.querySelector('form.stack button').click()`);
  check('alice: style saved', (await b.text()).includes('Saved.') && await b.eval(`document.querySelector('input[value=stats]').checked`));
  await b.goto(celebrationUrl);
  t = await b.text();
  check('alice: celebration now uses the stats-nerd style', t.includes('Left undone for') && !(await b.eval(`!!document.querySelector('.confetti')`)));
  await shot(b, 'celebration-stats-light');
  await media(b, 'dark');
  await shot(b, 'celebration-stats-dark');
  await media(b, 'light');
  await b.goto(celebrationUrl + '?style=calm');
  check('alice: calm style renders (preview via ?style=)', (await b.text()).includes('Thank you, alice.') && !(await b.eval(`!!document.querySelector('.confetti')`)));
  await shot(b, 'celebration-calm-light');
  await media(b, 'dark');
  await shot(b, 'celebration-calm-dark');
  await media(b, 'light');
  await b.goto(APP + '/');
  t = await b.text();
  check('alice: leaderboard + recent show alice', /This season \(\d{4}-Q[1-4]\)[\s\S]*alice/.test(t) && /Recently done[\s\S]*alice/.test(t));
  check('alice: still no "+ New task"', !t.includes('+ New task'));
  await shot(b, 'index-alice');
  await b.goto(APP + '/new');
  t = await b.text();
  check('alice: /new is forbidden', (await b.status()) === 403 && t.includes('Not allowed'), `status ${await b.status()}`);
  check('alice: 403 page keeps the header (user + Log out)', t.includes('alice') && t.includes('Log out'));
  await shot(b, 'new-forbidden-alice');
  await logout(b);
  t = await b.text();
  check('alice: logout returns to app logged out', (await b.url()).startsWith(APP) && t.includes('Log in') && !t.includes('Log out'), await b.url());

  // ---- bob (points-manage): create + edit a task, validation errors
  await loginViaHeader(b, 'bob');
  t = await b.text();
  check('bob: "+ New task" link visible', t.includes('+ New task'));
  await b.navAction(`[...document.querySelectorAll('header a')].find(a => a.textContent.includes('New task')).click()`);
  await b.eval(`document.querySelector('[name=name]').value=''; document.querySelector('[name=amount]').value='-1';
                document.querySelector('form.stack').noValidate=true; true`);
  await b.navAction(`document.querySelector('form.stack button').click()`);
  t = await b.text();
  check('bob: invalid form shows field errors', (await b.eval(`document.querySelectorAll('.err').length`)) >= 2, t.match(/must[^\n]*/g)?.join(' | '));
  await shot(b, 'new-validation-errors');
  check('bob: new-task form has curve fields + SVG preview', await b.eval(`!!document.querySelector('[name=curve]') && !!document.querySelector('#curve-preview svg')`));
  await media(b, 'dark');
  await shot(b, 'new-form-dark');
  await media(b, 'light');
  await b.eval(`document.querySelector('[name=name]').value='Clean the 3D printer bed';
                document.querySelector('[name=description]').value='IPA wipe, check the PEI sheet';
                document.querySelector('[name=amount]').value='3'; document.querySelector('[name=unit]').value='DAYS';
                document.querySelector('[name=basePoints]').value='25'; document.querySelector('[name=cap]').value='2';
                document.querySelector('[name=curve]').value='STEP'; document.querySelector('[name=deadTimeAmount]').value='4';
                document.querySelector('[name=deadTimeUnit]').value='HOURS';
                document.querySelector('[name=fieldsSpec]').value='Nozzle temp: number'; true`);
  await b.navAction(`document.querySelector('form.stack button').click()`);
  t = await b.text();
  check('bob: created task lands on its permanent URL', (await b.url()).endsWith('/t/clean-the-3d-printer-bed'), await b.url());
  check('bob: shows interval + max points', t.includes('every 3 days') && t.includes('max 50 pts'));
  check('bob: curve + dead time saved', t.includes('Steps (one per interval)') && t.includes('dead time 4 hours'), (t.match(/Steps[^\n]*/) || [''])[0]);
  check('bob: "+ New task" in header on task page too', t.includes('+ New task'));
  check('bob: edit panel present, remove absent', t.includes('Edit / remove') && !(await b.eval(`!!document.querySelector('button.bad')`)));
  await shot(b, 'task-created-bob');
  await b.eval(`document.querySelector('details.card').open=true; document.querySelector('[name=name]').value='Clean the 3D printer bed & nozzle'; true`);
  await shot(b, 'task-edit-open-bob');
  await b.navAction(`document.querySelector('details form.stack button').click()`);
  t = await b.text();
  check('bob: rename keeps the slug', (await b.url()).endsWith('/t/clean-the-3d-printer-bed') && t.includes('Clean the 3D printer bed & nozzle') && t.includes('Saved.'), await b.url());
  await logout(b);

  // ---- dave (no roles)
  await loginViaHeader(b, 'dave');
  await b.goto(APP + '/t/water-the-plants');
  t = await b.text();
  check('dave: told he cannot claim, no button', t.includes("don't have permission to claim") && !t.includes('I did it'));
  await shot(b, 'task-dave-no-permission');
  // forge a claim POST with a valid CSRF token anyway: server must refuse
  const forged = await b.eval(`(async () => { const tok = document.querySelector('header form [name=_csrf]').value;
      const r = await fetch('/t/water-the-plants/done', {method:'POST', body:new URLSearchParams({_csrf: tok}), redirect:'manual'});
      return r.status; })()`);
  check('dave: forged claim POST (valid CSRF) refused', forged === 403, `status ${forged}`);
  const noCsrf = await b.eval(`fetch('/t/water-the-plants/done', {method:'POST', redirect:'manual'}).then(r => r.status)`);
  check('dave: POST without CSRF refused', noCsrf === 403, `status ${noCsrf}`);
  const apiWithCookie = await b.eval(`fetch('/api/v1/me').then(r => r.status)`);
  check('dave: session cookie does not authenticate /api', apiWithCookie === 401, `status ${apiWithCookie}`);
  await logout(b);

  // ---- carol (points-admin): joint claim with alice, extra data, then remove a task (confirm dialog)
  await loginViaHeader(b, 'carol');
  check('water the plants claimable again', await waitClaimable('water-the-plants'));
  await b.goto(APP + '/t/water-the-plants');
  check('carol: can add alice as co-claimer', await b.eval(`!!document.querySelector('input[name=coClaimers]')`)
      && (await b.text()).includes('Did it with someone?'));
  await b.eval(`document.querySelector('details.claim-with').open = true;
      [...document.querySelectorAll('.claim-with-list label')].find(l => l.textContent.includes('alice')).querySelector('input').checked = true; true`);
  await shot(b, 'task-joint-claim-form');
  await b.navAction(`[...document.querySelectorAll('button')].find(x => x.textContent.includes('I did it')).click()`);
  t = await b.text();
  check('carol: joint claim celebration names alice and the split', t.includes('Shared with') && t.includes('alice') && t.includes('was split'),
      (t.match(/Shared with[^\n]*/) || [''])[0]);
  await shot(b, 'celebration-joint');
  await b.goto(APP + '/t/water-the-plants');
  check('carol: history folds the joint claim ("with alice")', /carol\s*with alice/.test(await b.text()));

  check('milk claimable', await waitClaimable('buy-milk'));
  await b.goto(APP + '/t/buy-milk');
  check('carol: milk asks for use-by + brand', await b.eval(`!!document.querySelector('input[type=date][name="data.use-by"][required]') && !!document.querySelector('select[name="data.brand"]')`));
  const useBy = new Date(Date.now() + 5 * 86400000).toISOString().slice(0, 10);
  await b.eval(`document.querySelector('[name="data.use-by"]').value = ${js(useBy)}; document.querySelector('[name="data.brand"]').value = 'Lidl'; true`);
  await shot(b, 'task-extra-fields');
  await b.navAction(`[...document.querySelectorAll('button')].find(x => x.textContent.includes('I did it')).click()`);
  t = await b.text();
  check('carol: celebration shows the extra data', /Use by: \d+ \w{3}/.test(t) && t.includes('Brand: Lidl'), (t.match(/Use by[^\n]*/) || [''])[0]);
  await b.goto(APP + '/t/buy-milk');
  t = await b.text();
  check('carol: task page + history show the extra data', (t.match(/Use by: \d+ \w{3}/g) || []).length >= 2);
  const milk = await apiTask('buy-milk');
  check('API: use-by date drove the next due time', milk.dueAt && new Date(milk.dueAt).toISOString().slice(0, 10) <= useBy
      && Date.parse(milk.dueAt) > Date.now() + 3 * 86400000, milk.dueAt);
  await shot(b, 'task-milk-history');
  await media(b, 'dark');
  await shot(b, 'task-milk-history-dark');
  await media(b, 'light');
  await b.goto(APP + '/t/empty-the-bins');
  t = await b.text();
  check('carol: sees claim, edit and remove', t.includes('I did it') && t.includes('Edit / remove') && (await b.eval(`!!document.querySelector('button.bad')`)));
  await b.eval(`document.querySelector('details.card').open=true; true`);
  await shot(b, 'task-carol-admin');
  await b.navAction(`document.querySelector('button.bad').click()`);
  if (b.jsOff) { // no JS: a GET confirmation page, whose own form does the POST
    check('carol: no-JS confirmation page shown', new URL(await b.url()).pathname === '/t/empty-the-bins/delete' && (await b.text()).includes('Yes, remove task'), await b.url());
    await shot(b, 'delete-confirm-nojs');
    await b.navAction(`document.querySelector('#confirm-delete').click()`);
  } else {
    check('carol: confirm dialog shown and accepted', b.dialogs.some(d => d.includes('Remove this task')), b.dialogs.join(' / '));
  }
  t = await b.text();
  check('carol: removed, back on index with flash', (await b.url()) === APP + '/' && t.includes('Task removed') && !t.includes('Empty the bins'), await b.url());
  await shot(b, 'index-after-remove');
  await b.goto(APP + '/t/empty-the-bins');
  check('removed task page is 404', (await b.status()) === 404 && (await b.text()).includes('No such thing'), `status ${await b.status()}`);
  await shot(b, 'removed-task-404');
} catch (e) {
  check('scenario ran to completion', false, e.stack);
  try { await shot(b, 'crash'); } catch {}
} finally {
  await b.close();
}
console.log(results.join('\n'));
console.log(`\n${results.length - failures}/${results.length} checks passed; screenshots in ${OUT}`);
process.exit(failures ? 1 : 0);
