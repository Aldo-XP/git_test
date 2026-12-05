#!/usr/bin/env node
/* Hearth — a tiny home chore app for two. Zero dependencies; data lives in one JSON file. */
'use strict';

const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const PORT = Number(process.env.PORT || 4747);
const ROOT = __dirname;
const PUB = path.join(ROOT, 'public');
const DATA_DIR = path.join(ROOT, 'data');
const BACKUP_DIR = path.join(DATA_DIR, 'backups');
const DB_PATH = path.join(DATA_DIR, 'db.json');
const SEED_PATH = path.join(ROOT, 'seed.json');
const KEY_PATH = path.join(DATA_DIR, 'key.txt');
const MAX_BACKUPS = 30;

/* ---------------- access key (the invite link IS the password) ----------------
   Requests are allowed from: the machine itself, tailnet visitors (Tailscale
   serve injects an identity header), or anyone presenting the key — via
   ?key=… once (a long-lived cookie takes over) or the cookie itself.
   Rotate by deleting data/key.txt and restarting. */

let APP_KEY = '';

function loadKey() {
  try { APP_KEY = fs.readFileSync(KEY_PATH, 'utf8').trim(); } catch (_) {}
  if (!APP_KEY) {
    APP_KEY = crypto.randomBytes(9).toString('base64url');
    fs.writeFileSync(KEY_PATH, APP_KEY + '\n');
  }
}

function safeEq(a, b) {
  const ba = Buffer.from(String(a)), bb = Buffer.from(String(b));
  return ba.length === bb.length && crypto.timingSafeEqual(ba, bb);
}

function cookieVal(req, name) {
  for (const part of String(req.headers.cookie || '').split(';')) {
    const [k, ...v] = part.trim().split('=');
    if (k === name) return v.join('=');
  }
  return null;
}

function authorized(req, url, res) {
  const ra = req.socket.remoteAddress || '';
  const loopback = ra === '127.0.0.1' || ra === '::1' || ra === '::ffff:127.0.0.1';
  if (loopback && !req.headers['x-forwarded-for']) return true; // the mini itself
  if (loopback && req.headers['tailscale-user-login']) return true; // tailnet visitor via serve
  const qk = url.searchParams.get('key');
  const supplied = qk || cookieVal(req, 'hearthkey');
  if (supplied && safeEq(supplied, APP_KEY)) {
    if (qk) {
      const secure = req.headers['x-forwarded-proto'] === 'https' ? '; Secure' : '';
      res.setHeader('Set-Cookie', `hearthkey=${APP_KEY}; Path=/; Max-Age=157680000; SameSite=Lax; HttpOnly${secure}`);
    }
    return true;
  }
  return false;
}

/* a wrong or missing key costs a strike; 30 strikes in a minute = a timeout */
const strikes = new Map(); // ip -> { n, t }
function strikeState(ip) {
  const e = strikes.get(ip);
  if (e && Date.now() - e.t > 60000) { strikes.delete(ip); return null; }
  return e || null;
}
function addStrike(ip) {
  if (strikes.size > 2000) strikes.clear();
  const e = strikeState(ip) || { n: 0, t: Date.now() };
  e.n++;
  strikes.set(ip, e);
}

const PRIVATE_PAGE = Buffer.from(
  '<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">' +
  '<title>Hearth</title><body style="font-family:system-ui;background:#f6f1e7;color:#2e2620;display:grid;place-items:center;min-height:100vh;margin:0">' +
  '<div style="text-align:center;padding:24px"><div style="font-size:40px">🔥</div><h2 style="margin:10px 0 4px">This hearth is private</h2>' +
  '<p style="color:#7a6e5f;margin:0">Ask for the invite link.</p></div>'
);

/* ---------------- dates (all math on YYYY-MM-DD strings, timezone-safe) ---------------- */

const pad = (n) => String(n).padStart(2, '0');
const d2s = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const s2d = (s) => { const [y, m, d] = s.split('-').map(Number); return new Date(y, m - 1, d, 12); };
const addDays = (s, n) => { const d = s2d(s); d.setDate(d.getDate() + n); return d2s(d); };
const mondayOf = (s) => addDays(s, -((s2d(s).getDay() + 6) % 7));
const todayStr = () => d2s(new Date());
/* The house day turns over at 4 AM, not midnight: a chore finished at 1 AM still counts
   for the evening before, and today's list (app + phone widget) waits until morning. */
const DAY_START_HOUR = 4;
const houseToday = () => {
  const d = new Date();
  if (d.getHours() < DAY_START_HOUR) d.setDate(d.getDate() - 1);
  return d2s(d);
};
const DAYS_S = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
const isDateStr = (s) => typeof s === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(s) && !isNaN(s2d(s).getTime());
const WEEK0 = s2d('2024-01-01'); // a Monday
const weekIndex = (mondayStr) => Math.round((s2d(mondayStr) - WEEK0) / 604800000);
const mod = (a, n) => ((a % n) + n) % n;

/* ---------------- database ---------------- */

let db = null;

function freshDb(chores) {
  return {
    rev: 1,
    createdAt: new Date().toISOString(),
    people: [
      { id: 'p1', name: '', color: '#C4593A' },
      { id: 'p2', name: '', color: '#2E6E73' },
    ],
    settings: { namesSet: false },
    chores: chores || [],
    tasks: [],
    log: [],
    overrides: {},
  };
}

function readSeedChores() {
  try {
    const seed = JSON.parse(fs.readFileSync(SEED_PATH, 'utf8'));
    return (seed.chores || []).map((c) => sanitizeChore(c)).filter(Boolean);
  } catch (e) {
    console.error('Could not read seed.json:', e.message);
    return [];
  }
}

/* to-dos from before "on it" and the updates log get the fields on load, so
   the client (and scripts) can rely on them being there */
function normalizeTasks() {
  for (const t of db.tasks || []) {
    if (t.startedBy === undefined) t.startedBy = null;
    if (t.startedAt === undefined) t.startedAt = null;
    if (!Array.isArray(t.updates)) t.updates = [];
  }
}

function loadDb() {
  fs.mkdirSync(BACKUP_DIR, { recursive: true });
  if (fs.existsSync(DB_PATH)) {
    try {
      db = JSON.parse(fs.readFileSync(DB_PATH, 'utf8'));
      if (!db || !Array.isArray(db.people)) throw new Error('bad shape');
      normalizeTasks();
      return;
    } catch (e) {
      console.error('db.json unreadable (' + e.message + '), trying latest backup…');
      const backups = listBackups();
      fs.renameSync(DB_PATH, DB_PATH + '.corrupt-' + Date.now());
      for (let i = backups.length - 1; i >= 0; i--) {
        try {
          db = JSON.parse(fs.readFileSync(path.join(BACKUP_DIR, backups[i]), 'utf8'));
          normalizeTasks();
          console.error('Restored from backup ' + backups[i]);
          persist();
          return;
        } catch (_) { /* try older */ }
      }
    }
  }
  db = freshDb(readSeedChores());
  persist();
}

function listBackups() {
  try {
    return fs.readdirSync(BACKUP_DIR).filter((f) => f.startsWith('db-') && f.endsWith('.json')).sort();
  } catch (_) { return []; }
}

function pruneBackups() {
  const files = listBackups();
  for (const f of files.slice(0, Math.max(0, files.length - MAX_BACKUPS))) {
    try { fs.unlinkSync(path.join(BACKUP_DIR, f)); } catch (_) {}
  }
}

function snapshot(tag) {
  if (!fs.existsSync(DB_PATH)) return;
  const stamp = tag ? `${todayStr()}-${tag}-${Date.now() % 100000}` : todayStr();
  const dest = path.join(BACKUP_DIR, `db-${stamp}.json`);
  if (fs.existsSync(dest)) return;
  try { fs.copyFileSync(DB_PATH, dest); pruneBackups(); } catch (e) { console.error('backup failed:', e.message); }
}

function persist() {
  const tmp = DB_PATH + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(db, null, 1));
  fs.renameSync(tmp, DB_PATH);
}

function save() {
  db.rev++;
  snapshot(null); // first write of the day becomes the daily backup
  pruneOverrides();
  pruneLog();
  persist();
}

function pruneLog() {
  const cutoff = addDays(todayStr(), -400); // keep a year-and-change of chore history
  db.log = db.log.filter((l) => l.date >= cutoff);
}

function pruneOverrides() {
  const cutoff = weekIndex(mondayOf(todayStr())) - 8;
  for (const wk of Object.keys(db.overrides)) {
    if (!isDateStr(wk) || weekIndex(wk) < cutoff) delete db.overrides[wk];
  }
}

/* ---------------- chores & the weekly plan ---------------- */

const FREQS = ['daily', 1, 2, 4];

function sanitizeChore(input, existing) {
  if (!input || typeof input !== 'object') return null;
  const c = existing ? { ...existing } : { id: crypto.randomUUID(), anchor: 0, altOffset: 0, active: true };
  if (input.name != null) c.name = String(input.name).trim().slice(0, 80);
  if (!c.name) return null;
  if (input.room != null) c.room = String(input.room).trim().slice(0, 40);
  if (input.minutes != null) c.minutes = Math.min(240, Math.max(1, Math.round(Number(input.minutes) || 10)));
  if (c.minutes == null) c.minutes = 10;
  if (input.freq != null) {
    const f = input.freq === 'daily' ? 'daily' : Number(input.freq);
    c.freq = FREQS.includes(f) ? f : 1;
  }
  if (c.freq == null) c.freq = 1;
  if (input.day !== undefined) c.day = input.day == null ? null : Math.min(6, Math.max(0, Math.round(Number(input.day) || 0)));
  if (input.assign != null) c.assign = ['alt', 'p1', 'p2'].includes(input.assign) ? input.assign : 'alt';
  if (c.assign == null) c.assign = 'alt';
  if (input.altOffset != null) c.altOffset = Number(input.altOffset) ? 1 : 0;
  if (input.anchor != null) c.anchor = Math.min(3, Math.max(0, Math.round(Number(input.anchor) || 0)));
  if (input.active != null) c.active = !!input.active;
  return c;
}

function findLogEntry(choreId, from, to) {
  return db.log.find((l) => l.choreId === choreId && l.date >= from && l.date <= to) || null;
}

function buildPlan(mondayStr) {
  const wi = weekIndex(mondayStr);
  const ov = db.overrides[mondayStr] || {};
  const days = [...Array(7)].map((_, i) => addDays(mondayStr, i));
  const instances = [];

  for (const c of db.chores) {
    if (c.active === false) continue;

    if (c.freq === 'daily') {
      for (let d = 0; d < 7; d++) {
        const key = c.id + ':' + d;
        const o = ov[key] || {};
        const day = o.day != null ? o.day : d;
        const personId = o.personId ||
          (c.assign === 'alt' ? (mod(wi * 7 + d + (c.altOffset || 0), 2) ? 'p2' : 'p1') : c.assign);
        const entry = findLogEntry(c.id, days[day], days[day]);
        instances.push({
          key, choreId: c.id, name: c.name, room: c.room || '', minutes: c.minutes,
          freq: 'daily', day, origDay: d, personId,
          done: entry ? { personId: entry.personId, date: entry.date } : null,
          skipped: !!o.skip, moved: o.day != null, swapped: !!o.personId,
        });
      }
    } else {
      const n = c.freq;
      if (mod(wi - (c.anchor || 0), n) !== 0) continue;
      const key = c.id;
      const o = ov[key] || {};
      const day = o.day != null ? o.day : (c.day != null ? c.day : 6);
      const rotation = Math.floor((wi - (c.anchor || 0)) / n) + (c.altOffset || 0);
      const personId = o.personId || (c.assign === 'alt' ? (mod(rotation, 2) ? 'p2' : 'p1') : c.assign);
      const entry = findLogEntry(c.id, mondayStr, days[6]); // done anywhere this week counts
      instances.push({
        key, choreId: c.id, name: c.name, room: c.room || '', minutes: c.minutes,
        freq: n, day, origDay: c.day != null ? c.day : 6, personId,
        done: entry ? { personId: entry.personId, date: entry.date } : null,
        skipped: !!o.skip, moved: o.day != null, swapped: !!o.personId,
      });
    }
  }

  const totals = { p1: 0, p2: 0 };
  for (const i of instances) if (!i.skipped) totals[i.personId] = (totals[i.personId] || 0) + i.minutes;
  return { week: mondayStr, days, instances, totals };
}

/* ---------------- state payload ---------------- */

function statePayload(weekStr) {
  const week = isDateStr(weekStr) ? mondayOf(weekStr) : mondayOf(houseToday());
  return {
    rev: db.rev,
    week,
    today: houseToday(),
    dayStartHour: DAY_START_HOUR,
    createdAt: db.createdAt,
    people: db.people,
    settings: db.settings,
    chores: db.chores,
    tasks: db.tasks,
    log: db.log,
    plan: buildPlan(week),
  };
}

/* One person's list for the current house day: what the phone widget shows.
   Mirrors todayInstances() in public/app.js: today's chores, plus weekly ones missed
   earlier this week (those stay, struck through, once they're done today). */
function todayPayload(personId) {
  if (!personIds().includes(personId)) throw httpError(400, 'Say whose list: ?person=' + personIds().join(' or ?person='));
  const today = houseToday();
  const plan = buildPlan(mondayOf(today));
  const ti = (s2d(today).getDay() + 6) % 7;
  const born = (db.createdAt || '').slice(0, 10); // don't nag about days before the app existed
  const items = plan.instances
    .filter((i) => {
      if (i.skipped || i.personId !== personId) return false;
      if (i.freq === 'daily') return i.day === ti;
      if (i.day === ti) return true;
      return i.day < ti && plan.days[i.day] >= born && (!i.done || i.done.date === today);
    })
    .sort((a, b) => (a.day - b.day) || (b.minutes - a.minutes))
    .map((i) => ({
      key: i.key,
      choreId: i.choreId,
      name: i.name,
      room: i.room,
      minutes: i.minutes,
      done: !!i.done,
      from: i.day < ti ? DAYS_S[i.day] : null, // carried over from an earlier day this week
    }));
  return {
    rev: db.rev,
    date: today,
    dayStartHour: DAY_START_HOUR,
    person: personId,
    people: db.people.map((p) => ({ id: p.id, name: p.name })),
    items,
  };
}

/* ---------------- api handlers ---------------- */

const personIds = () => db.people.map((p) => p.id);

const api = {
  'POST /api/setup'(body) {
    const names = Array.isArray(body.names) ? body.names.map((n) => String(n || '').trim().slice(0, 30)) : [];
    if (!names[0] || !names[1]) throw httpError(400, 'Both names are required');
    db.people[0].name = names[0];
    db.people[1].name = names[1];
    db.settings.namesSet = true;
    save();
  },

  'POST /api/people'(body) {
    if (body.p1 != null) db.people[0].name = String(body.p1).trim().slice(0, 30) || db.people[0].name;
    if (body.p2 != null) db.people[1].name = String(body.p2).trim().slice(0, 30) || db.people[1].name;
    save();
  },

  'POST /api/chores'(body) {
    const { op } = body;
    if (op === 'add') {
      const c = sanitizeChore(body.chore);
      if (!c) throw httpError(400, 'A chore needs at least a name');
      db.chores.push(c);
    } else if (op === 'update') {
      const i = db.chores.findIndex((c) => c.id === body.id);
      if (i < 0) throw httpError(404, 'Chore not found');
      const c = sanitizeChore(body.chore, db.chores[i]);
      if (!c) throw httpError(400, 'A chore needs at least a name');
      db.chores[i] = c;
    } else if (op === 'delete') {
      db.chores = db.chores.filter((c) => c.id !== body.id);
    } else throw httpError(400, 'Unknown op');
    save();
  },

  'POST /api/log'(body) {
    const { choreId, date, done } = body;
    if (!isDateStr(date)) throw httpError(400, 'Bad date');
    const chore = db.chores.find((c) => c.id === choreId);
    if (!chore) throw httpError(404, 'Chore not found');
    const monday = mondayOf(date);
    const weekEnd = addDays(monday, 6);
    // one entry per chore per day (daily) or per week (everything else)
    const inRange = chore.freq === 'daily'
      ? (l) => l.choreId === choreId && l.date === date
      : (l) => l.choreId === choreId && l.date >= monday && l.date <= weekEnd;
    db.log = db.log.filter((l) => !inRange(l));
    if (done) {
      const personId = personIds().includes(body.personId) ? body.personId : 'p1';
      db.log.push({ choreId, date, personId, minutes: chore.minutes, name: chore.name, ts: new Date().toISOString() });
    }
    save();
  },

  'POST /api/override'(body) {
    const week = isDateStr(body.week) ? mondayOf(body.week) : null;
    if (!week || typeof body.key !== 'string') throw httpError(400, 'Bad override');
    const set = body.set;
    if (set == null) {
      if (db.overrides[week]) delete db.overrides[week][body.key];
    } else {
      const clean = {};
      if (set.personId != null && personIds().includes(set.personId)) clean.personId = set.personId;
      if (set.day != null) clean.day = Math.min(6, Math.max(0, Math.round(Number(set.day) || 0)));
      if (set.skip != null) clean.skip = !!set.skip;
      db.overrides[week] = db.overrides[week] || {};
      db.overrides[week][body.key] = { ...(db.overrides[week][body.key] || {}), ...clean };
    }
    save();
  },

  'POST /api/tasks'(body) {
    const { op } = body;
    const find = () => {
      const t = db.tasks.find((t) => t.id === body.id);
      if (!t) throw httpError(404, 'Task not found');
      return t;
    };
    if (op === 'add') {
      const title = String(body.title || '').trim().slice(0, 120);
      if (!title) throw httpError(400, 'A to-do needs a title');
      db.tasks.push({
        id: crypto.randomUUID(),
        title,
        notes: String(body.notes || '').slice(0, 2000),
        due: isDateStr(body.due) ? body.due : null,
        createdBy: personIds().includes(body.by) ? body.by : 'p1',
        createdAt: new Date().toISOString(),
        doneBy: null,
        doneAt: null,
        startedBy: null,   // "on it": who picked it up, and when
        startedAt: null,
        updates: [],       // running log: { id, ts, by, text } — progress notes, lessons learned
      });
    } else if (op === 'done') {
      const t = find();
      t.doneBy = personIds().includes(body.by) ? body.by : 'p1';
      t.doneAt = new Date().toISOString();
      t.startedBy = null;
      t.startedAt = null;
    } else if (op === 'start') {
      const t = find();
      if (t.doneAt) throw httpError(400, 'Already done — put it back on the board first');
      t.startedBy = personIds().includes(body.by) ? body.by : 'p1';
      t.startedAt = new Date().toISOString();
    } else if (op === 'stop') {
      const t = find();
      t.startedBy = null;
      t.startedAt = null;
    } else if (op === 'note') {
      const t = find();
      const text = String(body.text || '').trim().slice(0, 1500);
      if (!text) throw httpError(400, 'An update needs some text');
      if (!Array.isArray(t.updates)) t.updates = [];
      t.updates.push({ id: crypto.randomUUID(), ts: new Date().toISOString(), by: personIds().includes(body.by) ? body.by : 'p1', text });
      if (t.updates.length > 300) t.updates = t.updates.slice(-300);
    } else if (op === 'unnote') {
      const t = find();
      t.updates = (t.updates || []).filter((u) => u.id !== body.noteId);
    } else if (op === 'reopen') {
      const t = find();
      t.doneBy = null;
      t.doneAt = null;
    } else if (op === 'update') {
      const t = find();
      if (body.title != null) t.title = String(body.title).trim().slice(0, 120) || t.title;
      if (body.notes != null) t.notes = String(body.notes).slice(0, 2000);
      if (body.due !== undefined) t.due = isDateStr(body.due) ? body.due : null;
    } else if (op === 'delete') {
      db.tasks = db.tasks.filter((t) => t.id !== body.id);
    } else throw httpError(400, 'Unknown op');
    save();
  },

  'POST /api/import'(body) {
    if (!Array.isArray(body.chores) || !body.chores.length) throw httpError(400, 'No chores in import');
    const chores = body.chores.map((c) => sanitizeChore(c)).filter(Boolean);
    if (!chores.length) throw httpError(400, 'No valid chores in import');
    snapshot('preimport');
    db.chores = chores;
    db.overrides = {};
    save();
  },

  'POST /api/reseed'() {
    const chores = readSeedChores();
    if (!chores.length) throw httpError(500, 'seed.json has no chores');
    snapshot('preseed');
    db.chores = chores;
    db.overrides = {};
    save();
  },
};

function httpError(status, message) {
  const e = new Error(message);
  e.status = status;
  return e;
}

/* ---------------- http plumbing ---------------- */

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json',
  '.webmanifest': 'application/manifest+json',
  '.png': 'image/png',
  '.svg': 'image/svg+xml',
  '.ico': 'image/x-icon',
  '.apk': 'application/vnd.android.package-archive',
};

function sendJson(res, status, obj) {
  const buf = Buffer.from(JSON.stringify(obj));
  res.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', 'Content-Length': buf.length });
  res.end(buf);
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (c) => {
      size += c.length;
      if (size > 512 * 1024) { reject(httpError(413, 'Body too large')); req.destroy(); return; }
      chunks.push(c);
    });
    req.on('end', () => {
      try { resolve(chunks.length ? JSON.parse(Buffer.concat(chunks).toString('utf8')) : {}); }
      catch (_) { reject(httpError(400, 'Bad JSON')); }
    });
    req.on('error', reject);
  });
}

function serveStatic(res, urlPath) {
  let rel = urlPath === '/' ? '/index.html' : urlPath;
  const file = path.normalize(path.join(PUB, rel));
  if (!file.startsWith(PUB + path.sep) && file !== path.join(PUB, 'index.html')) {
    return sendJson(res, 404, { error: 'Not found' });
  }
  fs.readFile(file, (err, buf) => {
    if (err) return sendJson(res, 404, { error: 'Not found' });
    const ext = path.extname(file).toLowerCase();
    const cache = ext === '.png' || ext === '.svg' ? 'public, max-age=86400' : 'no-cache';
    res.writeHead(200, { 'Content-Type': MIME[ext] || 'application/octet-stream', 'Cache-Control': cache, 'Content-Length': buf.length });
    res.end(buf);
  });
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://localhost');
  const route = `${req.method} ${url.pathname}`;
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('Referrer-Policy', 'no-referrer');
  res.setHeader('Content-Security-Policy', "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; manifest-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
  try {
    const ip = String(req.headers['x-forwarded-for'] || '').split(',')[0].trim() || req.socket.remoteAddress || '';
    const st = strikeState(ip);
    if (st && st.n >= 30) return sendJson(res, 429, { error: 'Too many tries — take a breath' });
    const authed = authorized(req, url, res);
    // manifest + icons stay public: browsers fetch them without cookies, and
    // Chrome refuses to install the app if they 401. They hold no data.
    const publicAsset = req.method === 'GET' && (url.pathname === '/manifest.webmanifest' || url.pathname.startsWith('/icons/'));
    if (!authed && !publicAsset) {
      addStrike(ip);
      if (url.pathname.startsWith('/api/')) return sendJson(res, 401, { error: 'This hearth is private' });
      res.writeHead(401, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store', 'Content-Length': PRIVATE_PAGE.length });
      return res.end(PRIVATE_PAGE);
    }
    if (route === 'GET /manifest.webmanifest') {
      // installed apps must be able to authenticate themselves (iPhone installs
      // get their own cookie jar), so authenticated fetches see a keyed start_url
      const man = JSON.parse(fs.readFileSync(path.join(PUB, 'manifest.webmanifest'), 'utf8'));
      man.start_url = authed ? '/?key=' + APP_KEY : '/';
      const buf = Buffer.from(JSON.stringify(man));
      res.writeHead(200, { 'Content-Type': 'application/manifest+json', 'Cache-Control': 'no-cache', 'Content-Length': buf.length });
      return res.end(buf);
    }
    if (route === 'GET /api/state') return sendJson(res, 200, statePayload(url.searchParams.get('week')));
    if (route === 'GET /api/today') return sendJson(res, 200, todayPayload(url.searchParams.get('person')));
    if (route === 'GET /api/ping') return sendJson(res, 200, { ok: true, rev: db.rev });
    if (route === 'GET /api/export') {
      const buf = Buffer.from(JSON.stringify(db, null, 2));
      res.writeHead(200, {
        'Content-Type': 'application/json',
        'Content-Disposition': `attachment; filename="hearth-backup-${todayStr()}.json"`,
        'Content-Length': buf.length,
      });
      return res.end(buf);
    }
    if (api[route]) {
      const body = await readBody(req);
      api[route](body);
      // the widget asks for just its own list back ({ view: 'today', person }) instead of the whole house
      if (body.view === 'today') return sendJson(res, 200, todayPayload(body.person));
      return sendJson(res, 200, statePayload(body.week || url.searchParams.get('week')));
    }
    if (req.method === 'GET') return serveStatic(res, url.pathname);
    return sendJson(res, 405, { error: 'Method not allowed' });
  } catch (e) {
    const status = e.status || 500;
    if (status >= 500) console.error(e);
    return sendJson(res, status, { error: e.message || 'Server error' });
  }
});

loadDb();
loadKey();
server.listen(PORT, '0.0.0.0', () => {
  console.log(`Hearth is warm and listening on http://0.0.0.0:${PORT}`);
  console.log(`Data lives in ${DB_PATH}`);
  console.log(`Invite key (append as ?key=…): ${APP_KEY}`);
});
