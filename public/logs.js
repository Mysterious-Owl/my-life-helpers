import { ref, push, set, onValue, query, orderByKey, startAt, endAt } from "https://www.gstatic.com/firebasejs/10.12.0/firebase-database.js";
import { readCache, writeCache, clearCache, enqueue, dequeue, queuedWrites } from "/log-store.js";
import { dayKey } from "/bills.js";

// Data layout (under users/{uid}/logs):
//   series/{slug}              { name, emoji, unit, amounts: [250, 500], goal, color, askAmount, askTime, archived }
//   entries/{YYYY-MM-DD}/{id}  { seriesId, amount, at }, or for a paid bill or settled deal
//                              { payment: "creditCards/{id}", title, amount, at }
// Entries are keyed by local day so a month is a single key-range query.
//
// Every write goes to an on-device queue first and is shown immediately, then
// sent to Firebase. What is on screen = last server data + queued writes.

const $ = (id) => document.getElementById(id);

let db = null;
let uid = null;
let server = { series: null, entries: null }; // null until known, from cache or network
let series = {};
let entriesByDay = {};
let selectedDay = null; // null means "today", so an app left open overnight rolls over
let viewMonth = null;   // "YYYY-MM"
let pendingAdd = null;  // series id from a ?add= home-screen shortcut
let stopSeries = null;
let stopEntries = null;
let toastTimer = null;
let editPayment = null;   // from app.js, edits the bill or deal behind a payment entry
let seriesListener = null;
let editingSeries = null; // id of the series open in the form, null for a new one
let quickLogSignature = null;
let quickLogCards = {}; // series id -> the elements that change with each entry

// --- Dates ---
const pad = (n) => String(n).padStart(2, '0');
const todayKey = () => dayKey(new Date());
const activeDay = () => selectedDay || todayKey();

function parseDay(key) {
  const [y, m, d] = key.split('-').map(Number);
  return new Date(y, m - 1, d);
}

function dayLabel(key) {
  if (key === todayKey()) return 'Today';
  return parseDay(key).toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short' });
}

// --- Helpers ---
// Built with textContent throughout, so user-entered names never reach innerHTML.
function el(tag, props = {}, ...children) {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

const formatNumber = (n) => n.toLocaleString('en-IN', { maximumFractionDigits: 2 });
const formatAmount = (n, unit) => unit ? `${formatNumber(n)} ${unit}` : `${formatNumber(n)}×`;

// The name doubles as the database key; strip characters Firebase forbids in keys.
const slugify = (name) => name.trim().toLowerCase().replace(/[.#$\[\]\/\s\x00-\x1f\x7f]+/g, '-');

// The Android widget uses the same names and the same fallback (see Store.kt).
const COLORS = ['blue', 'coral', 'green', 'yellow', 'violet', 'pink'];
export function colorOf(id) {
  const chosen = series[id]?.color;
  if (COLORS.includes(chosen)) return chosen;
  if (id === 'water') return 'blue';
  return COLORS[[...id].reduce((sum, ch) => sum + ch.charCodeAt(0), 0) % COLORS.length];
}

// Ready to use, but off until switched on in Settings. Saved to the account only then.
const DEFAULT_SERIES = {
  'water': { name: 'Water', emoji: '💧', unit: 'ml', amounts: [250, 500], goal: 2500, color: 'blue' },
  'vitamin-d': { name: 'Vitamin D', emoji: '💊', unit: '', amounts: [1], goal: null, color: 'yellow' },
  'walk': { name: 'Walk', emoji: '🚶', unit: 'km', amounts: [2, 5], goal: 5, color: 'green' },
  'coffee': { name: 'Coffee', emoji: '☕', unit: '', amounts: [1], goal: null, color: 'coral' },
  'exercise': { name: 'Exercise', emoji: '🏋️', unit: 'min', amounts: [30, 45], goal: 30, color: 'violet' },
  'sleep': { name: 'Sleep', emoji: '😴', unit: 'h', amounts: [7, 8], goal: 8, color: 'violet', askAmount: true },
  'reading': { name: 'Reading', emoji: '📖', unit: 'pages', amounts: [10, 20], goal: null, color: 'pink' },
  'fruit': { name: 'Fruit', emoji: '🍎', unit: '', amounts: [1], goal: 2, color: 'coral' },
};

const totalFor = (day, id) => dayEntries(day)
  .filter(([, e]) => e.seriesId === id)
  .reduce((sum, [, e]) => sum + e.amount, 0);

const activeSeries = () => Object.entries(series).filter(([, s]) => !s.archived);
const dayEntries = (key) => Object.entries(entriesByDay[key] || {});

export function showToast(message, onUndo) {
  const toast = $('toast');
  toast.replaceChildren(el('span', { textContent: message }));
  if (onUndo) {
    const undo = el('button', { type: 'button', className: 'text-btn', textContent: 'Undo' });
    undo.addEventListener('click', () => {
      toast.classList.add('hidden');
      onUndo();
    });
    toast.append(undo);
  }
  toast.classList.remove('hidden');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toast.classList.add('hidden'), 6000);
}

// --- Saving ---
const pathRef = (user, path) => ref(db, `users/${user}/logs/${path}`);

// Rebuilds what is on screen from the server data plus queued writes.
function refresh() {
  series = { ...server.series };
  entriesByDay = {};
  for (const [day, entries] of Object.entries(server.entries || {})) entriesByDay[day] = { ...entries };

  for (const [path, value] of queuedWrites(uid)) {
    const [kind, a, b] = path.split('/');
    if (kind === 'series') {
      series[a] = value;
    } else if (a.startsWith(viewMonth)) {
      entriesByDay[a] = entriesByDay[a] || {};
      if (value) entriesByDay[a][b] = value;
      else delete entriesByDay[a][b];
    }
  }
  renderCalendarScreen();
  renderSeriesConfig();
  seriesListener?.(activeSeries());

  // Inside the Android app: hand today's logs straight to the widgets.
  const today = todayKey();
  if (server.series && server.entries && today.startsWith(viewMonth)) {
    window.LifeHelpers?.logs?.(uid, JSON.stringify(series), today, JSON.stringify(entriesByDay[today] || {}));
  }
}

// While offline the Firebase SDK holds this and sends it on reconnect. If the
// app is closed first, the queue is sent again on the next start; that is safe
// because each write sets a fixed path.
async function send(user, path, value) {
  try {
    await set(pathRef(user, path), value);
    dequeue(user, path, value);
    if (user === uid) refresh();
  } catch (error) {
    if (user === uid) showToast(`Could not sync, will retry next time: ${error.message}`);
  }
}

function save(path, value) {
  try {
    enqueue(uid, path, value);
  } catch (error) {
    showToast(`Could not save on this device: ${error.message}`);
    return false;
  }
  send(uid, path, value);
  refresh();
  return true;
}

// --- Logging ---
function logEntry(seriesId, amount, day, time) {
  const s = series[seriesId];
  const at = parseDay(day);
  const now = new Date();
  const [hours, minutes] = time ? time.split(':') : [now.getHours(), now.getMinutes()];
  at.setHours(hours, minutes, time ? 0 : now.getSeconds());

  const path = `entries/${day}/${push(pathRef(uid, `entries/${day}`)).key}`;
  if (save(path, { seriesId, amount, at: at.toISOString() })) {
    const suffix = navigator.onLine ? '' : ' (offline, will sync later)';
    showToast(`${s.emoji} ${s.name}: ${formatAmount(amount, s.unit)} logged${suffix}`, () => save(path, null));
  }
}

function runPendingAdd() {
  if (!pendingAdd) return;
  const id = pendingAdd;
  pendingAdd = null;
  const s = series[id];
  if (!s || s.archived) {
    showToast(`Add a series called "${id}" first, then this shortcut will log it.`);
    return;
  }
  logEntry(id, s.amounts[0], todayKey());
}

// --- Subscriptions ---
function watchMonth() {
  if (stopEntries) stopEntries();
  const month = viewMonth;
  const user = uid;
  server.entries = readCache(user, month);
  const monthQuery = query(
    pathRef(user, 'entries'),
    orderByKey(), startAt(`${month}-01`), endAt(`${month}-31`)
  );
  stopEntries = onValue(monthQuery, (snapshot) => {
    server.entries = snapshot.val() || {};
    writeCache(user, month, server.entries);
    refresh();
  }, (error) => showToast(`Could not load logs: ${error.message}`));
  refresh();
}

function selectDay(key) {
  selectedDay = key === todayKey() ? null : key;
  const month = activeDay().slice(0, 7);
  if (month !== viewMonth) {
    viewMonth = month;
    watchMonth();
  } else {
    renderCalendarScreen();
  }
}

function shiftMonth(delta) {
  const first = parseDay(`${viewMonth}-01`);
  first.setMonth(first.getMonth() + delta);
  const key = dayKey(first);
  selectDay(key.slice(0, 7) === todayKey().slice(0, 7) ? todayKey() : key);
}

// For the Home page, which always deals with today.
export const todayTotal = (id) => totalFor(todayKey(), id);
export const describeAmount = formatAmount;
export const logToday = (id, amount, time) => logEntry(id, amount, todayKey(), time);
export const showToday = () => { if (uid) selectDay(todayKey()); };

export function onSeriesChange(listener) {
  seriesListener = listener;
}

export function startLogs(database, userId, onEditPayment) {
  stopLogs();
  db = database;
  editPayment = onEditPayment;
  uid = userId;
  selectedDay = null;
  viewMonth = todayKey().slice(0, 7);

  // Take ?add= out of the URL straight away so a refresh cannot log twice.
  const params = new URLSearchParams(window.location.search);
  if (params.has('add')) {
    pendingAdd = params.get('add');
    window.history.replaceState({}, '', window.location.pathname);
  }

  // Ask the browser not to evict unsynced logs when the device is low on space.
  navigator.storage?.persist?.();

  server.series = readCache(uid, 'series');
  watchMonth();
  queuedWrites(uid).forEach(([path, value]) => send(uid, path, value));

  // A page the browser is only pre-loading must not write anything yet.
  const addWhenVisible = () => {
    if (document.prerendering) document.addEventListener('prerenderingchange', runPendingAdd, { once: true });
    else runPendingAdd();
  };
  // Known from the on-device copy: log now. Otherwise wait for the server's list.
  if (series[pendingAdd] && !series[pendingAdd].archived) addWhenVisible();

  stopSeries = onValue(pathRef(uid, 'series'), (snapshot) => {
    server.series = snapshot.val() || {};
    writeCache(userId, 'series', server.series);
    refresh();
    addWhenVisible();
  }, (error) => showToast(`Could not load series: ${error.message}`));
}

export function stopLogs() {
  if (stopSeries) stopSeries();
  if (stopEntries) stopEntries();
  stopSeries = stopEntries = null;
  // Logging out removes the readable copy; unsynced writes wait for the next login.
  if (uid) clearCache(uid);
  uid = null;
  server = { series: null, entries: null };
  series = {};
  entriesByDay = {};
}

// --- Rendering: calendar screen ---
function renderCalendarScreen() {
  const waiting = queuedWrites(uid).length;
  $('sync-status').textContent = `${waiting} ${waiting === 1 ? 'change' : 'changes'} saved on this device, waiting to sync`;
  $('sync-status').classList.toggle('hidden', waiting === 0 || navigator.onLine);
  renderQuickLog();
  renderMonth();
  renderDay();
}

function renderQuickLog() {
  const day = activeDay();
  $('quick-log-title').textContent = dayLabel(day);
  const list = activeSeries();
  $('series-empty-state').classList.toggle('hidden', list.length > 0 || !server.series);

  // Rebuild the cards only when the series change. Syncs just update the totals,
  // so they never wipe an amount that is being typed.
  const signature = JSON.stringify(list);
  if (signature !== quickLogSignature) {
    quickLogSignature = signature;
    buildQuickLogCards(list);
  }

  for (const [id, s] of list) {
    const total = totalFor(day, id);
    const { number, target, band } = quickLogCards[id];
    number.textContent = formatNumber(total);
    target.textContent = s.goal ? `of ${formatAmount(s.goal, s.unit)}` : s.unit || (total === 1 ? 'time' : 'times');
    band.style.setProperty('--done', `${s.goal ? Math.min(100, (total / s.goal) * 100) : 0}%`);
  }
}

function buildQuickLogCards(list) {
  quickLogCards = {};
  $('quick-log-list').replaceChildren(...list.map(([id, s]) => {
    const number = el('strong', { className: 'series-total' });
    const target = el('span', { className: 'series-target' });
    const input = el('input', { type: 'number', step: 'any', min: '0', required: true, placeholder: s.unit ? `Amount in ${s.unit}` : 'How many', ariaLabel: `Other amount of ${s.name}` });
    input.inputMode = 'decimal';
    const time = s.askTime ? el('input', { type: 'time', ariaLabel: `Time of ${s.name}, empty for now` }) : null;
    const other = el('form', { className: 'other-form hidden' }, input, ...(time ? [time] : []),
      el('button', { type: 'submit', className: 'btn primary-btn', textContent: 'Log' }));
    other.addEventListener('submit', (e) => {
      e.preventDefault();
      const amount = parseFloat(input.value);
      if (!(amount > 0)) return;
      logEntry(id, amount, activeDay(), time?.value);
      other.reset();
      other.classList.add('hidden');
    });

    const buttons = s.amounts.map((amount) => {
      const btn = el('button', { type: 'button', className: 'amount-chip', textContent: `+${formatNumber(amount)}`, ariaLabel: `Log ${formatAmount(amount, s.unit)} of ${s.name}` });
      btn.addEventListener('click', () => logEntry(id, amount, activeDay()));
      return btn;
    });
    const more = el('button', { type: 'button', className: 'icon-btn', ariaLabel: `Log another amount of ${s.name}` });
    more.innerHTML = '<svg class="icon"><use href="#i-pencil"/></svg>';
    more.addEventListener('click', () => {
      if (!other.classList.toggle('hidden')) input.focus();
    });

    const band = el('section', { className: `band c-${colorOf(id)}` },
      el('span', { className: 'series-emoji', textContent: s.emoji }),
      el('div', { className: 'series-info' },
        el('h2', { className: 'series-name', textContent: s.name }),
        el('div', {}, number, ' ', target)),
      el('div', { className: 'amount-chips' }, ...buttons, more),
      other);
    quickLogCards[id] = { number, target, band };
    return band;
  }));
}

function renderMonth() {
  const first = parseDay(`${viewMonth}-01`);
  const today = todayKey();
  $('month-title').textContent = first.toLocaleDateString('en-GB', { month: 'long', year: 'numeric' });
  $('month-next').disabled = viewMonth >= today.slice(0, 7);

  const daysInMonth = new Date(first.getFullYear(), first.getMonth() + 1, 0).getDate();
  const cells = [];
  for (let d = 1; d <= daysInMonth; d++) {
    const key = `${viewMonth}-${pad(d)}`;
    const ids = [...new Set(dayEntries(key).map(([, e]) => e.seriesId).filter(Boolean))].sort();
    const paid = dayEntries(key).some(([, e]) => e.payment);
    const names = [...ids.map((id) => series[id]?.name || id), ...(paid ? ['payments'] : [])];
    const cell = el('button', {
      type: 'button',
      className: 'day-cell',
      disabled: key > today,
      ariaLabel: `${d} ${names.length ? `, logged ${names.join(', ')}` : ''}`,
      ariaPressed: String(key === activeDay())
    },
      el('span', { className: 'day-number', textContent: d }),
      el('span', { className: 'day-marks' }, ...ids.slice(0, 5).map((id) => {
        // Bar height shows how much of that day's goal was reached.
        const goal = series[id]?.goal;
        const bar = el('i', { className: `c-${colorOf(id)}` });
        bar.style.height = `${goal ? Math.max(20, Math.min(100, (totalFor(key, id) / goal) * 100)) : 100}%`;
        return bar;
      }), ...(paid ? [el('b', { textContent: '₹' })] : []))
    );
    cell.classList.toggle('today', key === today);
    cell.classList.toggle('selected', key === activeDay());
    cell.addEventListener('click', () => selectDay(key));
    cells.push(cell);
  }
  // Weeks start on Monday.
  cells[0].style.gridColumnStart = ((first.getDay() + 6) % 7) + 1;
  $('month-grid').replaceChildren(...cells);
}

function renderDay() {
  const day = activeDay();
  const entries = dayEntries(day).sort(([, a], [, b]) => b.at.localeCompare(a.at));
  $('day-title').textContent = `Logged ${day === todayKey() ? 'today' : dayLabel(day)}`;
  $('day-empty-state').textContent = server.entries
    ? 'Nothing logged on this day.'
    : navigator.onLine ? 'Loading…' : 'This month is not on this device yet. Go online to load it.';
  $('day-empty-state').classList.toggle('hidden', entries.length > 0);

  $('day-list').replaceChildren(...entries.map(([id, entry]) => {
    if (entry.payment) return paymentRow(entry, day);
    const s = series[entry.seriesId] || { name: entry.seriesId, emoji: '•', unit: '' };
    const del = el('button', { type: 'button', className: 'text-btn danger', textContent: 'Delete' });
    del.addEventListener('click', () => {
      const path = `entries/${day}/${id}`;
      if (save(path, null)) showToast('Entry deleted', () => save(path, entry));
    });
    return el('li', { className: `c-${colorOf(entry.seriesId)}` },
      el('div', { className: 'entry-main' },
        el('span', { className: 'entry-name', textContent: `${s.emoji} ${s.name}` }), ' ',
        el('span', { className: 'entry-time', textContent: formatTime(entry.at) })
      ),
      el('strong', { textContent: formatAmount(entry.amount, s.unit) }),
      del
    );
  }));
}

const formatTime = (at) => new Date(at).toLocaleTimeString('en-IN', { hour: 'numeric', minute: '2-digit' });

function paymentRow(entry, day) {
  const edit = el('button', { type: 'button', className: 'text-btn', textContent: 'Edit', ariaLabel: `Edit ${entry.title}` });
  edit.addEventListener('click', () => editPayment(entry, day));
  return el('li', { className: 'payment' },
    el('div', { className: 'entry-main' },
      el('span', { className: 'entry-name', textContent: entry.title }), ' ',
      el('span', { className: 'entry-time', textContent: formatTime(entry.at) })
    ),
    el('strong', { textContent: entry.amount ? entry.amount.toLocaleString('en-IN', { style: 'currency', currency: 'INR' }) : '' }),
    edit
  );
}

// --- Rendering: config screen ---
function renderSeriesConfig() {
  if (!server.series) return;
  // What is on comes first, then what was switched off and the ready-made ones.
  const all = Object.entries({ ...DEFAULT_SERIES, ...series });
  const isOn = (id) => Boolean(series[id] && !series[id].archived);
  const rows = [...all.filter(([id]) => isOn(id)), ...all.filter(([id]) => !isOn(id))];
  $('config-series-list').replaceChildren(...rows.map(([id, s]) => {
    const edit = el('button', { type: 'button', className: 'menu-row' },
      el('span', { className: 'series-emoji', textContent: s.emoji }),
      el('span', { textContent: s.name }),
      el('small', { textContent: s.goal ? `${formatAmount(s.goal, s.unit)} a day` : '' }));
    edit.addEventListener('click', () => {
      editSeries(id);
      $('series-dialog').showModal();
    });
    const toggle = el('input', { type: 'checkbox', className: 'switch', checked: isOn(id), ariaLabel: `Log ${s.name}` });
    toggle.setAttribute('role', 'switch');
    toggle.addEventListener('change', () => {
      const { archived, ...data } = s;
      save(`series/${id}`, toggle.checked ? data : { ...data, archived: true });
      showToast(`${s.name} is ${toggle.checked ? 'on' : 'off'}`);
    });
    const li = el('li', { className: 'series-row' }, edit, toggle);
    li.classList.toggle('off', !isOn(id));
    return li;
  }));
}

// Fills the form with a series, or empties it for a new one.
export function editSeries(id) {
  const s = series[id] || DEFAULT_SERIES[id];
  editingSeries = s ? id : null;
  $('config-series-form').reset();
  $('series-dialog-title').textContent = s ? `${s.emoji} ${s.name}` : 'Something to log';
  if (!s) return;
  $('config-series-name').value = s.name;
  $('config-series-emoji').value = s.emoji;
  $('config-series-unit').value = s.unit;
  $('config-series-amounts').value = s.amounts.join(', ');
  $('config-series-goal').value = s.goal || '';
  document.querySelector(`input[name="series-color"][value="${series[id] ? colorOf(id) : s.color}"]`).checked = true;
  $('config-series-ask-amount').checked = Boolean(s.askAmount);
  $('config-series-ask-time').checked = Boolean(s.askTime);
}

const saveSeries = (data, id = slugify(data.name)) => save(`series/${id}`, data);

// --- Events ---
$('config-series-form').addEventListener('submit', (e) => {
  e.preventDefault();
  if (!uid) return;
  const form = e.target;
  const name = $('config-series-name').value.trim();
  if (!name) return;
  const amounts = $('config-series-amounts').value.split(',').map(Number).filter((n) => n > 0);
  const goal = parseFloat($('config-series-goal').value);
  const saved = saveSeries({
    name,
    emoji: $('config-series-emoji').value.trim() || '📌',
    unit: $('config-series-unit').value.trim(),
    amounts: amounts.length ? amounts : [1],
    goal: goal > 0 ? goal : null,
    color: form.elements['series-color'].value,
    askAmount: $('config-series-ask-amount').checked,
    askTime: $('config-series-ask-time').checked
  }, editingSeries || undefined);
  if (saved) {
    $('series-dialog').close();
    showToast(`${name} saved`);
  }
});

$('add-water-btn').addEventListener('click', () => {
  if (uid) saveSeries(DEFAULT_SERIES.water, 'water');
});
$('month-prev').addEventListener('click', () => shiftMonth(-1));
$('month-next').addEventListener('click', () => shiftMonth(1));
$('month-today').addEventListener('click', () => selectDay(todayKey()));

document.addEventListener('visibilitychange', () => {
  if (!document.hidden && uid) selectDay(activeDay());
});

for (const type of ['online', 'offline']) {
  window.addEventListener(type, () => { if (uid) renderCalendarScreen(); });
}
