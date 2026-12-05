/* Hearth — app logic. No frameworks, no build step. */
'use strict';

/* ---------------- date helpers (mirror server) ---------------- */
const pad = (n) => String(n).padStart(2, '0');
const d2s = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const s2d = (s) => { const [y, m, d] = s.split('-').map(Number); return new Date(y, m - 1, d, 12); };
const addDays = (s, n) => { const d = s2d(s); d.setDate(d.getDate() + n); return d2s(d); };
const DAY_START_HOUR = 4; // the house day turns over at 4 AM, not midnight (mirror server)
const localToday = () => { const d = new Date(); if (d.getHours() < DAY_START_HOUR) d.setDate(d.getDate() - 1); return d2s(d); };
const mondayOf = (s) => addDays(s, -((s2d(s).getDay() + 6) % 7));
const DAYS = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];
const DAYS_S = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
const fmtDate = (s) => s2d(s).toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
const fmtLong = (s) => s2d(s).toLocaleDateString('en-US', { weekday: 'long', month: 'long', day: 'numeric' });
const daysAgo = (iso) => Math.max(0, Math.floor((Date.now() - new Date(iso).getTime()) / 864e5));

/* ---------------- state ---------------- */
const S = {
  data: null,
  week: mondayOf(localToday()),
  tab: 'today',
  me: localStorage.getItem('hearth.me'),
  histAll: false,
  histOpen: false,
  flashTask: null,
};

const $ = (sel, el) => (el || document).querySelector(sel);
const $$ = (sel, el) => [...(el || document).querySelectorAll(sel)];
const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

/* ---------------- appearance (per-phone: localStorage) ---------------- */
const PALETTE_BG = {
  warm: { light: '#f6f1e7', dark: '#211b16' },
  green: { light: '#eef4e9', dark: '#16211a' },
};
const getMode = () => { const m = localStorage.getItem('hearth.mode'); return m === 'light' || m === 'dark' ? m : 'auto'; };
const getPalette = () => (localStorage.getItem('hearth.palette') === 'green' ? 'green' : 'warm');

function applyAppearance() {
  const mode = getMode(), pal = getPalette();
  const de = document.documentElement;
  if (mode === 'auto') delete de.dataset.mode; else de.dataset.mode = mode;
  if (pal === 'warm') delete de.dataset.palette; else de.dataset.palette = pal;
  const bg = PALETTE_BG[pal];
  $$('meta[name="theme-color"]').forEach((m) => {
    const wants = (m.media || '').includes('dark') ? 'dark' : 'light';
    m.content = mode === 'auto' ? bg[wants] : bg[mode];
  });
}

const people = () => (S.data ? S.data.people : []);
const person = (id) => people().find((p) => p.id === id) || { id, name: '?', color: '#999' };
const otherId = (id) => (id === 'p1' ? 'p2' : 'p1');
const meId = () => (S.me === 'p1' || S.me === 'p2' ? S.me : 'p1');
const pcVar = (id) => `--pc: var(--${id === 'p2' ? 'p2' : 'p1'})`;

/* ---------------- api ---------------- */
async function api(path, body) {
  const res = await fetch(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ ...body, week: S.week }),
  });
  const data = await res.json();
  if (!res.ok) throw new Error(data.error || 'Something went wrong');
  S.data = data;
  return data;
}

async function refresh(silent) {
  try {
    const res = await fetch(`/api/state?week=${S.week}`, { cache: 'no-store' });
    if (!res.ok) throw new Error('bad status');
    S.data = await res.json();
    render();
  } catch (e) {
    if (!silent) toast("Can't reach the Mac mini");
  }
}

function act(fn, failMsg) {
  return Promise.resolve()
    .then(fn)
    .then(() => render())
    .catch((e) => {
      toast(failMsg || e.message || 'Something went wrong');
      refresh(true);
      throw e; // callers' .then() chains only run on success
    });
}
window.addEventListener('unhandledrejection', (e) => e.preventDefault());

/* ---------------- toast ---------------- */
let toastTimer = null;
function toast(msg) {
  const t = $('#toast');
  t.innerHTML = `<div class="msg">${esc(msg)}</div>`;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => (t.innerHTML = ''), 2100);
}

/* ---------------- render root ---------------- */
function render() {
  if (!S.data) return;
  const main = $('#main');

  const me = person(meId());
  const ready = S.data.settings.namesSet && (S.me === 'p1' || S.me === 'p2');
  $('#me-chip').style.cssText = pcVar(me.id) + (ready ? '' : ';visibility:hidden');
  $('#me-name').textContent = me.name || '';

  $$('#tabbar .tab').forEach((b) => b.classList.toggle('active', b.dataset.tab === S.tab));

  if (!S.data.settings.namesSet) { if (!$('#ob-names')) renderOnboarding('names'); main.innerHTML = ''; return; }
  if (S.me !== 'p1' && S.me !== 'p2') { if (!$('#overlay [data-pick]')) renderOnboarding('pick'); main.innerHTML = ''; return; }
  // clear leftover onboarding — but never an open settings page or sheet (a background refresh must not eat what you're typing)
  if (!$('#overlay .fullpage.settings') && !$('#overlay .scrim')) $('#overlay').innerHTML = '';

  if (S.tab === 'today') main.innerHTML = viewToday();
  else if (S.tab === 'week') main.innerHTML = viewWeek();
  else main.innerHTML = viewBoard();

  if (S.flashTask) {
    const el = $(`[data-task="${S.flashTask}"]`);
    if (el) { el.classList.add('flash'); el.scrollIntoView({ block: 'nearest', behavior: 'smooth' }); }
    S.flashTask = null;
  }
}

/* ---------------- Today ---------------- */
function todayInstances() {
  const today = localToday();
  const ti = (s2d(today).getDay() + 6) % 7;
  const inWeek = S.data.plan.week === mondayOf(today);
  if (!inWeek) return { ti, mine: [], theirs: [], all: [] };
  const born = (S.data.createdAt || '').slice(0, 10); // don't nag about days before the app existed
  const all = S.data.plan.instances.filter((i) => {
    if (i.skipped) return false;
    if (i.freq === 'daily') return i.day === ti;
    if (i.day === ti) return true;
    // missed earlier this week carries forward (and stays, struck through, once done today)
    return i.day < ti && S.data.plan.days[i.day] >= born && (!i.done || i.done.date === today);
  });
  const sortFn = (a, b) => (a.day - b.day) || (b.minutes - a.minutes);
  return {
    ti,
    all,
    mine: all.filter((i) => i.personId === meId()).sort(sortFn),
    theirs: all.filter((i) => i.personId !== meId()).sort(sortFn),
  };
}

function choreRow(i, compact) {
  const p = person(i.personId);
  const chips = [];
  const ti = (s2d(localToday()).getDay() + 6) % 7;
  if (!compact && i.freq !== 'daily' && i.day < ti && !i.done) chips.push(`<span class="chip amber">from ${DAYS_S[i.day]}</span>`);
  if (i.swapped) chips.push(`<span class="chip">swapped</span>`);
  if (i.moved && !compact) chips.push(`<span class="chip">moved</span>`);
  if (i.skipped) chips.push(`<span class="chip">skipped</span>`);
  const meta = [i.room, `${i.minutes} min`, compact ? p.name : null].filter(Boolean).join(' · ');
  return `
    <div class="row ${i.done ? 'done' : ''} ${i.skipped ? 'skipped' : ''}" data-key="${esc(i.key)}" style="${pcVar(i.personId)}">
      <span class="check"><svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round"><path d="M2.5 8.5l3.5 3.5 7-8"/></svg></span>
      <div class="row-main">
        <div class="row-name">${esc(i.name)}</div>
        <div class="row-meta">${esc(meta)}${chips.length ? ' ' + chips.join(' ') : ''}</div>
      </div>
      <button class="more" data-more="${esc(i.key)}" aria-label="Options">⋯</button>
    </div>`;
}

function viewToday() {
  const today = localToday();
  const { mine, theirs, all } = todayInstances();
  const me = person(meId());
  const them = person(otherId(meId()));

  const totalMin = all.reduce((s, i) => s + i.minutes, 0);
  const doneMin = all.reduce((s, i) => s + (i.done ? i.minutes : 0), 0);
  const allDone = all.length > 0 && all.every((i) => i.done);
  const pct = totalMin ? Math.round((doneMin / totalMin) * 100) : 0;

  let html = `<div class="view">
    <div class="day-title">${fmtLong(today)}</div>
    <div class="day-sub">${all.length ? `${all.length} chore${all.length > 1 ? 's' : ''} · about ${totalMin} min together` : 'A free day'}</div>`;

  if (allDone) {
    html += `<div class="ember"><span class="flame">🔥</span><h3>The hearth is lit</h3><p>Everything's done for today. Go enjoy the house.</p></div>`;
  } else if (all.length) {
    html += `<div class="progress-wrap">
      <div class="progress"><i style="width:${pct}%"></i></div>
      <div class="progress-label"><span>${doneMin ? `${doneMin} of ${totalMin} min done` : `${totalMin} min to go`}</span><span>${pct}%</span></div>
    </div>`;
  }

  html += `<div class="section-h" style="${pcVar(me.id)}"><span class="dot"></span>Yours</div>`;
  html += mine.length
    ? `<div class="card rows">${mine.map((i) => choreRow(i)).join('')}</div>`
    : `<div class="card"><div class="empty">Nothing for you today 🎉</div></div>`;

  html += `<div class="section-h" style="${pcVar(them.id)}"><span class="dot"></span>${esc(them.name)}</div>`;
  html += theirs.length
    ? `<div class="card rows">${theirs.map((i) => choreRow(i)).join('')}</div>`
    : `<div class="card"><div class="empty">Nothing for ${esc(them.name)} today</div></div>`;

  return html + `</div>`;
}

/* ---------------- Week ---------------- */
function viewWeek() {
  const plan = S.data.plan;
  const cur = mondayOf(localToday());
  const isCur = plan.week === cur;
  const label = isCur ? 'This week' : plan.week === addDays(cur, 7) ? 'Next week' : plan.week === addDays(cur, -7) ? 'Last week' : `${fmtDate(plan.week)} – ${fmtDate(addDays(plan.week, 6))}`;
  const sub = isCur ? `${fmtDate(plan.week)} – ${fmtDate(addDays(plan.week, 6))}` : 'tap to jump back to now';

  let html = `<div class="view">
    <div class="week-nav">
      <button data-week="-1" aria-label="Previous week">‹</button>
      <button class="label" data-week="0">${label}<small>${sub}</small></button>
      <button data-week="1" aria-label="Next week">›</button>
    </div>`;

  const ti = (s2d(localToday()).getDay() + 6) % 7;
  for (let d = 0; d < 7; d++) {
    const items = plan.instances.filter((i) => i.day === d).sort((a, b) => Number(b.freq === 'daily') - Number(a.freq === 'daily') || b.minutes - a.minutes);
    const mins = items.reduce((s, i) => s + (i.skipped ? 0 : i.minutes), 0);
    html += `<div class="card day-card ${isCur && d === ti ? 'today-card' : ''}">
      <div class="dc-head"><span class="dname">${DAYS[d]} <span class="mut" style="font-weight:500">${fmtDate(plan.days[d]).split(' ')[1]}</span></span><span class="mins">${mins ? `~${mins} min` : ''}</span></div>
      ${items.length ? `<div class="rows">${items.map((i) => choreRow(i, true)).join('')}</div>` : `<div class="empty-day">Rest day</div>`}
    </div>`;
  }
  return html + `</div>`;
}

/* ---------------- Board ---------------- */
function dueChip(t) {
  if (!t.due) return '';
  const today = localToday();
  if (t.due < today) {
    const late = Math.round((s2d(today) - s2d(t.due)) / 864e5);
    return `<span class="chip red">${late} day${late > 1 ? 's' : ''} late</span>`;
  }
  if (t.due === today) return `<span class="chip amber">due today</span>`;
  if (t.due <= addDays(today, 3)) return `<span class="chip amber">due ${DAYS_S[(s2d(t.due).getDay() + 6) % 7]}</span>`;
  return `<span class="chip">due ${fmtDate(t.due)}</span>`;
}

function ageBit(t) {
  const days = daysAgo(t.createdAt);
  if (days >= 30) return ` <span class="chip ${days >= 60 ? 'red' : 'amber'}">${days} days</span>`;
  return '';
}

function fmtStamp(iso) {
  const d = new Date(iso);
  return d.toLocaleDateString('en-US', { month: 'short', day: 'numeric' }) + ', ' + d.toLocaleTimeString('en-US', { hour: 'numeric', minute: '2-digit' });
}

function onChip(t) {
  if (!t.startedAt) return '';
  const days = daysAgo(t.startedAt);
  const since = days === 0 ? 'today' : days === 1 ? '1 day' : `${days} days`;
  return `<span class="chip on" style="${pcVar(t.startedBy)}"><span class="dot"></span>${esc(person(t.startedBy).name)} on it · ${since}</span>`;
}

function viewBoard() {
  const today = localToday();
  const month = today.slice(0, 7);
  const monthName = s2d(today).toLocaleDateString('en-US', { month: 'long' });
  const tasks = S.data.tasks;
  const open = tasks.filter((t) => !t.doneAt);
  const done = tasks.filter((t) => t.doneAt).sort((a, b) => b.doneAt.localeCompare(a.doneAt));
  const doneThisMonth = (pid) => done.filter((t) => t.doneBy === pid && t.doneAt.slice(0, 7) === month).length;
  const choresThisMonth = S.data.log.filter((l) => l.date.slice(0, 7) === month).length;

  const sorted = open.slice().sort((a, b) => {
    const as = a.startedAt ? 0 : 1, bs = b.startedAt ? 0 : 1; // whatever someone is on comes first
    if (as !== bs) return as - bs;
    const ad = a.due || '9999', bd = b.due || '9999';
    if (ad !== bd) return ad.localeCompare(bd);
    return a.createdAt.localeCompare(b.createdAt);
  });

  let html = `<div class="view" style="padding-bottom:76px">
    <div class="card month-strip">
      <span class="m-title">${monthName}</span>
      ${people().map((p) => `<span class="m-stat" style="${pcVar(p.id)}"><span class="dot"></span>${esc(p.name)} ✓${doneThisMonth(p.id)}</span>`).join('')}
      <span class="m-stat">🧹 ${choresThisMonth} chore${choresThisMonth === 1 ? '' : 's'}</span>
    </div>`;

  if (sorted.length) {
    html += `<div class="tasks">${sorted.map((t) => {
      const by = person(t.createdBy);
      const days = daysAgo(t.createdAt);
      const when = days === 0 ? 'today' : days === 1 ? 'yesterday' : `${days} days ago`;
      const nUpd = (t.updates || []).length;
      return `<div class="card task-card${t.startedAt ? ' on' : ''}" data-task="${esc(t.id)}" style="${pcVar(t.createdBy)}">
        <div class="task-main">
          <div class="task-title">${esc(t.title)}</div>
          ${t.startedAt ? `<div class="task-meta">${onChip(t)}</div>` : ''}
          <div class="task-meta"><span class="dot"></span>${esc(by.name)} · ${when}${t.notes ? ' · 📝' : ''}${nUpd ? ` · 💬 ${nUpd}` : ''} ${dueChip(t)}${ageBit(t)}</div>
        </div>
        <button class="task-check" data-done="${esc(t.id)}" aria-label="Mark done">
          <svg width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="var(--muted)" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M2.5 8.5l3.5 3.5 7-8"/></svg>
        </button>
      </div>`;
    }).join('')}</div>`;
  } else {
    html += `<div class="card"><div class="empty">Nothing on the board.<br>Add anything the house needs — big or small.</div></div>`;
  }

  if (done.length) {
    html += `<button class="hist-toggle" data-hist><span>Done · ${done.length}</span><span>${S.histOpen ? '▾' : '▸'}</span></button>`;
    if (S.histOpen) {
      const show = S.histAll ? done : done.slice(0, 15);
      html += `<div class="card">${show.map((t) => {
        const by = person(t.doneBy);
        return `<div class="hist-row" style="${pcVar(t.doneBy)}">
          <span class="dot"></span>
          <span class="t" data-open-task="${esc(t.id)}"><s>${esc(t.title)}</s><span class="meta">by ${esc(by.name)} · ${fmtDate(t.doneAt.slice(0, 10))}</span></span>
          <button class="undo" data-reopen="${esc(t.id)}" aria-label="Reopen" title="Put it back">↺</button>
        </div>`;
      }).join('')}</div>`;
      if (!S.histAll && done.length > 15) html += `<button class="showall" data-showall>Show all ${done.length}</button>`;
    }
  }

  html += `</div>
  <div class="compose">
    <form id="compose-form">
      <input id="compose-input" type="text" placeholder="Add a to-do…" maxlength="120" autocomplete="off">
      <button class="add" type="submit" aria-label="Add">+</button>
    </form>
  </div>`;
  return html;
}

/* ---------------- sheets ---------------- */
function openSheet(html, onOpen) {
  closeSheet();
  const scrim = document.createElement('div');
  scrim.className = 'scrim';
  scrim.innerHTML = `<div class="sheet"><div class="grab"></div>${html}</div>`;
  scrim.addEventListener('click', (e) => { if (e.target === scrim) closeSheet(); });
  $('#overlay').appendChild(scrim);
  if (onOpen) onOpen(scrim);
  return scrim;
}
function closeSheet() { $$('#overlay .scrim').forEach((el) => el.remove()); }

function findInstance(key) { return S.data.plan.instances.find((i) => i.key === key); }

function choreSheet(key) {
  const i = findInstance(key);
  if (!i) return;
  const p = person(i.personId);
  const other = person(otherId(i.personId));
  const touched = i.moved || i.swapped || i.skipped;
  openSheet(`
    <h3>${esc(i.name)}</h3>
    <p class="sub">${esc([i.room, `${i.minutes} min`, `${p.name} · ${DAYS[i.day]}`].filter(Boolean).join(' · '))}</p>
    <button class="sheet-item" data-sa="swap"><span class="ico">⇄</span>Hand to ${esc(other.name)}</button>
    ${i.freq === 'daily' ? '' : `<button class="sheet-item" data-sa="move"><span class="ico">→</span>Move to another day</button>`}
    <button class="sheet-item" data-sa="skip"><span class="ico">✕</span>${i.skipped ? 'Unskip' : i.freq === 'daily' ? 'Skip today' : 'Skip this week'}</button>
    ${touched ? `<button class="sheet-item" data-sa="reset"><span class="ico">↺</span>Back to normal</button>` : ''}
  `, (sheet) => {
    sheet.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-sa]');
      if (!btn) return;
      const sa = btn.dataset.sa;
      if (sa === 'move') return daySheet(i);
      closeSheet();
      if (sa === 'swap') {
        act(() => api('/api/override', { key: i.key, set: { personId: otherId(i.personId) } }))
          .then(() => toast(`Handed to ${other.name}`));
      } else if (sa === 'skip') {
        if (i.skipped) act(() => api('/api/override', { key: i.key, set: null }));
        else act(() => api('/api/override', { key: i.key, set: { skip: true } })).then(() => toast('Skipped — no guilt'));
      } else if (sa === 'reset') {
        act(() => api('/api/override', { key: i.key, set: null }));
      }
    });
  });
}

function daySheet(i) {
  const plan = S.data.plan;
  openSheet(`
    <h3>Move “${esc(i.name)}”</h3>
    <p class="sub">Pick a day this week</p>
    ${plan.days.map((date, d) => d === i.day
      ? `<button class="sheet-item" disabled style="opacity:.4"><span class="ico">·</span>${DAYS[d]} <span class="mut">(current)</span></button>`
      : `<button class="sheet-item" data-day="${d}"><span class="ico">${d === (s2d(localToday()).getDay() + 6) % 7 && plan.week === mondayOf(localToday()) ? '☀' : ' '}</span>${DAYS[d]} <span class="mut" style="margin-left:auto">${fmtDate(date)}</span></button>`
    ).join('')}
  `, (sheet) => {
    sheet.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-day]');
      if (!btn) return;
      const day = Number(btn.dataset.day);
      closeSheet();
      act(() => api('/api/override', { key: i.key, set: { day } })).then(() => toast(`Moved to ${DAYS[day]}`));
    });
  });
}

function taskSheet(id) {
  const t = S.data.tasks.find((t) => t.id === id);
  if (!t) return;
  const me = meId();
  const done = !!t.doneAt;
  const on = !done && !!t.startedAt;
  const updates = (t.updates || []).slice().sort((a, b) => b.ts.localeCompare(a.ts));
  let status, action;
  if (done) {
    status = `Done by ${esc(person(t.doneBy).name)} · ${fmtDate(t.doneAt.slice(0, 10))}`;
    action = `<button class="btn ghost" data-ts="reopen">Put it back on the board</button>`;
  } else if (on) {
    status = `${onChip(t)} since ${fmtDate(t.startedAt.slice(0, 10))}`;
    action = t.startedBy === me
      ? `<button class="btn ghost" data-ts="stop">I'm off it for now</button>`
      : `<button class="btn" data-ts="start">Take over from ${esc(person(t.startedBy).name)}</button>`;
  } else {
    status = `Not started · added by ${esc(person(t.createdBy).name)} ${fmtDate(t.createdAt.slice(0, 10))}`;
    action = `<button class="btn" data-ts="start">I'm on it</button>`;
  }
  openSheet(`
    <h3>${esc(t.title)}</h3>
    <p class="sub">${status}</p>
    ${action}
    <div class="field" style="margin-top:16px"><label>Updates &amp; lessons learned</label>
      <div class="upd-new">
        <textarea id="ts-upd" rows="2" placeholder="What happened, what you learned, what's next…"></textarea>
        <button class="btn ghost small" data-ts="note">Add update</button>
      </div>
      ${updates.length
        ? `<div class="upd-list">${updates.map((u) => `<div class="upd" style="${pcVar(u.by)}">
              <div class="upd-head"><span class="dot"></span>${esc(person(u.by).name)} · ${esc(fmtStamp(u.ts))}<button class="upd-del" data-unnote="${esc(u.id)}" aria-label="Delete update">✕</button></div>
              <div class="upd-text">${esc(u.text)}</div>
            </div>`).join('')}</div>`
        : `<p class="mut upd-empty">Nothing logged yet. The big ones deserve a running log.</p>`}
    </div>
    <div class="divider"></div>
    <div class="field"><label>What</label><input id="ts-title" value="${esc(t.title)}" maxlength="120"></div>
    <div class="field"><label>Notes</label><textarea id="ts-notes" rows="3" placeholder="Details, part numbers, links…">${esc(t.notes || '')}</textarea></div>
    <div class="field"><label>Due date (optional)</label><input id="ts-due" type="date" value="${t.due || ''}"></div>
    <button class="btn" data-ts="save">Save</button>
    <button class="btn danger-ghost" data-ts="delete">Delete</button>
  `, (sheet) => {
    sheet.addEventListener('click', (e) => {
      const del = e.target.closest('[data-unnote]');
      if (del) {
        if (!confirm('Delete this update?')) return;
        act(() => api('/api/tasks', { op: 'unnote', id, noteId: del.dataset.unnote })).then(() => taskSheet(id));
        return;
      }
      const btn = e.target.closest('[data-ts]');
      if (!btn) return;
      const ts = btn.dataset.ts;
      if (ts === 'save') {
        const body = {
          op: 'update', id,
          title: $('#ts-title', sheet).value,
          notes: $('#ts-notes', sheet).value,
          due: $('#ts-due', sheet).value || null,
        };
        closeSheet();
        act(() => api('/api/tasks', body)).then(() => toast('Saved'));
      } else if (ts === 'delete') {
        if (!confirm('Delete this to-do? (Completing it keeps it in history instead.)')) return;
        closeSheet();
        act(() => api('/api/tasks', { op: 'delete', id }));
      } else if (ts === 'start' || ts === 'stop') {
        act(() => api('/api/tasks', { op: ts, id, by: me })).then(() => { toast(ts === 'start' ? 'On it 🔨' : 'Off it — no guilt'); taskSheet(id); });
      } else if (ts === 'reopen') {
        closeSheet();
        act(() => api('/api/tasks', { op: 'reopen', id })).then(() => toast('Back on the board'));
      } else if (ts === 'note') {
        const ta = $('#ts-upd', sheet);
        const text = ta.value.trim();
        if (!text) { ta.focus(); return; }
        btn.disabled = true;
        act(() => api('/api/tasks', { op: 'note', id, text, by: me }))
          .then(() => { toast('Logged'); taskSheet(id); })
          .catch(() => { btn.disabled = false; });
      }
    });
  });
}

/* ---------------- settings ---------------- */
function typicalLoad() {
  const perDay = [0, 0, 0, 0, 0, 0, 0];
  for (const c of S.data.chores) {
    if (c.active === false) continue;
    if (c.freq === 'daily') for (let d = 0; d < 7; d++) perDay[d] += c.minutes;
    else perDay[c.day == null ? 6 : c.day] += c.minutes / c.freq;
  }
  return perDay;
}

function freqLabel(c) {
  if (c.freq === 'daily') return 'Daily';
  if (c.freq === 1) return `Weekly · ${DAYS_S[c.day == null ? 6 : c.day]}`;
  return `Every ${c.freq} wks · ${DAYS_S[c.day == null ? 6 : c.day]}`;
}

function openSettings() {
  const p1 = person('p1'), p2 = person('p2');
  const groups = [
    ['Daily', (c) => c.freq === 'daily'],
    ['Weekly', (c) => c.freq === 1],
    ['Every 2 weeks', (c) => c.freq === 2],
    ['Every 4 weeks', (c) => c.freq === 4],
  ];
  const load = typicalLoad();
  const maxLoad = Math.max(...load, 1);
  const perPerson = Math.round(load.reduce((a, b) => a + b, 0) / 7 / 2);

  const page = document.createElement('div');
  page.className = 'fullpage settings';
  page.innerHTML = `
    <div class="fp-head">
      <button class="iconbtn" data-close aria-label="Back"><svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M19 12H5M12 19l-7-7 7-7"/></svg></button>
      <h2>Settings</h2>
    </div>
    <div class="fp-body">
      <div class="set-section">
        <h4>This phone belongs to</h4>
        <div class="seg" id="seg-me">
          ${people().map((p) => `<button data-me="${p.id}" class="${meId() === p.id ? 'on' : ''}" style="${pcVar(p.id)}"><span class="dot"></span>${esc(p.name)}</button>`).join('')}
        </div>
      </div>

      <div class="set-section">
        <h4>Appearance · just this phone</h4>
        <div class="card" style="padding:14px">
          <div class="field"><label>Mode</label>
            <div class="seg" id="seg-mode">
              ${[['auto', 'Match phone'], ['light', 'Light'], ['dark', 'Dark']].map(([v, l]) => `<button data-mode-set="${v}" class="${getMode() === v ? 'on' : ''}">${l}</button>`).join('')}
            </div>
          </div>
          <div class="field" style="margin-bottom:2px"><label>Look</label>
            <div class="seg" id="seg-pal">
              ${[['warm', '🔥 Ember'], ['green', '🌿 Evergreen']].map(([v, l]) => `<button data-pal-set="${v}" class="${getPalette() === v ? 'on' : ''}">${l}</button>`).join('')}
            </div>
          </div>
        </div>
      </div>

      <div class="set-section">
        <h4>Names</h4>
        <div class="card" style="padding:14px">
          <div class="field-row">
            <div class="field"><label style="color:var(--p1)">Person 1</label><input id="nm-p1" value="${esc(p1.name)}" maxlength="30"></div>
            <div class="field"><label style="color:var(--p2)">Person 2</label><input id="nm-p2" value="${esc(p2.name)}" maxlength="30"></div>
          </div>
          <button class="btn ghost" data-save-names>Save names</button>
        </div>
      </div>

      <div class="set-section">
        <h4>The rhythm</h4>
        <div class="card">
          <div class="loadbars">
            ${load.map((m, d) => `<div class="lb"><span class="val">${Math.round(m) || ''}</span><div class="bar" style="height:${Math.max(4, Math.round((m / maxLoad) * 44))}px"></div><span class="lbl">${DAYS_S[d]}</span></div>`).join('')}
          </div>
          <div class="load-note">≈ ${perPerson} min each per day on a typical week. Chores keep their day; who does them flips each round.</div>
        </div>
      </div>

      <div class="set-section">
        <h4>Chores</h4>
        <div class="card">
          ${groups.map(([label, test]) => {
            const items = S.data.chores.filter(test);
            if (!items.length) return '';
            return items.map((c, idx) => `
              <button class="chore-row ${c.active === false ? 'paused' : ''}" data-chore="${esc(c.id)}">
                <div class="cr-main">
                  <div class="cr-name">${esc(c.name)}${c.active === false ? ' <span class="mut">(paused)</span>' : ''}</div>
                  <div class="cr-meta">${esc([c.room, `${c.minutes} min`, freqLabel(c), c.assign === 'alt' ? `${p1.name} ⇄ ${p2.name}` : `always ${person(c.assign).name}`].filter(Boolean).join(' · '))}</div>
                </div>
                <span class="arrow">›</span>
              </button>`).join('');
          }).join('')}
        </div>
        <button class="btn ghost" data-add-chore style="margin-top:10px">+ Add a chore</button>
      </div>

      <div class="set-section">
        <h4>Data</h4>
        <div class="card" style="padding:14px">
          <button class="btn ghost" data-export>Download a backup</button>
          <button class="btn ghost" data-import style="margin-top:8px">Import chores (JSON)</button>
          <button class="btn danger-ghost" data-reseed>Reset to starter chores</button>
          <p class="mut" style="font-size:12.5px;margin:6px 2px 0">Everything lives in one file on the Mac mini. Nightly backups are kept automatically.</p>
        </div>
      </div>
    </div>`;

  $('#overlay').innerHTML = '';
  $('#overlay').appendChild(page);

  page.addEventListener('click', (e) => {
    const t = e.target;
    const closest = (sel) => t.closest(sel);
    if (closest('[data-close]')) { $('#overlay').innerHTML = ''; render(); return; }
    const meBtn = closest('[data-me]');
    if (meBtn) {
      S.me = meBtn.dataset.me;
      localStorage.setItem('hearth.me', S.me);
      $$('#seg-me button', page).forEach((b) => b.classList.toggle('on', b.dataset.me === S.me));
      const me = person(S.me);
      $('#me-chip').style.cssText = pcVar(me.id);
      $('#me-name').textContent = me.name;
      toast(`This phone is ${me.name}'s`);
      return;
    }
    const modeBtn = closest('[data-mode-set]');
    if (modeBtn) {
      localStorage.setItem('hearth.mode', modeBtn.dataset.modeSet);
      applyAppearance();
      $$('#seg-mode button', page).forEach((b) => b.classList.toggle('on', b.dataset.modeSet === getMode()));
      return;
    }
    const palBtn = closest('[data-pal-set]');
    if (palBtn) {
      localStorage.setItem('hearth.palette', palBtn.dataset.palSet);
      applyAppearance();
      $$('#seg-pal button', page).forEach((b) => b.classList.toggle('on', b.dataset.palSet === getPalette()));
      return;
    }
    if (closest('[data-save-names]')) {
      act(() => api('/api/people', { p1: $('#nm-p1', page).value, p2: $('#nm-p2', page).value }))
        .then(() => { toast('Names saved'); openSettings(); });
      return;
    }
    const choreBtn = closest('[data-chore]');
    if (choreBtn) return choreEditor(choreBtn.dataset.chore);
    if (closest('[data-add-chore]')) return choreEditor(null);
    if (closest('[data-export]')) { window.open('/api/export', '_blank'); return; }
    if (closest('[data-import]')) return importSheet();
    if (closest('[data-reseed]')) {
      if (!confirm('Replace ALL chores with the starter list? Your to-do board and history stay. A backup is saved first.')) return;
      act(() => api('/api/reseed', {})).then(() => { toast('Back to the starter list'); openSettings(); });
    }
  });
}

function choreEditor(id) {
  const c = id ? S.data.chores.find((c) => c.id === id) : null;
  const p1 = person('p1'), p2 = person('p2');
  const load = typicalLoad();
  const suggestedDay = load.indexOf(Math.min(...load.map((m, d) => d === 6 ? m + 0.01 : m))); // nudge away from Sunday
  const cur = c || { name: '', room: '', minutes: 15, freq: 1, day: suggestedDay, assign: 'alt', active: true };
  const freqVal = cur.freq === 'daily' ? 'daily' : String(cur.freq);
  openSheet(`
    <h3>${c ? 'Edit chore' : 'New chore'}</h3>
    <div class="field"><label>Chore</label><input id="ce-name" value="${esc(cur.name)}" placeholder="Vacuum the stairs" maxlength="80"></div>
    <div class="field-row">
      <div class="field"><label>Room / area</label><input id="ce-room" value="${esc(cur.room || '')}" placeholder="Kitchen" maxlength="40"></div>
      <div class="field" style="max-width:110px"><label>Minutes</label><input id="ce-min" type="number" min="1" max="240" value="${cur.minutes}"></div>
    </div>
    <div class="field-row">
      <div class="field"><label>How often</label>
        <select id="ce-freq">
          <option value="daily" ${freqVal === 'daily' ? 'selected' : ''}>Every day</option>
          <option value="1" ${freqVal === '1' ? 'selected' : ''}>Weekly</option>
          <option value="2" ${freqVal === '2' ? 'selected' : ''}>Every 2 weeks</option>
          <option value="4" ${freqVal === '4' ? 'selected' : ''}>Every 4 weeks</option>
        </select>
      </div>
      <div class="field" id="ce-day-wrap" style="${freqVal === 'daily' ? 'display:none' : ''}"><label>Day</label>
        <select id="ce-day">${DAYS.map((d, i) => `<option value="${i}" ${(cur.day == null ? 6 : cur.day) === i ? 'selected' : ''}>${d}</option>`).join('')}</select>
      </div>
    </div>
    <div class="field"><label>Who</label>
      <select id="ce-assign">
        <option value="alt" ${cur.assign === 'alt' ? 'selected' : ''}>Take turns (${esc(p1.name)} ⇄ ${esc(p2.name)})</option>
        <option value="p1" ${cur.assign === 'p1' ? 'selected' : ''}>Always ${esc(p1.name)}</option>
        <option value="p2" ${cur.assign === 'p2' ? 'selected' : ''}>Always ${esc(p2.name)}</option>
      </select>
    </div>
    ${c ? `<div class="field"><label>Status</label>
      <select id="ce-active">
        <option value="1" ${c.active !== false ? 'selected' : ''}>Active</option>
        <option value="0" ${c.active === false ? 'selected' : ''}>Paused (kept, but not scheduled)</option>
      </select>
    </div>` : ''}
    <button class="btn" data-ce="save">${c ? 'Save' : 'Add chore'}</button>
    ${c ? `<button class="btn danger-ghost" data-ce="delete">Delete chore</button>` : ''}
  `, (sheet) => {
    $('#ce-freq', sheet).addEventListener('change', (e) => {
      $('#ce-day-wrap', sheet).style.display = e.target.value === 'daily' ? 'none' : '';
    });
    sheet.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-ce]');
      if (!btn) return;
      if (btn.dataset.ce === 'delete') {
        if (!confirm(`Delete “${c.name}” for good? (Pausing keeps it around.)`)) return;
        closeSheet();
        act(() => api('/api/chores', { op: 'delete', id: c.id })).then(() => { toast('Chore deleted'); openSettings(); });
        return;
      }
      const freqRaw = $('#ce-freq', sheet).value;
      const chore = {
        name: $('#ce-name', sheet).value,
        room: $('#ce-room', sheet).value,
        minutes: $('#ce-min', sheet).value,
        freq: freqRaw === 'daily' ? 'daily' : Number(freqRaw),
        day: freqRaw === 'daily' ? null : Number($('#ce-day', sheet).value),
        assign: $('#ce-assign', sheet).value,
      };
      if (c && $('#ce-active', sheet)) chore.active = $('#ce-active', sheet).value === '1';
      if (!chore.name.trim()) { toast('Give it a name'); return; }
      if (!c) chore.altOffset = S.data.chores.filter((x) => x.assign === 'alt').length % 2; // stagger turns
      closeSheet();
      act(() => api('/api/chores', c ? { op: 'update', id: c.id, chore } : { op: 'add', chore }))
        .then(() => { toast(c ? 'Saved' : 'Added to the rhythm'); openSettings(); });
    });
  });
}

function importSheet() {
  openSheet(`
    <h3>Import chores</h3>
    <p class="sub">Paste the chores JSON (from Claude after the house walkthrough, or a backup). Replaces the current chore list — the board and history stay. A backup is saved first.</p>
    <div class="field"><textarea id="imp-json" rows="8" placeholder='{ "chores": [ … ] }' style="font-family:monospace;font-size:12.5px"></textarea></div>
    <button class="btn" data-imp>Replace chores</button>
  `, (sheet) => {
    sheet.addEventListener('click', (e) => {
      if (!e.target.closest('[data-imp]')) return;
      let parsed;
      try {
        parsed = JSON.parse($('#imp-json', sheet).value);
      } catch (_) { toast("That doesn't look like JSON"); return; }
      const chores = Array.isArray(parsed) ? parsed : parsed.chores;
      if (!Array.isArray(chores) || !chores.length) { toast('No chores found in that'); return; }
      if (!confirm(`Replace the current chore list with ${chores.length} imported chores?`)) return;
      closeSheet();
      act(() => api('/api/import', { chores })).then(() => { toast(`Imported ${chores.length} chores`); openSettings(); });
    });
  });
}

/* ---------------- onboarding ---------------- */
function renderOnboarding(step) {
  const overlay = $('#overlay');
  if (step === 'names') {
    overlay.innerHTML = `<div class="fullpage"><div class="welcome">
      <img src="/icons/icon-180.png" alt="">
      <h1>Welcome home</h1>
      <p>Hearth splits the house between the two of you —<br>a little every day, never a mountain.</p>
      <form id="ob-names">
        <div class="field"><label style="color:var(--p1)">Your name</label><input id="ob-p1" maxlength="30" required autocomplete="off"></div>
        <div class="field"><label style="color:var(--p2)">Your partner's name</label><input id="ob-p2" maxlength="30" required autocomplete="off"></div>
        <button class="btn" type="submit">Light the hearth</button>
      </form>
    </div></div>`;
    $('#ob-names').addEventListener('submit', (e) => {
      e.preventDefault();
      act(() => api('/api/setup', { names: [$('#ob-p1').value, $('#ob-p2').value] }));
    });
  } else {
    overlay.innerHTML = `<div class="fullpage"><div class="welcome">
      <img src="/icons/icon-180.png" alt="">
      <h1>Who's holding this phone?</h1>
      <p>Just once — so we know who's checking things off.</p>
      <div class="pick-btns">
        ${people().map((p) => `<button data-pick="${p.id}" style="${pcVar(p.id)}">I'm ${esc(p.name)}</button>`).join('')}
      </div>
    </div></div>`;
    overlay.addEventListener('click', function pick(e) {
      const btn = e.target.closest('[data-pick]');
      if (!btn) return;
      overlay.removeEventListener('click', pick);
      S.me = btn.dataset.pick;
      localStorage.setItem('hearth.me', S.me);
      overlay.innerHTML = '';
      render();
    });
  }
}

/* ---------------- actions ---------------- */
function toggleInstance(key, date) {
  const i = findInstance(key);
  if (!i || i.skipped) return;
  const marking = !i.done;
  i.done = marking ? { personId: i.personId, date } : null; // optimistic
  render();
  if (navigator.vibrate) navigator.vibrate(8);
  api('/api/log', { choreId: i.choreId, date, done: marking, personId: i.personId })
    .then(() => render())
    .catch(() => { toast("Couldn't save that"); refresh(true); });
}

/* ---------------- global events ---------------- */
$('#main').addEventListener('click', (e) => {
  const more = e.target.closest('[data-more]');
  if (more) { choreSheet(more.dataset.more); return; }

  const row = e.target.closest('.row[data-key]');
  if (row) {
    const i = findInstance(row.dataset.key);
    if (!i) return;
    const today = localToday();
    const date = S.tab === 'today' ? today : S.data.plan.days[i.day];
    toggleInstance(row.dataset.key, S.tab === 'today' && i.freq !== 'daily' ? today : date);
    return;
  }

  const wk = e.target.closest('[data-week]');
  if (wk) {
    const dir = Number(wk.dataset.week);
    S.week = dir === 0 ? mondayOf(localToday()) : addDays(S.week, dir * 7);
    refresh();
    return;
  }

  const doneBtn = e.target.closest('[data-done]');
  if (doneBtn) {
    const id = doneBtn.dataset.done;
    const t = S.data.tasks.find((t) => t.id === id);
    if (t) { t.doneBy = meId(); t.doneAt = new Date().toISOString(); render(); }
    if (navigator.vibrate) navigator.vibrate(8);
    api('/api/tasks', { op: 'done', id, by: meId() })
      .then(() => { toast('Nice ✓'); render(); })
      .catch(() => { toast("Couldn't save that"); refresh(true); });
    return;
  }

  const reopen = e.target.closest('[data-reopen]');
  if (reopen) {
    act(() => api('/api/tasks', { op: 'reopen', id: reopen.dataset.reopen })).then(() => toast('Back on the board'));
    return;
  }

  if (e.target.closest('[data-hist]')) { S.histOpen = !S.histOpen; render(); return; }
  if (e.target.closest('[data-showall]')) { S.histAll = true; render(); return; }

  const openTask = e.target.closest('[data-open-task]');
  if (openTask) { taskSheet(openTask.dataset.openTask); return; }

  const card = e.target.closest('.task-card[data-task]');
  if (card) taskSheet(card.dataset.task);
});

$('#main').addEventListener('submit', (e) => {
  if (e.target.id !== 'compose-form') return;
  e.preventDefault();
  const input = $('#compose-input');
  const title = input.value.trim();
  if (!title) return;
  input.value = '';
  api('/api/tasks', { op: 'add', title, by: meId() })
    .then((data) => {
      const newest = data.tasks.filter((t) => !t.doneAt).sort((a, b) => b.createdAt.localeCompare(a.createdAt))[0];
      S.flashTask = newest && newest.id;
      render();
    })
    .catch(() => { toast("Couldn't add that"); input.value = title; });
});

$('#tabbar').addEventListener('click', (e) => {
  const tab = e.target.closest('[data-tab]');
  if (!tab) return;
  S.tab = tab.dataset.tab;
  const cur = mondayOf(localToday());
  if (S.tab !== 'week' && S.week !== cur) { S.week = cur; render(); refresh(true); }
  else render();
});

$('#gear').addEventListener('click', () => {
  if (!S.data || !S.data.settings.namesSet) return;
  openSettings();
});

document.addEventListener('keydown', (e) => { if (e.key === 'Escape') closeSheet(); });
document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(true); });
setInterval(() => { if (!document.hidden) refresh(true); }, 60000);

if ('serviceWorker' in navigator && window.isSecureContext) {
  navigator.serviceWorker.register('/sw.js').catch(() => {});
}

applyAppearance();
refresh();
