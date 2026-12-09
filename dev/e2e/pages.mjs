// Stream D browser checks: kiosk, leaderboard, QR sheet (screen + print), calendar and QR endpoints.
// Run after seed.sh (and optionally scenario.mjs) against an app with public-read on:
//   APP_URL=http://localhost:8084 CDP_PORT=9344 node --experimental-websocket --no-warnings dev/e2e/pages.mjs
// It seeds two 1-minute tasks and waits ~75 s so overdue and maxed tiles exist.
import { launch } from './cdp.mjs';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';

const APP = process.env.APP_URL || 'http://localhost:8080';
const HERE = new URL('./', import.meta.url).pathname;
const OUT = HERE + 'shots/pages/';
mkdirSync(OUT, { recursive: true });
const WAIT = Number(process.env.PAGES_WAIT_MS ?? 75000);

let failures = 0;
const results = [];
function check(label, ok, detail = '') {
  results.push(`${ok ? 'PASS' : 'FAIL'}  ${label}${detail ? '  — ' + detail : ''}`);
  if (!ok) failures++;
}
const sleep = ms => new Promise(r => setTimeout(r, ms));
const tok = user => execFileSync(HERE + 'tok.sh', [user]).toString().trim();

async function api(method, path, user, body) {
  const r = await fetch(APP + path, {
    method, headers: { Authorization: 'Bearer ' + tok(user), 'Content-Type': 'application/json' },
    body: body ? JSON.stringify(body) : undefined,
  });
  return r;
}

async function media(b, { scheme = 'light', reduced = 'no-preference', type = '' } = {}) {
  await b.send('Emulation.setEmulatedMedia', {
    media: type,
    features: [{ name: 'prefers-color-scheme', value: scheme }, { name: 'prefers-reduced-motion', value: reduced }],
  });
}

// ---- data: one task that maxes out after a minute (cap 1) and one that is overdue but not maxed
const stamp = Date.now().toString(36).slice(-4);
const names = { maxed: `Wipe the bench ${stamp}`, over: `Sweep the floor ${stamp}` };
let r = await api('POST', '/api/v1/tasks', 'bob', { name: names.maxed, amount: 1 / 60, unit: 'HOURS', basePoints: 20, cap: 1 });
check('seed: cap-1 task created', r.status === 201, String(r.status));
r = await api('POST', '/api/v1/tasks', 'bob', { name: names.over, amount: 1 / 60, unit: 'HOURS', basePoints: 10, cap: 30 });
check('seed: long-ramp task created', r.status === 201, String(r.status));
const overSlug = (await r.json()).slug;
console.log(`waiting ${WAIT / 1000}s for tasks to become overdue…`);
await sleep(WAIT);
// some season points so the boards have content
// the tea has a ~6 h default dead time (12% of 2 days); drop it so carol can claim during the run
r = await api('PUT', '/api/v1/tasks/restock-the-tea', 'bob', { name: 'Restock the tea', amount: 2, unit: 'DAYS', basePoints: 5, cap: 2, deadTimeSeconds: 0 });
check('seed: bob removes the tea dead time', r.ok, String(r.status));
r = await api('POST', '/api/v1/tasks/restock-the-tea/claim', 'carol');
check('seed: carol claims the tea', r.ok, String(r.status));
r = await api('POST', '/api/v1/tasks/water-the-plants/claim', 'alice');
check('seed: alice claims the plants', r.ok, String(r.status));

// ---- non-browser endpoints
r = await fetch(APP + '/calendar.ics');
const ics = await r.text();
check('calendar: 200 text/calendar, public', r.status === 200 && (r.headers.get('content-type') || '').startsWith('text/calendar'),
  `${r.status} ${r.headers.get('content-type')}`);
check('calendar: CRLF only, VEVENT per task', !/[^\r]\n/.test(ics) && (ics.match(/BEGIN:VEVENT/g) || []).length >= 5);
check('calendar: no physical line over 75 octets',
  ics.split('\r\n').every(l => Buffer.byteLength(l, 'utf8') <= 75));
r = await fetch(`${APP}/t/${overSlug}/qr.svg`);
const svg = await r.text();
check('qr.svg: 200 image/svg+xml', r.status === 200 && (r.headers.get('content-type') || '').startsWith('image/svg+xml'));
check('qr.svg: black on white', svg.includes('fill="#fff"') && svg.includes('fill="#000"'));
r = await fetch(APP + '/api/v1/leaderboard?season=current');
const board = await r.json();
check('api: ?season=current lists claimers', r.ok && board.some(e => e.userName === 'carol'), JSON.stringify(board));
r = await fetch(APP + '/api/v1/leaderboard?season=bogus');
check('api: bad season is 400', r.status === 400, String(r.status));
r = await fetch(APP + '/api/v1/leaderboard?days=30');
check('api: days still works', r.ok);

const b = await launch({ port: Number(process.env.CDP_PORT || 9333) });
try {
  // ---- index sidebar
  await b.goto(APP + '/');
  let t = await b.text();
  check('index: "This season (YYYY-Qn)" heading', /This season \(\d{4}-Q[1-4]\)/.test(t));
  check('index: links to kiosk / QR / calendar', t.includes('Kiosk') && t.includes('QR sheet') && t.includes('Calendar'));

  // ---- kiosk
  for (const scheme of ['light', 'dark']) {
    await media(b, { scheme });
    await b.send('Emulation.setDeviceMetricsOverride', { width: 1920, height: 1080, deviceScaleFactor: 1, mobile: false });
    await b.goto(APP + '/kiosk');
    await b.shot(`${OUT}kiosk-${scheme}.png`, false);
  }
  const k = await b.eval(`(() => {
    const tiles = [...document.querySelectorAll('.k-tile')].map(e => ({
      name: e.querySelector('.k-name')?.textContent.trim(), cls: e.className,
      qr: !!e.querySelector('.k-qr svg'), anim: getComputedStyle(e).animationName,
      nameSize: parseFloat(getComputedStyle(e.querySelector('.k-name')).fontSize) }));
    return { tiles, refresh: document.querySelector('meta[http-equiv=refresh]')?.content,
             board: document.querySelector('.k-board')?.innerText, header: !!document.querySelector('header') };
  })()`);
  const idx = n => k.tiles.findIndex(x => x.name === n);
  const maxed = k.tiles[idx(names.maxed)], over = k.tiles[idx(names.over)];
  check('kiosk: public, no site header, meta refresh 30', !k.header && k.refresh === '30', `refresh=${k.refresh}`);
  check('kiosk: maxed tile pulses', maxed && /maxed/.test(maxed.cls) && maxed.anim === 'k-pulse', JSON.stringify(maxed));
  check('kiosk: overdue tile highlighted with QR', over && /urgent/.test(over.cls) && over.qr, JSON.stringify(over));
  check('kiosk: maxed/overdue sorted before fresh tasks',
    idx(names.maxed) >= 0 && idx(names.maxed) < idx('Clean the laser cutter lens') && idx(names.over) < idx('Clean the laser cutter lens'));
  check('kiosk: fresh task has no QR', !k.tiles[idx('Clean the laser cutter lens')]?.qr);
  check('kiosk: names big enough for across the room (>= 32px at 1080p)', maxed && maxed.nameSize >= 32, String(maxed?.nameSize));
  check('kiosk: season leaderboard shows claimers', /🏆 \d{4}-Q[1-4]/.test(k.board) && k.board.includes('carol'), k.board);
  // stored per-device override (header toggle) applies on the header-less kiosk too
  await media(b, { scheme: 'light' });
  await b.eval(`localStorage.setItem('hp-theme', 'dark'); true`);
  await b.goto(APP + '/kiosk');
  const forced = await b.eval(`[document.documentElement.dataset.theme, getComputedStyle(document.body).backgroundColor]`);
  check('kiosk: stored dark theme applies under light OS', forced[0] === 'dark' && forced[1] === 'rgb(20, 22, 26)', JSON.stringify(forced));
  await b.eval(`localStorage.removeItem('hp-theme'); true`);
  await b.goto(APP + '/kiosk');
  await media(b, { scheme: 'light', reduced: 'reduce' });
  const anim = await b.eval(`getComputedStyle(document.querySelector('.k-tile.maxed')).animationName`);
  check('kiosk: no pulse with prefers-reduced-motion', anim === 'none', anim);
  await b.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });

  // ---- leaderboard
  for (const scheme of ['light', 'dark']) {
    await media(b, { scheme });
    await b.goto(APP + '/leaderboard');
    await b.shot(`${OUT}leaderboard-${scheme}.png`);
  }
  t = await b.text();
  check('leaderboard: season heading, selector, all time', /Season \d{4}-Q[1-4]/.test(t) && t.includes('All time')
    && await b.eval(`!!document.querySelector('select[name=season]')`));
  check('leaderboard: header link present', await b.eval(`[...document.querySelectorAll('header a')].some(a => a.textContent.trim()==='Leaderboard')`));
  await b.goto(APP + '/leaderboard?season=2020-Q1');
  t = await b.text();
  check('leaderboard: old season selectable, empty', t.includes('Season 2020-Q1') && t.includes('Nobody has claimed'));

  // ---- QR sheet
  await media(b, { scheme: 'dark' });
  await b.goto(APP + '/qr?perPage=4&size=L');
  await b.shot(`${OUT}qr-screen-dark.png`);
  const cards = await b.eval(`document.querySelectorAll('.qr-card').length`);
  check('qr: sheet shows a card per task', cards >= 5, String(cards));
  await media(b, { scheme: 'dark', type: 'print' });
  const pr = await b.eval(`({ header: getComputedStyle(document.querySelector('header')).display,
      form: getComputedStyle(document.querySelector('main')).display,
      bg: getComputedStyle(document.body).backgroundColor,
      outline: getComputedStyle(document.querySelector('.qr-card')).outlineStyle })`);
  check('qr print: header and controls hidden', pr.header === 'none' && pr.form === 'none', JSON.stringify(pr));
  check('qr print: white paper, dashed cut lines', pr.bg === 'rgb(255, 255, 255)' && pr.outline === 'dashed', JSON.stringify(pr));
  await b.shot(`${OUT}qr-print-media.png`);
  const { data } = await b.send('Page.printToPDF', { preferCSSPageSize: true, printBackground: true });
  writeFileSync(`${OUT}qr-sheet.pdf`, Buffer.from(data, 'base64'));
  const pdf = Buffer.from(data, 'base64').toString('latin1');
  const pages = (pdf.match(/\/Type\s*\/Page[^s]/g) || []).length;
  const expected = Math.ceil(cards / 4);
  check('qr print: PDF has ceil(cards/4) A4 pages', pages === expected, `pages=${pages} expected=${expected}`);
  check('qr print: A4 media box', /\/MediaBox\s*\[\s*0 0 59[45]\.\d* 84[12]\.\d*/.test(pdf) || /\/MediaBox\s*\[0 0 595 842\]/.test(pdf));
  await media(b, {});
} finally {
  await b.close();
}
console.log(results.join('\n'));
console.log(`\n${results.length - failures}/${results.length} checks passed; screenshots in ${OUT}`);
process.exit(failures ? 1 : 0);
