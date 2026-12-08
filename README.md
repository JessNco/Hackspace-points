# Hackspace Points

A silly little web app for semi-regular hackspace chores. Each task has a routine interval
and its points **ramp up over time** since it was last done, so neglected jobs become juicy.

- Points = `base × (time since last done ÷ interval)`, so 0 just after it's done and `base` when it's exactly due.
  It keeps growing while overdue, up to `cap × base` (default 3×).
- Whoever claims it gets whatever has built up, and the timer resets.
- Every task has a permanent URL, `/t/<slug>`, that's good for a QR code stuck on the bin or the laser cutter.
  Renaming a task never changes its URL.
- The front page lists tasks by current points, with leaderboards (last 30 days and all time) and recent activity.

No dependencies: just Python standard library (tested on 3.13) and SQLite.

## Run

```sh
python3 app.py                      # http://127.0.0.1:8080, data in ./points.db
python3 app.py --host 0.0.0.0 --port 8080 --db /var/lib/hackspace-points/points.db   # on the LAN
```

Env vars `HP_HOST`, `HP_PORT`, `HP_DB` work too. Tests: `python3 -m unittest -v`.

## Routes

| | |
|---|---|
| `GET /` | task list + leaderboards (auto-refreshes every minute) |
| `GET /new`, `POST /new` | add a task (interval in hours/days/weeks, base points, cap) |
| `GET /t/<slug>` | task page: current points, history, "I did it" button, edit/remove |
| `POST /t/<slug>/done` | claim (form field `who`); POST-only so link previews can't claim |
| `POST /t/<slug>/edit`, `/delete` | edit / archive (archived tasks keep their earned points) |

## Caveats

There is no auth: anyone who can reach it can add, edit or claim tasks, and names are free text (trust-based,
matched case-insensitively for the leaderboard). Keep it on the space's LAN or put it behind a reverse proxy with auth.
