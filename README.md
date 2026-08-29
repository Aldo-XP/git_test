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
  monthly counts.
- **Settings** (gear) — names, the chore list, a per-day load preview,
  backups, and JSON import for a whole new chore plan.

No accounts, no cloud. One zero-dependency Node server, one JSON file of data,
private to your Tailscale network. Missed dailies just reset tomorrow — no
guilt pile; missed weekly chores follow you within the week ("from Tue"),
then let go.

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
