# Hearth 🔥

A tiny home chore app for two. It splits the house between you — a little every
day, never a mountain — and gives you a shared board for everything else the
house needs.

- **Today** — your short list and your partner's, tap to check off. When
  everything's done, the hearth is lit.
- **Week** — the whole week at a glance. Chores keep a fixed day (trash is
  always Tuesday); **who** does each one flips automatically every round, so
  it stays fair without anyone keeping score.
- **Board** — shared to-dos ("caulk the window", "renew the registration").
  Tags who added it, shows how long it's been sitting (30+ days turns amber,
  60+ red), optional due dates, who knocked it out, and a done history with
  monthly counts. Tap an item to say **I'm on it** (it floats to the top,
  showing who's on it and for how long) and to keep a running log of
  **updates & lessons learned** — the log stays readable from the Done list,
  so the big projects (the sauna, the yard) remember what you figured out.
- **Settings** (gear) — names, the chore list, a per-day load preview,
  backups, and JSON import for a whole new chore plan.

No accounts, no cloud. One zero-dependency Node server, one JSON file of data,
private to your Tailscale network. Missed chores just let go: Today only ever
shows today's list, so there's no guilt pile.

## Run it

```bash
node server.js          # → http://localhost:4747
```

That's it. No `npm install`, no build. Data lives in `data/db.json` (created on
first run from `seed.json`). Change the port with `PORT=5000 node server.js`.

## Set up on the Mac mini

1. **Install Node** (once): `brew install node` — or the installer from
   [nodejs.org](https://nodejs.org).
2. **Get the app:**
   ```bash
   git clone https://github.com/Aldo-XP/git_test.git ~/Hearth
   cd ~/Hearth
   ```
3. **Auto-start + keep-awake** (once):
   ```bash
   bash deploy/install.sh
   ```
   This installs a launchd agent (starts at login, restarts if it ever dies),
   sets the Mac to never sleep (`pmset`), and enables auto-restart after a
   power failure. Also turn on **automatic login** in System Settings →
   Users & Groups so a reboot brings everything back by itself.
4. **Tailscale**: with Tailscale running on the Mac mini and both phones,
   open `http://<mac-mini-name>:4747` from either phone (the machine name
   from the Tailscale app, e.g. `http://macmini:4747`).
5. **On each phone**: open it in Safari → Share → **Add to Home Screen**.
   First launch asks your names, then which of you holds that phone — once.

### Optional: HTTPS (nicer app install + works offline-ish)

```bash
tailscale serve --bg --https=8443 4747
```

Then use `https://<mac-mini-name>.<tailnet>.ts.net:8443` instead. HTTPS lets
the service worker cache the app shell, so the app still opens (with the last
data it saw) when the VPN toggle is off. (Port 8443 keeps it clear of anything
already served on 443 — undo with `tailscale serve --https=8443 off`.)

### Optional: no Tailscale on the phones (Funnel + invite link)

```bash
tailscale funnel --bg --https=8443 http://127.0.0.1:4747
```

This publishes the same URL to the open internet, so the app is protected by
an **invite key**: the server generates one into `data/key.txt` on first run
(it's printed in `data/hearth.log`). Share the app as

```
https://<mac-mini-name>.<tailnet>.ts.net:8443/?key=<the-key>
```

The first visit sets a long-lived cookie, so the plain URL works from then on
— but **install (Add to Home Screen) from the keyed link**, especially on
iPhone, so the installed app carries the key with it. Without the key,
visitors get a 401 "this hearth is private" page on every route; guesses are
throttled. Tailnet devices are trusted automatically and never need the key.
Rotate it: delete `data/key.txt`, restart Hearth, send a fresh link. Go back
to private: `tailscale funnel --https=8443 off` then re-run the serve command
above.

## Scripts and Claude

Everything the app does goes through two JSON endpoints, so a script (or Claude,
via the `/hearth` skill on the PC) can read and act on the board:

- `GET /api/state` — people, chores, this week's plan, the chore log, and `tasks`
  (each with `startedBy`/`startedAt` for "on it", `doneBy`/`doneAt`, and
  `updates[]` of `{id, ts, by, text}`).
- `POST /api/tasks` with `{op, ...}` — `add` (`title`, `notes`, `due`, `by`),
  `update` (`id`, `title`/`notes`/`due`), `start` / `stop` (`id`, `by`),
  `note` (`id`, `text`, `by`) / `unnote` (`id`, `noteId`), `done` / `reopen`
  (`id`, `by`), `delete` (`id`). Every call returns the fresh state.

From outside the tailnet, send the invite key as a cookie (`Cookie: hearthkey=…`)
rather than in the URL. `by` is `p1` or `p2`.

- `GET /api/today?person=p1` — one person's list for the current day (what the
  phone widget shows): `{date, person, people, items: [{key, choreId, name,
  minutes, done}]}`. `POST /api/log` with `view: "today", person` returns this
  instead of the whole state.

**The day turns over at 4 AM**, not midnight (`DAY_START_HOUR` in `server.js`,
mirrored in `public/app.js` and the widget). A chore checked off at 1 AM counts
for the evening before, and today's list doesn't change until morning.

**Today is just today.** A chore missed earlier in the week doesn't carry over
onto Today (app or widget). It lets go, wabi-sabi, so coming back after a
busy few days never means a wall of leftovers. The Week tab still shows the whole week.

## Phone widget (Android)

`android/` is a small Kotlin app whose whole job is a home-screen widget:

- A 2x2 square (it's always drawn square, centred in its cells; stretch it wide for
  full names), in Hearth's warm Ember colours whatever the wallpaper. The design
  lives on the "Hearth widget" design canvas. The day's name on top, **your**
  chores for today below it, each with an amber ring, and HEARTH on its side down
  the right edge behind a line (it reads normally if you tip the phone left; tap it
  for the full app; tap the day's name to refresh). Rows get roomier when the list is short.
  The list never scrolls: everything fits on the card, and a long day gets smaller type.
- Tap a chore (anywhere on its row) and the whole widget turns into two halves: a
  **✓** on the left checks it off, a **✗** on the right backs out with nothing
  changed. Left alone, it goes back to the list after 10 seconds.
- Done chores get a soft brown disc and are struck through and greyed out. When
  everything's done it shows Hearth's polar bear (scarf, mug of cocoa) and **Enjoy
  your day**, nothing else, until the new list at 4 AM. Tap it to look back at the
  list and undo something; the day's name reads **‹ Sunday** then, and tapping it
  (or 30 seconds) goes back. The bear also turns up on a day with nothing on it.
  It's drawn on the design canvas; the widget uses `drawable-nodpi/bear.png`,
  rendered from it.
- Check-offs show instantly and reach the house in the background. They wait for
  a connection if there isn't one. The list refreshes every 30 minutes and at 4 AM.
- Goes through the Funnel address with the invite key, so no Tailscale needed.

Build + publish: `bash android/build-and-ship.sh` (Git Bash on the PC). It bakes in
the address + invite key from `~/.hearth/config.json` (gitignored
`android/secrets.properties`), signs with `android/keystore/` (gitignored, keep it:
updates need the same key), and copies the APK to the mini as
`public/hearth.apk`. On the phone, open `https://<host>:8443/hearth.apk`
(signed in, so the invite cookie is there), install, open **Hearth**, and pick
whose phone it is.

## Your data

- Everything is one file: `data/db.json`.
- A daily backup is kept automatically in `data/backups/` (last 30), plus an
  extra snapshot before any import/reset.
- Settings → **Download a backup** grabs the whole thing from your phone.
- To restore: stop the app, copy a backup over `data/db.json`, start it.
- Worth including `~/Hearth/data` in Time Machine.

## Updating the app

```bash
cd ~/Hearth && git pull
launchctl kickstart -k gui/$(id -u)/com.hearth.app
```

## Changing the chore plan

Small changes: gear → Chores (add, edit, pause, delete — each chore has a
room, minutes, frequency, fixed day, and who: alternate or always one person).

Whole new plan (e.g. after the house walkthrough): paste a chores JSON into
gear → **Import chores**. Format is the same as [`seed.json`](seed.json):

```jsonc
{ "chores": [
  { "name": "Vacuum the stairs", "room": "Hall", "minutes": 10,
    "freq": 1,          // "daily", or every N weeks: 1, 2, 4
    "day": 3,           // 0=Mon … 6=Sun (ignored for daily)
    "assign": "alt",    // "alt" = take turns; "p1"/"p2" = always that person
    "altOffset": 0,     // 0 or 1 — staggers who starts, balances the week
    "anchor": 0 }       // for 2/4-weekly: shifts which week it lands on
] }
```

See [`HOUSE.md`](HOUSE.md) for the walkthrough that turns your actual house
into this list.
