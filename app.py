#!/usr/bin/env python3
"""Hackspace Points: semi-regular tasks whose points ramp up the longer they're left undone.

Stdlib only (http.server + sqlite3). Run:  python3 app.py [--host 0.0.0.0] [--port 8080] [--db points.db]
"""
import argparse
import html
import os
import re
import sqlite3
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, urlparse

UNITS = {"hours": 3600, "days": 86400, "weeks": 604800}
DEFAULT_CAP = 3.0  # points stop growing at cap * base_points

SCHEMA = """
CREATE TABLE IF NOT EXISTS tasks (
    id INTEGER PRIMARY KEY,
    slug TEXT NOT NULL UNIQUE,
    name TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    interval_seconds INTEGER NOT NULL,
    base_points INTEGER NOT NULL,
    cap REAL NOT NULL DEFAULT 3.0,
    last_done_at REAL NOT NULL,
    created_at REAL NOT NULL,
    archived INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS completions (
    id INTEGER PRIMARY KEY,
    task_id INTEGER NOT NULL REFERENCES tasks(id),
    who TEXT NOT NULL,
    points INTEGER NOT NULL,
    done_at REAL NOT NULL
);
CREATE INDEX IF NOT EXISTS completions_task ON completions(task_id, done_at);
"""


# ---------------------------------------------------------------- points logic

def current_points(base_points, interval_seconds, last_done_at, now, cap=DEFAULT_CAP):
    """Linear ramp: 0 right after completion, base_points after one interval,
    keeps growing while overdue, capped at cap * base_points."""
    elapsed = max(0.0, now - last_done_at)
    ratio = min(elapsed / interval_seconds, cap)
    return int(round(base_points * ratio))


def due_ratio(interval_seconds, last_done_at, now):
    return max(0.0, now - last_done_at) / interval_seconds


# ---------------------------------------------------------------- storage

class Store:
    def __init__(self, path):
        self.path = path
        self.lock = threading.Lock()
        with self.conn() as c:
            c.executescript(SCHEMA)

    def conn(self):
        c = sqlite3.connect(self.path, timeout=10)
        c.row_factory = sqlite3.Row
        return c

    def unique_slug(self, c, name):
        base = re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")[:48] or "task"
        slug, n = base, 2
        while c.execute("SELECT 1 FROM tasks WHERE slug=?", (slug,)).fetchone():
            slug, n = f"{base}-{n}", n + 1
        return slug

    def create_task(self, name, description, interval_seconds, base_points, cap, now=None):
        now = time.time() if now is None else now
        with self.lock, self.conn() as c:
            slug = self.unique_slug(c, name)
            c.execute(
                "INSERT INTO tasks(slug,name,description,interval_seconds,base_points,cap,last_done_at,created_at)"
                " VALUES (?,?,?,?,?,?,?,?)",
                (slug, name, description, interval_seconds, base_points, cap, now, now),
            )
            return slug

    def update_task(self, slug, name, description, interval_seconds, base_points, cap):
        # Slug deliberately never changes, so printed URLs / QR codes keep working.
        with self.lock, self.conn() as c:
            c.execute(
                "UPDATE tasks SET name=?,description=?,interval_seconds=?,base_points=?,cap=? WHERE slug=?",
                (name, description, interval_seconds, base_points, cap, slug),
            )

    def archive_task(self, slug):
        with self.lock, self.conn() as c:
            c.execute("UPDATE tasks SET archived=1 WHERE slug=?", (slug,))

    def get_task(self, slug):
        with self.conn() as c:
            return c.execute("SELECT * FROM tasks WHERE slug=? AND archived=0", (slug,)).fetchone()

    def tasks(self):
        with self.conn() as c:
            return c.execute("SELECT * FROM tasks WHERE archived=0").fetchall()

    def complete(self, slug, who, now=None):
        """Atomically award current points and reset the timer. Returns points or None."""
        now = time.time() if now is None else now
        with self.lock, self.conn() as c:
            t = c.execute("SELECT * FROM tasks WHERE slug=? AND archived=0", (slug,)).fetchone()
            if not t:
                return None
            pts = current_points(t["base_points"], t["interval_seconds"], t["last_done_at"], now, t["cap"])
            c.execute("INSERT INTO completions(task_id,who,points,done_at) VALUES (?,?,?,?)",
                      (t["id"], who, pts, now))
            c.execute("UPDATE tasks SET last_done_at=? WHERE id=?", (now, t["id"]))
            return pts

    def history(self, task_id, limit=20):
        with self.conn() as c:
            return c.execute("SELECT * FROM completions WHERE task_id=? ORDER BY done_at DESC LIMIT ?",
                             (task_id, limit)).fetchall()

    def recent(self, limit=15):
        with self.conn() as c:
            return c.execute(
                "SELECT c.*, t.name AS task_name, t.slug AS task_slug FROM completions c"
                " JOIN tasks t ON t.id=c.task_id WHERE t.archived=0 ORDER BY c.done_at DESC LIMIT ?", (limit,)).fetchall()

    def leaderboard(self, since=0):
        with self.conn() as c:
            return c.execute(
                "SELECT who, SUM(points) AS total, COUNT(*) AS n FROM completions WHERE done_at>=?"
                " GROUP BY lower(who) ORDER BY total DESC, n DESC LIMIT 25", (since,)).fetchall()


# ---------------------------------------------------------------- rendering

e = lambda s: html.escape(str(s), quote=True)

CSS = """
:root{--bg:#14161a;--card:#1e2127;--fg:#e8e6e3;--mut:#8b919a;--acc:#ffb000;--ok:#4caf7a;--bad:#e5534b}
*{box-sizing:border-box}body{margin:0;font:16px/1.45 system-ui,sans-serif;background:var(--bg);color:var(--fg)}
a{color:var(--acc);text-decoration:none}a:hover{text-decoration:underline}
header{padding:14px 20px;border-bottom:1px solid #2a2e35;display:flex;gap:18px;align-items:baseline;flex-wrap:wrap}
header h1{margin:0;font-size:1.3rem}main{max-width:980px;margin:0 auto;padding:20px}
.grid{display:grid;grid-template-columns:2fr 1fr;gap:20px}@media(max-width:760px){.grid{grid-template-columns:1fr}}
.card{background:var(--card);border-radius:10px;padding:14px 16px;margin-bottom:12px}
.task{display:flex;justify-content:space-between;align-items:center;gap:12px}
.pts{font-size:1.8rem;font-weight:700;color:var(--acc);font-variant-numeric:tabular-nums;white-space:nowrap}
.big{font-size:4.5rem}.mut{color:var(--mut);font-size:.9rem}
.bar{height:6px;background:#2a2e35;border-radius:3px;overflow:hidden;margin-top:6px}
.bar>i{display:block;height:100%;background:var(--ok)}.over>i{background:var(--bad)}
table{width:100%;border-collapse:collapse}td,th{padding:4px 6px;text-align:left}th{color:var(--mut);font-weight:500}
td.r,th.r{text-align:right}
input,textarea,select,button{font:inherit;padding:8px 10px;border-radius:6px;border:1px solid #3a3f47;background:#111317;color:var(--fg)}
button{background:var(--acc);color:#111;border:0;font-weight:700;cursor:pointer}
button.bad{background:var(--bad);color:#fff}
form.stack{display:grid;gap:10px}form.row{display:flex;gap:8px;flex-wrap:wrap}
.flash{background:#24382c;border-left:4px solid var(--ok);padding:10px 14px;border-radius:6px;margin-bottom:14px}
"""


def page(title, body, refresh=False):
    meta = '<meta http-equiv="refresh" content="60">' if refresh else ""
    return f"""<!DOCTYPE html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">{meta}
<title>{e(title)}</title><style>{CSS}</style></head><body>
<header><h1><a href="/">🛠️ Hackspace Points</a></h1><a href="/">Tasks</a><a href="/new">+ New task</a></header>
<main>{body}</main>
<script>if(location.search.includes('msg='))history.replaceState(null,'',location.pathname)</script></body></html>"""


def human_duration(secs):
    secs = abs(secs)
    for unit, n in (("week", 604800), ("day", 86400), ("hour", 3600), ("minute", 60)):
        if secs >= n:
            v = secs / n
            v = int(v) if v >= 10 else round(v, 1)
            return f"{v:g} {unit}{'' if v == 1 else 's'}"
    return "moments"


def human_interval(secs):
    for unit, n in (("weeks", 604800), ("days", 86400), ("hours", 3600)):
        if secs % n == 0:
            v = secs // n
            return f"every {v} {unit[:-1] if v == 1 else unit}"
    return f"every {human_duration(secs)}"


def bar(ratio, cap):
    pct = min(ratio / cap, 1.0) * 100
    return f'<div class="bar{" over" if ratio >= 1 else ""}"><i style="width:{pct:.0f}%"></i></div>'


def status_text(t, now):
    r = due_ratio(t["interval_seconds"], t["last_done_at"], now)
    due_in = t["last_done_at"] + t["interval_seconds"] - now
    if r >= t["cap"]:
        return "maxed out 🔥 (overdue by " + human_duration(due_in) + ")"
    if due_in < 0:
        return "overdue by " + human_duration(due_in)
    return "due in " + human_duration(due_in)


def task_form(action, t=None, submit="Create task"):
    secs = t["interval_seconds"] if t else 7 * 86400
    unit = next((u for u in ("weeks", "days", "hours") if secs % UNITS[u] == 0), "hours")
    amount = secs // UNITS[unit] if secs % UNITS[unit] == 0 else round(secs / 3600, 2)
    opts = "".join(f'<option value="{u}"{" selected" if u == unit else ""}>{u}</option>' for u in UNITS)
    return f"""<form class="stack" method="post" action="{e(action)}">
<label>Name<br><input name="name" required maxlength="80" value="{e(t['name'] if t else '')}" style="width:100%"></label>
<label>Description<br><textarea name="description" rows="3" style="width:100%">{e(t['description'] if t else '')}</textarea></label>
<label>Routine interval<br><span style="display:flex;gap:8px">
<input name="amount" type="number" min="0.1" step="any" required value="{e(amount)}" style="width:8em">
<select name="unit">{opts}</select></span></label>
<label>Points when exactly due (base)<br><input name="base_points" type="number" min="1" required value="{e(t['base_points'] if t else 10)}"></label>
<label>Cap (multiple of base points it can grow to while overdue)<br>
<input name="cap" type="number" min="1" max="100" step="0.5" required value="{e(t['cap'] if t else DEFAULT_CAP)}"></label>
<div><button>{e(submit)}</button></div></form>"""


def pts_of(t, now):
    return current_points(t["base_points"], t["interval_seconds"], t["last_done_at"], now, t["cap"])


def render_index(store, now, flash=""):
    tasks = sorted(store.tasks(), key=lambda t: (-pts_of(t, now), t["name"].lower()))
    cards = []
    for t in tasks:
        r = due_ratio(t["interval_seconds"], t["last_done_at"], now)
        cards.append(f"""<div class="card"><div class="task"><div style="flex:1">
<a href="/t/{e(t['slug'])}"><b>{e(t['name'])}</b></a>
<div class="mut">{e(human_interval(t['interval_seconds']))} · {t['base_points']} pts base · {e(status_text(t, now))}</div>
{bar(r, t['cap'])}</div><div class="pts">{pts_of(t, now)}</div></div></div>""")
    if not cards:
        cards.append('<div class="card">No tasks yet. <a href="/new">Add one</a>.</div>')

    def lb(rows):
        return "".join(f"<tr><td>{i}</td><td>{e(r['who'])}</td><td class='r'>{r['total']}</td></tr>"
                       for i, r in enumerate(rows, 1)) or "<tr><td colspan=3 class='mut'>Nobody yet</td></tr>"

    recent = "".join(
        f"<tr><td>{e(c['who'])}</td><td><a href='/t/{e(c['task_slug'])}'>{e(c['task_name'])}</a></td>"
        f"<td class='r'>+{c['points']}</td></tr>" for c in store.recent()
    ) or "<tr><td class='mut'>Nothing done yet</td></tr>"
    fl = f'<div class="flash">{e(flash)}</div>' if flash else ""
    return page("Hackspace Points", f"""{fl}<div class="grid"><section>{''.join(cards)}</section>
<aside><div class="card"><h3 style="margin-top:0">🏆 Last 30 days</h3><table>{lb(store.leaderboard(now - 30 * 86400))}</table></div>
<div class="card"><h3 style="margin-top:0">All time</h3><table>{lb(store.leaderboard())}</table></div>
<div class="card"><h3 style="margin-top:0">Recently done</h3><table>{recent}</table></div></aside></div>""",
                refresh=True)


def render_task(store, t, now, flash=""):
    pts = pts_of(t, now)
    r = due_ratio(t["interval_seconds"], t["last_done_at"], now)
    hist = store.history(t["id"])
    rows = "".join(
        f"<tr><td>{e(c['who'])}</td><td class='mut'>{e(human_duration(now - c['done_at']))} ago</td>"
        f"<td class='r'>+{c['points']}</td></tr>" for c in hist
    ) or "<tr><td class='mut'>Never done yet</td></tr>"
    last = f"Last done by <b>{e(hist[0]['who'])}</b> {e(human_duration(now - hist[0]['done_at']))} ago" if hist \
        else f"Added {e(human_duration(now - t['created_at']))} ago, never done"
    fl = f'<div class="flash">{e(flash)}</div>' if flash else ""
    desc = f"<p>{e(t['description'])}</p>" if t["description"] else ""
    return page(t["name"], f"""{fl}<div class="card" style="text-align:center">
<h2 style="margin:.2em 0">{e(t['name'])}</h2>{desc}
<div class="pts big">{pts}</div><div class="mut">points up for grabs right now</div>
<div style="max-width:420px;margin:10px auto">{bar(r, t['cap'])}</div>
<div class="mut">{e(human_interval(t['interval_seconds']))} · {e(status_text(t, now))} · max {int(round(t['base_points'] * t['cap']))} pts</div>
<p>{last}</p>
<p class="mut">Permanent link (print it / QR it): <a id="perma" href="/t/{e(t['slug'])}">/t/{e(t['slug'])}</a></p>
<form class="row" method="post" action="/t/{e(t['slug'])}/done" style="justify-content:center">
<input name="who" placeholder="Your name" required maxlength="40" id="who">
<button>I did it! (+{pts})</button></form></div>
<div class="card"><h3 style="margin-top:0">History</h3><table>{rows}</table></div>
<details class="card"><summary>Edit / remove task</summary><div style="margin-top:12px">
{task_form('/t/' + t['slug'] + '/edit', t, 'Save changes')}
<form method="post" action="/t/{e(t['slug'])}/delete" style="margin-top:14px"
 onsubmit="return confirm('Remove this task? Points already earned are kept.')">
<button class="bad">Remove task</button></form></div></details>
<script>/* remember name between claims on this device */
const w=document.getElementById('who');w.value=localStorage.getItem('hp_who')||'';
w.form.addEventListener('submit',()=>localStorage.setItem('hp_who',w.value));
document.getElementById('perma').textContent=location.origin+'/t/{e(t['slug'])}';</script>""")


# ---------------------------------------------------------------- HTTP

def parse_task_fields(f):
    name = " ".join(f.get("name", "").split())[:80]
    try:
        amount = float(f.get("amount", ""))
        unit = UNITS[f.get("unit", "days")]
        base = int(f.get("base_points", ""))
        cap = float(f.get("cap", DEFAULT_CAP))
    except (ValueError, KeyError):
        return None
    if not (0 < amount < 1e6):
        return None
    interval = int(amount * unit)
    if not name or interval < 60 or not (1 <= base <= 1_000_000) or not (1 <= cap <= 100):
        return None
    return dict(name=name, description=f.get("description", "").strip()[:1000],
                interval_seconds=interval, base_points=base, cap=cap)


class Handler(BaseHTTPRequestHandler):
    store: Store = None

    def send(self, status, body, ctype="text/html; charset=utf-8"):
        data = body.encode()
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def redirect(self, loc):
        self.send_response(303)
        self.send_header("Location", loc)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def not_found(self):
        self.send(404, page("Not found", '<div class="card">No such task. <a href="/">Back to the list</a>.</div>'))

    def form(self):
        n = min(int(self.headers.get("Content-Length") or 0), 64 * 1024)
        q = parse_qs(self.rfile.read(n).decode("utf-8", "replace"))
        return {k: v[0] for k, v in q.items()}

    def do_GET(self):
        u = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(u.query).items()}
        parts = [p for p in u.path.split("/") if p]
        now = time.time()
        if not parts:
            return self.send(200, render_index(self.store, now, q.get("msg", "")))
        if parts == ["new"]:
            return self.send(200, page("New task", f'<div class="card"><h2 style="margin-top:0">New task</h2>'
                                                   f'{task_form("/new")}</div>'))
        if parts == ["healthz"]:
            return self.send(200, "ok", "text/plain")
        if len(parts) == 2 and parts[0] == "t":
            t = self.store.get_task(parts[1])
            return self.send(200, render_task(self.store, t, now, q.get("msg", ""))) if t else self.not_found()
        self.not_found()

    def do_POST(self):
        parts = [p for p in urlparse(self.path).path.split("/") if p]
        f = self.form()
        if parts == ["new"]:
            fields = parse_task_fields(f)
            if not fields:
                return self.send(400, page("Bad input", '<div class="card">Check the form: name, interval '
                                                        '(≥1 minute), points ≥1, cap 1–100. <a href="/new">Back</a></div>'))
            slug = self.store.create_task(**fields)
            return self.redirect(f"/t/{slug}?msg=" + quote("Task created. This page's URL is its permanent link."))
        if len(parts) == 3 and parts[0] == "t":
            slug, action = parts[1], parts[2]
            if not self.store.get_task(slug):
                return self.not_found()
            if action == "done":
                who = " ".join(f.get("who", "").split())[:40]
                if not who:
                    return self.redirect(f"/t/{slug}?msg=" + quote("Put your name in to claim the points!"))
                pts = self.store.complete(slug, who)
                return self.redirect(f"/t/{slug}?msg=" + quote(f"Nice one {who}! +{pts} points."))
            if action == "edit":
                fields = parse_task_fields(f)
                if not fields:
                    return self.redirect(f"/t/{slug}?msg=" + quote("Edit rejected: check the values."))
                self.store.update_task(slug, **fields)
                return self.redirect(f"/t/{slug}?msg=" + quote("Saved."))
            if action == "delete":
                self.store.archive_task(slug)
                return self.redirect("/?msg=" + quote("Task removed."))
        self.not_found()

    def log_message(self, fmt, *args):
        print(f"{self.address_string()} {fmt % args}", flush=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--host", default=os.environ.get("HP_HOST", "127.0.0.1"))
    ap.add_argument("--port", type=int, default=int(os.environ.get("HP_PORT", "8080")))
    ap.add_argument("--db", default=os.environ.get("HP_DB", "points.db"))
    a = ap.parse_args()
    Handler.store = Store(a.db)
    srv = ThreadingHTTPServer((a.host, a.port), Handler)
    print(f"Hackspace Points on http://{a.host}:{a.port}  (db: {a.db})", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
