// Minimal Chrome DevTools Protocol driver for headless Chromium (Node 20 + --experimental-websocket).
// Env switches: JS=off disables page scripts (CDP Emulation.setScriptExecutionDisabled; DevTools evals still run),
// THEME=dark|light emulates prefers-color-scheme.
import { spawn } from 'node:child_process';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const sleep = ms => new Promise(r => setTimeout(r, ms));

export async function launch({ port = 9333, profileDir } = {}) {
  const dir = profileDir || mkdtempSync(join(tmpdir(), 'hp-chromium-'));
  const proc = spawn('chromium', [
    '--headless=new', `--remote-debugging-port=${port}`, `--user-data-dir=${dir}`,
    '--no-first-run', '--no-default-browser-check', '--window-size=1280,900', 'about:blank',
  ], { stdio: 'ignore' });
  let info;
  for (let i = 0; i < 100 && !info; i++) {
    try { info = await (await fetch(`http://127.0.0.1:${port}/json/version`)).json(); } catch { await sleep(100); }
  }
  if (!info) throw new Error('chromium did not start');
  const ws = new WebSocket(info.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
  const b = new Browser(ws, proc);
  await b.init();
  return b;
}

class Browser {
  constructor(ws, proc) {
    this.ws = ws; this.proc = proc; this.id = 0; this.pending = new Map(); this.listeners = [];
    ws.onmessage = ev => {
      const msg = JSON.parse(ev.data);
      if (msg.id && this.pending.has(msg.id)) {
        const { res, rej } = this.pending.get(msg.id); this.pending.delete(msg.id);
        msg.error ? rej(new Error(msg.error.message)) : res(msg.result);
      } else if (msg.method) {
        for (const l of this.listeners) l(msg);
      }
    };
  }
  send(method, params = {}, sessionId = this.session) {
    const id = ++this.id;
    this.ws.send(JSON.stringify({ id, method, params, ...(sessionId ? { sessionId } : {}) }));
    return new Promise((res, rej) => this.pending.set(id, { res, rej }));
  }
  once(method, timeout = 15000, filter = () => true) {
    return this.onceAny([method], timeout, filter).then(m => m.params);
  }
  /** First event of any of the given methods (for this page session); the listener is always removed. */
  onceAny(methods, timeout = 15000, filter = () => true) {
    return new Promise((res, rej) => {
      const t = setTimeout(() => { this.listeners = this.listeners.filter(x => x !== l); rej(new Error('timeout ' + methods.join('|'))); }, timeout);
      const l = m => { if (methods.includes(m.method) && m.sessionId === this.session && filter(m)) {
        clearTimeout(t); this.listeners = this.listeners.filter(x => x !== l); res(m); } };
      this.listeners.push(l);
    });
  }
  async init() {
    const { targetId } = await this.send('Target.createTarget', { url: 'about:blank' }, null);
    ({ sessionId: this.session } = await this.send('Target.attachToTarget', { targetId, flatten: true }, null));
    await this.send('Page.enable'); await this.send('Runtime.enable');
    await this.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });
    this.jsOff = process.env.JS === 'off';
    if (this.jsOff) await this.send('Emulation.setScriptExecutionDisabled', { value: true });
    if (process.env.THEME) {
      await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: process.env.THEME }] });
    }
    // htmx swaps <body> without a load event: report whole-page swaps through a binding. Inert with JS=off.
    await this.send('Runtime.addBinding', { name: '__hpBodySwapped' });
    await this.send('Page.addScriptToEvaluateOnNewDocument', { source:
      `document.addEventListener('htmx:afterSettle', e => { if (e.detail.target === document.body) __hpBodySwapped('1'); });` });
    this.dialogs = [];
    this.listeners.push(m => {
      if (m.method === 'Page.javascriptDialogOpening' && m.sessionId === this.session) {
        this.dialogs.push(m.params.message);
        this.send('Page.handleJavaScriptDialog', { accept: true });
      }
    });
  }
  async goto(url) {
    const loaded = this.once('Page.loadEventFired');
    await this.send('Page.navigate', { url });
    await loaded; await sleep(150);
  }
  async eval(expr) {
    const r = await this.send('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true });
    if (r.exceptionDetails) throw new Error('eval failed: ' + (r.exceptionDetails.exception?.description || r.exceptionDetails.text));
    return r.result.value;
  }
  /**
   * Run an action that triggers a navigation (click/submit) and wait for the new page: either a real page load
   * (no JS, login redirects, HX-Redirect) or an htmx swap of the whole body (boosted links/forms, hx-target=body).
   */
  async navAction(expr) {
    const done = this.onceAny(['Page.loadEventFired', 'Runtime.bindingCalled'], 15000,
      m => m.method !== 'Runtime.bindingCalled' || m.params.name === '__hpBodySwapped');
    done.catch(() => {});
    await this.eval(expr);
    const ev = await done;
    this.lastNav = ev.method === 'Page.loadEventFired' ? 'load' : 'swap';
    await sleep(200);
  }
  url() { return this.eval('location.href'); }
  text() { return this.eval('document.body.innerText'); }
  async status() { // HTTP status of the current document via Navigation Timing
    return this.eval("performance.getEntriesByType('navigation')[0]?.responseStatus ?? 0");
  }
  async shot(path, fullPage = true) {
    let clip;
    if (fullPage) {
      const { cssContentSize } = await this.send('Page.getLayoutMetrics');
      clip = { x: 0, y: 0, width: 1280, height: Math.min(Math.ceil(cssContentSize.height), 2400), scale: 1 };
    }
    const { data } = await this.send('Page.captureScreenshot', { format: 'png', ...(clip ? { clip, captureBeyondViewport: true } : {}) });
    writeFileSync(path, Buffer.from(data, 'base64'));
  }
  async close() { try { await this.send('Browser.close', {}, null); } catch {} this.proc.kill(); }
}
