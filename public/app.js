import { initializeApp } from "https://www.gstatic.com/firebasejs/13.5.1/firebase-app.js";
import { initializeAuth, indexedDBLocalPersistence, browserLocalPersistence, signInWithEmailAndPassword, onAuthStateChanged, signOut } from "https://www.gstatic.com/firebasejs/13.5.1/firebase-auth.js";
import { getDatabase, forceWebSockets, ref, push, onValue, remove, update, set } from "https://www.gstatic.com/firebasejs/13.5.1/firebase-database.js";
import { startLogs, stopLogs, showToast, onSeriesChange, editSeries, colorOf, todayTotal, describeAmount, formatNumber, logToday, showToday, showWeek, hideWeek } from "/logs.js";
import { dayKey, addDays, daysBetween, billDates, newBillDates, expectedBill, dueStrip, URGENT_DAYS } from "/bills.js";
import { startTasks, stopTasks, onTasksChange, openTask, openList } from "/todo.js";
import { describeOpen } from "/tasks.js";
import { paise, addMoney, netOf, groupDeals, originalAmount, splitPayment } from "/deals.js";

// Your web app's Firebase configuration
const firebaseConfig = {
  apiKey: "AIzaSyAbK97QU1v2D2Nnp4lCGaVQcSZKOFdngqg",
  authDomain: "my-life-helpers.firebaseapp.com",
  databaseURL: "https://my-life-helpers-default-rtdb.firebaseio.com",
  projectId: "my-life-helpers",
  storageBucket: "my-life-helpers.firebasestorage.app",
  messagingSenderId: "942135098337",
  appId: "1:942135098337:web:99c197d265d6667182f0a0"
};

// Initialize Firebase
const app = initializeApp(firebaseConfig);
// Without the parts for logging in through a pop-up, which load more scripts from Google.
const auth = initializeAuth(app, { persistence: [indexedDBLocalPersistence, browserLocalPersistence] });
forceWebSockets(); // the older way to connect loads scripts, which the rules in firebase.json block
const db = getDatabase(app);

const $ = (id) => document.getElementById(id);

// Present only inside the Android app, which needs the login for widgets and reminders.
const native = window.LifeHelpers;
// Versions before 2.3 cannot open other apps.
const canOpenApps = typeof native?.openApp === 'function';

// State
let currentUser = null;
let authKnown = false; // true once Firebase has checked the saved login
let creditCards = {};
let people = {};
let reminders = { graceDays: 3, alarmTime: '18:00' };
let quickButtons = null; // null until chosen; the widget then shows the first eight series
let myApps = {}; // { name, package } for an Android app, { name, url } for a website
let bills = {};
let deals = {};
let logSeries = [];
let openTasks = []; // [id, task] of what is still to do
let billsLoaded = false;
let editingCardId = null;
let editingPersonId = null;
let unsubscribe = [];

const userRef = (path) => ref(db, `users/${currentUser.uid}/${path}`);

// --- Routing ---
const SCREENS = { '/home': 'home', '/calendar': 'calendar', '/week': 'week', '/tasks': 'tasks', '/cards': 'cards', '/people': 'people', '/config': 'config' };

const SETTINGS = ['series', 'buttons', 'widgets', 'cards', 'reminders', 'people', 'apps'];

function navigateTo(path) {
  window.history.pushState({ inApp: true }, "", path);
  handleRoute();
  window.scrollTo(0, 0);
}

function handleRoute() {
  const signedIn = Boolean(currentUser);
  let path = window.location.pathname;
  let section = path.startsWith('/config/') ? path.slice('/config/'.length) : null;
  if (signedIn && !SCREENS[path] && !SETTINGS.includes(section)) {
    // /debt-tracker is the old address of the cards page.
    // /apps was a page of its own before it moved to Settings.
    path = path === '/debt-tracker' ? '/cards' : path === '/apps' ? '/config/apps' : section === null ? '/home' : '/config';
    section = path === '/config/apps' ? 'apps' : null;
    window.history.replaceState({}, "", path);
  }
  document.querySelectorAll('dialog[open]').forEach((dialog) => dialog.close());

  $('login-screen').classList.toggle('hidden', signedIn || !authKnown);
  $('navbar').classList.toggle('hidden', !signedIn);
  for (const [route, name] of Object.entries(SCREENS)) {
    const active = signedIn && (route === path || (section !== null && route === '/config'));
    $(`${name}-screen`).classList.toggle('hidden', !active);
    const nav = $(`nav-${name}`);
    if (!nav) continue; // the week, which belongs to Calendar
    const current = active || (signedIn && name === 'calendar' && path === '/week');
    nav.classList.toggle('active', current);
    if (current) nav.setAttribute('aria-current', 'page');
    else nav.removeAttribute('aria-current');
  }
  // Phones show the menu or one section, wide screens the menu beside a section.
  $('config-screen').classList.toggle('in-section', section !== null);
  const shown = section || 'series';
  SETTINGS.forEach((name) => $(`settings-${name}`).classList.toggle('hidden', name !== shown));
  document.querySelectorAll('.menu-row[href]').forEach((row) =>
    row.classList.toggle('active', row.getAttribute('href') === `/config/${shown}`));

  if (path === '/home') showToday();
  if (signedIn && path === '/week') showWeek();
  else hideWeek();
  if (signedIn && section === 'widgets') renderWidgets();
  if (signedIn && (section === 'cards' || section === 'apps')) loadInstalledApps();
}

// Links inside the app change the screen without loading the page again
document.querySelectorAll('.nav-link, .nav-link-inline, .menu-row[href], .back').forEach((link) => {
  link.addEventListener('click', (e) => {
    e.preventDefault();
    // Back to the menu that opened this section, so the phone's back button does not return here.
    if (link.matches('.back') && window.history.state?.inApp) window.history.back();
    else navigateTo(link.getAttribute('href'));
  });
});
window.addEventListener('popstate', handleRoute);

// --- Dialogs ---
// What has to be ready before a form opens for something new
const beforeOpen = {
  'card-dialog': () => fillCardForm(null),
  'person-dialog': () => fillPersonForm(null),
  'app-dialog': () => loadInstalledApps(),
  'series-dialog': () => editSeries(null),
  'task-dialog': () => openTask(null),
  'list-dialog': () => openList(null),
};
document.querySelectorAll('[data-open]').forEach((btn) => btn.addEventListener('click', () => {
  btn.closest('dialog')?.close();
  beforeOpen[btn.dataset.open]?.();
  if (!$(btn.dataset.open).open) $(btn.dataset.open).showModal();
}));
document.querySelectorAll('[data-close]').forEach((btn) => btn.addEventListener('click', () => btn.closest('dialog').close()));

// --- Auth ---
// Firebase checks a saved login over the internet, which takes seconds. So the
// app opens for the last user straight away (see the end of this file), and goes
// back to the login screen only if that check fails. The database itself waits
// for the check before it sends or receives anything.
const LAST_USER = 'last-user';

function startSession(user) {
  currentUser = user;
  localStorage.setItem(LAST_USER, user.uid);
  showSaved();
  handleRoute();
  loadConfig();
  loadTransactions();
  startLogs(db, user.uid, editPayment);
  startTasks(db, user.uid);
}

function endSession() {
  unsubscribe.forEach((stop) => stop());
  unsubscribe = [];
  currentUser = null;
  localStorage.removeItem(LAST_USER);
  localStorage.removeItem(SAVED_CONFIG);
  localStorage.removeItem(SAVED_MONEY);
  stopLogs();
  stopTasks();
}

onAuthStateChanged(auth, (user) => {
  authKnown = true;
  if (user) {
    if (currentUser && currentUser.uid !== user.uid) endSession();
    if (currentUser) currentUser = user;
    else startSession(user);
    native?.signedIn(user.uid, user.refreshToken);
  } else {
    endSession();
    // Redirect to root/login on logout
    window.history.replaceState({}, "", "/");
    handleRoute();
  }
});

$('login-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  const btn = $('login-btn');
  const loginError = $('login-error');
  try {
    btn.disabled = true;
    btn.textContent = 'Signing In...';
    await signInWithEmailAndPassword(auth, $('email').value, $('password').value);
    loginError.classList.add('hidden');
    $('login-form').reset();
  } catch (error) {
    loginError.textContent = error.message;
    loginError.classList.remove('hidden');
  } finally {
    btn.disabled = false;
    btn.textContent = 'Sign In';
  }
});

$('logout-btn').addEventListener('click', () => {
  native?.signedOut();
  signOut(auth);
});

// Tells the Android app to refresh its widgets and reminders.
let nativeTimer = null;
function notifyNative() {
  if (!native) return;
  clearTimeout(nativeTimer);
  nativeTimer = setTimeout(() => native.changed(), 800);
}

// --- Configuration Logic ---
// The last data seen is kept on the device, so every screen shows at once and
// offline. Logging out removes it. Cards, bills and deals can be changed only
// once the server has answered, so that nothing is paid twice from an old copy.
const SAVED_CONFIG = 'saved-config';
const SAVED_MONEY = 'saved-money';
const awaited = new Set();

function readSaved(key) {
  try { return JSON.parse(localStorage.getItem(key)) || {}; } catch { return {}; }
}

function save(key, data) {
  try {
    localStorage.setItem(key, JSON.stringify(data));
  } catch (error) {
    localStorage.removeItem(key); // better nothing than an old list
    console.warn('Could not keep a copy on this device', error);
  }
}

const saveMoney = () => save(SAVED_MONEY, { bills, deals });

function arrived(what) {
  awaited.delete(what);
  updateOnlineState();
}

function takeConfig(data) {
  creditCards = data.creditCards || {};
  people = data.people || {};
  reminders = { graceDays: 3, alarmTime: '18:00', ...data.reminders };
  quickButtons = data.quickButtons || null;
  myApps = data.apps || {};
  renderApps();
  renderConfig();
  renderHomeLog();
  renderSelects();
  renderCards();
  renderDeals();
}

function showSaved() {
  for (const what of ['config', 'bills', 'deals']) awaited.add(what);
  const money = readSaved(SAVED_MONEY);
  bills = money.bills || {};
  deals = money.deals || {};
  billsLoaded = Boolean(money.bills);
  takeConfig(readSaved(SAVED_CONFIG));
  updateOnlineState();
}

function loadConfig() {
  unsubscribe.push(onValue(userRef('config'), (snapshot) => {
    const data = snapshot.val() || {};
    save(SAVED_CONFIG, data);
    takeConfig(data);
    arrived('config');
    notifyNative();
  }));
}

function fillCardForm(id) {
  const card = creditCards[id];
  editingCardId = card ? id : null;
  $('config-cc-form').reset();
  $('card-dialog-title').textContent = card ? card.name : 'Add a card';
  $('config-cc-remove').classList.toggle('hidden', !card);
  loadInstalledApps();
  if (canOpenApps) selectApp($('config-cc-app'), card?.app, card?.bank);
  if (!card) return;
  $('config-cc-name').value = card.name;
  $('config-cc-bank').value = card.bank;
  $('config-cc-bill').value = card.billDay || '';
  $('config-cc-due').value = card.dueDay;
}

function fillPersonForm(id) {
  const person = people[id];
  editingPersonId = person ? id : null;
  $('person-dialog-title').textContent = person ? person.name : 'Add a person';
  $('config-person-name').value = person ? person.name : '';
  $('config-person-remove').classList.toggle('hidden', !person);
}

$('config-cc-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  if (!currentUser) return;
  const data = {
    name: $('config-cc-name').value,
    bank: $('config-cc-bank').value,
    billDay: Number($('config-cc-bill').value),
    dueDay: Number($('config-cc-due').value)
  };
  if (canOpenApps) data.app = $('config-cc-app').value || null;
  const id = editingCardId;
  $('card-dialog').close();
  showToast(`${data.name} saved`);
  if (id) await update(userRef(`config/creditCards/${id}`), data);
  else await push(userRef('config/creditCards'), data);
});

$('config-person-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  if (!currentUser) return;
  const name = $('config-person-name').value;
  const id = editingPersonId;
  $('person-dialog').close();
  showToast(`${name} saved`);
  if (id) await update(userRef(`config/people/${id}`), { name });
  else await push(userRef('config/people'), { name });
});

$('config-reminders-form').addEventListener('change', async () => {
  const graceDays = Number($('config-grace').value);
  const alarmTime = $('config-alarm').value;
  if (!$('config-reminders-form').reportValidity()) return;
  await set(userRef('config/reminders'), { graceDays, alarmTime });
  showToast('Reminders saved');
});

function removeConfig(path) {
  if (!confirm('Remove this configuration? Active transactions will lose their name reference.')) return;
  remove(userRef(`config/${path}`));
  document.querySelectorAll('dialog[open]').forEach((dialog) => dialog.close());
}
$('config-cc-remove').addEventListener('click', () => removeConfig(`creditCards/${editingCardId}`));
$('config-person-remove').addEventListener('click', () => removeConfig(`people/${editingPersonId}`));

// A row that opens its form when tapped
function editRow(html, onClick) {
  const li = document.createElement('li');
  li.innerHTML = `<button type="button" class="menu-row">${html}</button>`;
  li.firstElementChild.addEventListener('click', onClick);
  return li;
}

function renderConfig() {
  $('config-cc-list').replaceChildren(...Object.entries(creditCards).map(([id, card]) => editRow(
    `<span>${escapeHtml(card.name)} <span class="item-subtext">${escapeHtml(card.bank.replace(/ Bank$/, ''))}</span></span>
     <small>${card.billDay ? `${ordinal(card.billDay)}, due ${ordinal(card.dueDay)}` : `Due ${ordinal(card.dueDay)}, no bill date`}</small>`,
    () => {
      fillCardForm(id);
      $('card-dialog').showModal();
    }
  )));

  $('config-person-list').replaceChildren(...Object.entries(people).map(([id, person]) => editRow(
    `<span>${escapeHtml(person.name)}</span>`,
    () => {
      fillPersonForm(id);
      $('person-dialog').showModal();
    }
  )));

  $('config-grace').value = reminders.graceDays;
  $('config-alarm').value = reminders.alarmTime;
  $('menu-cards').textContent = Object.keys(creditCards).length;
  $('menu-people').textContent = Object.keys(people).length;
  $('menu-reminders').textContent = `${reminders.graceDays} days, ${reminders.alarmTime}`;
  renderQuickButtons();
}

// --- My apps ---
const appIcons = new Map();

// A data URL, or '' if the app is not on this phone
function appIcon(pkg) {
  if (!appIcons.get(pkg)) appIcons.set(pkg, native.appIcon(pkg));
  return appIcons.get(pkg);
}

// Names come with the list of installed apps, which is slow to read, so they are kept.
const APP_NAMES = 'app-names';
let appNames = JSON.parse(localStorage.getItem(APP_NAMES)) || {};
let namesRequested = false;

function appName(pkg) {
  if (!appNames[pkg] && !namesRequested) {
    namesRequested = true;
    setTimeout(() => {
      loadInstalledApps();
      renderCards();
    });
  }
  return appNames[pkg] || 'Bank app';
}

function openApp(pkg, name) {
  if (!native.openApp(pkg)) showToast(`${name} is not on this phone`);
}

// Tapping a row opens the app or website.
function appRow([id, app]) {
  const opens = app.url || canOpenApps;
  const li = document.createElement('li');
  const open = document.createElement(app.url ? 'a' : 'button');
  open.className = 'menu-row app-row';
  const icon = app.url || !canOpenApps ? '' : appIcon(app.package);
  const image = document.createElement(icon ? 'img' : 'span');
  image.className = 'app-icon';
  if (icon) Object.assign(image, { src: icon, alt: '' });
  else {
    image.textContent = [...app.name][0].toUpperCase();
    image.setAttribute('aria-hidden', 'true');
  }
  const text = document.createElement('span');
  text.className = 'item-main';
  text.innerHTML = `<span class="item-name">${escapeHtml(app.name)}</span>`;
  const note = app.url ? app.url.replace(/^https?:\/\/([^/]+).*/, '$1')
    : !opens ? `Opens only from the Android app${native ? ', version 2.3 or later' : ''}`
      : icon ? '' : 'Not on this phone';
  if (note) text.innerHTML += `<span class="item-subtext">${escapeHtml(note)}</span>`;
  open.append(image, text);
  if (app.url) Object.assign(open, { href: app.url, target: '_blank', rel: 'noopener' });
  else {
    Object.assign(open, { type: 'button', disabled: !opens });
    open.addEventListener('click', () => openApp(app.package, app.name));
  }
  const removeBtn = document.createElement('button');
  Object.assign(removeBtn, { type: 'button', className: 'text-btn danger', textContent: 'Remove' });
  removeBtn.setAttribute('aria-label', `Remove ${app.name}`);
  removeBtn.addEventListener('click', () => {
    if (!navigator.onLine) return showToast('Go online to remove an app.');
    remove(userRef(`config/apps/${id}`));
    showToast(`${app.name} removed`, () => set(userRef(`config/apps/${id}`), app));
  });
  li.append(open, removeBtn);
  return li;
}

function renderApps() {
  const all = Object.entries(myApps);
  $('config-app-list').replaceChildren(...all.map(appRow));
  $('apps-empty').classList.toggle('hidden', all.length > 0);
  $('menu-apps').textContent = all.length;
}

let installedApps = null;

// Reading every app's name takes a moment, so only when Settings opens.
function loadInstalledApps() {
  if (!canOpenApps || installedApps) return;
  installedApps = JSON.parse(native.installedApps());
  appNames = Object.fromEntries(installedApps.map((app) => [app.package, app.name]));
  localStorage.setItem(APP_NAMES, JSON.stringify(appNames));
  const options = () => installedApps.map((app) => new Option(app.name, app.package));
  $('config-app').replaceChildren(new Option('Select app', ''), ...options());
  $('config-cc-app').replaceChildren(new Option('None', ''), ...options());
}

function selectApp(select, pkg, name) {
  select.value = pkg || '';
  // Keep a choice made on another phone.
  if (select.selectedIndex < 0) select.append(new Option(`${name} app (not on this phone)`, pkg, false, true));
}

$('config-app-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  if (!currentUser) return;
  const { value, text } = $('config-app').selectedOptions[0];
  $('config-app-form').reset();
  $('app-dialog').close();
  if (Object.values(myApps).some((app) => app.package === value)) return showToast(`${text} is already in My apps`);
  showToast(`${text} added to My apps`);
  await push(userRef('config/apps'), { name: text, package: value });
});

$('config-link-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  if (!currentUser) return;
  const name = $('config-link-name').value.trim();
  const url = $('config-link-url').value;
  if (!name) return;
  $('config-link-form').reset();
  $('app-dialog').close();
  showToast(`${name} added to My apps`);
  await push(userRef('config/apps'), { name, url });
});

$('config-app-form').classList.toggle('hidden', !canOpenApps);
$('config-cc-app-group').classList.toggle('hidden', !canOpenApps);

// --- Quick buttons widget (Android) ---
function renderQuickButtons() {
  const chosen = quickButtons || logSeries.map(([id]) => id);
  $('quick-buttons').replaceChildren(...Array.from({ length: 8 }, (_, i) => {
    const select = document.createElement('select');
    select.setAttribute('aria-label', `Button ${i + 1}`);
    select.append(new Option('Empty', ''), ...logSeries.map(([id, s]) => new Option(`${s.emoji} ${s.name}`, id)));
    select.value = chosen[i] || '';
    if (select.selectedIndex < 0) select.value = '';
    select.addEventListener('change', () => {
      const values = [...$('quick-buttons').children].map((el) => el.value);
      set(userRef('config/quickButtons'), values).then(() => showToast('Log buttons saved'));
    });
    return select;
  }));
}

onSeriesChange((list) => {
  logSeries = list;
  $('menu-series').textContent = `${list.length} on`;
  renderQuickButtons();
  renderHomeLog();
  notifyNative();
});

onTasksChange((open) => {
  openTasks = open;
  renderPending();
});

// --- Widgets (Android) ---
const WIDGETS = [
  ['bills', 'Card bills', 'Late, grace period and due. Tap a circle when a bill is paid.'],
  ['todo', 'To-do', 'Add to-dos and tick them off.'],
  ['quick', '8 log buttons', 'One tap logs. Choose them in Log buttons.'],
  ['single', 'One thing to log', 'For water or anything else, with its goal.'],
];
$('get-app-note').classList.toggle('hidden', Boolean(native));

// The pictures are the real widgets, drawn by the app with what they show now.
function renderWidgets() {
  if (!native) return;
  // Versions before 2.7 know only the two for logging, and have no pictures.
  const previews = typeof native.widgetPreview === 'function';
  $('widget-list').replaceChildren(...WIDGETS.filter(([kind]) => previews || kind === 'quick' || kind === 'single').map(([kind, name, hint]) => {
    const li = document.createElement('li');
    li.innerHTML = `
      <div class="widget-head">
        <div class="item-main"><h2>${name}</h2><p class="item-subtext">${hint}</p></div>
        <button type="button" class="btn primary-btn" aria-label="Add ${name} widget">Add</button>
      </div>`;
    li.querySelector('button').addEventListener('click', () => native.addWidget(kind));
    const picture = previews && native.widgetPreview(kind);
    if (picture) li.append(Object.assign(document.createElement('img'), { src: picture, alt: `${name} widget`, className: `widget-${kind}` }));
    return li;
  }));
}

function renderSelects() {
  const fill = (select, label, options) => {
    const previous = select.value;
    select.replaceChildren(new Option(label, '', true, true), ...options);
    select.options[0].disabled = true;
    if (options.some((option) => option.value === previous)) select.value = previous;
  };
  fill($('cc-select'), 'Select card', Object.entries(creditCards).map(([id, c]) => new Option(`${c.name} (${c.bank})`, id)));
  fill($('person-select'), 'Select person', Object.entries(people).map(([id, p]) => new Option(p.name, id)));
}

// --- Cards ---
function suggestDates() {
  const id = $('cc-select').value;
  const card = creditCards[id];
  return card ? newBillDates(id, card, Object.values(bills), dayKey(new Date())) : null;
}

function selectCard(id) {
  $('cc-select').value = id;
  $('cc-bill-due').value = suggestDates()?.dueDate || '';
}
$('cc-select').addEventListener('change', (e) => selectCard(e.target.value));

$('add-cc-bill-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  if (!currentUser) return;
  const cardId = $('cc-select').value;
  const amount = parseFloat($('cc-bill-amount').value);
  const dueDate = $('cc-bill-due').value;
  if (!cardId || isNaN(amount) || !dueDate) return;
  const { billDate } = suggestDates();
  $('add-cc-bill-form').reset();
  $('bill-dialog').close();
  await push(userRef('transactions/creditCards'), {
    cardId, amount, billDate, dueDate, dateAdded: new Date().toISOString(), isPaid: false
  });
});

const cardLabel = (card) => `${card.name} (${card.bank})`;

function unpaidBills() {
  return Object.entries(bills).filter(([, bill]) => !bill.isPaid).map(([id, bill]) => {
    const card = creditCards[bill.cardId] || { name: 'Unknown Card', bank: '?', dueDay: 31 };
    return { id, bill, card, ...billDates(bill, card) };
  }).sort((a, b) => a.dueDate.localeCompare(b.dueDate));
}

// Statements that are out but were not added: due like any bill, amount unknown.
function expectedBills() {
  if (!billsLoaded) return [];
  const today = dayKey(new Date());
  return Object.entries(creditCards).flatMap(([cardId, card]) => {
    const dates = expectedBill(cardId, card, Object.values(bills), today);
    return dates ? [{ cardId, card, ...dates }] : [];
  });
}

const allDue = () => [...unpaidBills(), ...expectedBills()].sort((a, b) => a.dueDate.localeCompare(b.dueDate));

function dueStatus(dueDate) {
  const today = dayKey(new Date());
  const graceEnd = addDays(dueDate, reminders.graceDays);
  if (dueDate === today) return 'Due today';
  if (dueDate > today) return `Due ${shortDate(dueDate)}`;
  if (graceEnd === today) return 'Last grace day';
  return graceEnd > today ? `Grace till ${shortDate(graceEnd)}` : `Was due ${shortDate(dueDate)}`;
}

// On Cards, two lines: card, bank and due date, then amount, bank app and "no bill".
// On Home a short row: card and due date, then the amount. Tapping it opens the edit form.
function billRow(due, short = false) {
  const { id, bill, card, cardId, dueDate } = due;
  const label = cardLabel(card);
  const urgent = daysBetween(dayKey(new Date()), dueDate) <= URGENT_DAYS;
  const li = document.createElement('li');
  li.className = short ? 'bill-short' : 'bill';
  li.innerHTML = short ? shortBill(due, urgent) : `
    ${paidButton(`Mark ${label} bill paid`)}
    <div class="bill-line">
      <span class="bill-name">${escapeHtml(card.name)}</span>
      <span class="bill-bank">${escapeHtml(card.bank.replace(/ Bank$/, ''))}</span>
      <span class="bill-due ${urgent ? 'urgent-text' : ''}">${dueStatus(dueDate)}</span>
    </div>
    <div class="bill-line">
      ${bill
    ? `<button type="button" class="amount-btn" aria-label="Edit ${escapeHtml(label)} bill of ${formatINR(bill.amount)}">${formatINR(bill.amount)}<svg class="icon"><use href="#i-pencil"/></svg></button>`
    : `<input type="number" class="amount-input" data-card="${escapeHtml(cardId)}" min="0" step="0.01" inputmode="decimal" enterkeyhint="done" placeholder="₹ Amount" aria-label="${escapeHtml(label)} bill amount">`}
      ${canOpenApps && card.app ? `<button type="button" class="text-btn open-app">${escapeHtml(appName(card.app))}</button>` : ''}
      ${bill ? '' : `<button type="button" class="no-bill" title="No bill" aria-label="No ${escapeHtml(label)} bill this time"><svg class="icon"><use href="#i-none"/></svg></button>`}
    </div>
  `;
  // Keeps the focus in the amount box, so a tap here does not also save a half-typed amount.
  li.querySelectorAll('button').forEach((btn) => btn.addEventListener('mousedown', (e) => e.preventDefault()));

  const input = li.querySelector('.amount-input');
  const takeAmount = () => {
    const amount = parseFloat(input.value) || 0;
    input.value = '';
    return amount;
  };
  input?.addEventListener('keydown', (e) => { if (e.key === 'Enter') input.blur(); });
  input?.addEventListener('blur', () => {
    // Not when the row is being redrawn, or when switching to the bank app to look up the amount.
    if (redrawing || !document.hasFocus()) return;
    const amount = takeAmount();
    if (amount > 0) addBill(due, amount);
  });

  const paidTitle = `${label} bill paid`;
  li.querySelector('.paid-btn').addEventListener('click', () =>
    (bill ? markPaid('creditCards', id, bill, paidTitle) : markExpectedPaid(due, paidTitle, takeAmount())));
  li.querySelector('.amount-btn, .bill-edit')?.addEventListener('click', () => editTransaction('creditCards', id, `${label} bill`));
  li.querySelector('.no-bill')?.addEventListener('click', () => skipBill(due));
  li.querySelector('.open-app')?.addEventListener('click', () => openApp(card.app, `The ${card.bank} app`));
  return li;
}

function shortBill({ bill, card, cardId, dueDate }, urgent) {
  const label = escapeHtml(cardLabel(card));
  // The bank only where the name alone could mean two cards
  const twin = Object.values(creditCards).filter(({ name }) => name === card.name).length > 1;
  const text = `
    <span class="item-main">
      <span class="item-name">${escapeHtml(twin ? cardLabel(card) : card.name)}</span>
      <span class="item-subtext ${urgent ? 'urgent-text' : ''}">${dueDay(dueDate)}</span>
    </span>`;
  return paidButton(`Mark ${cardLabel(card)} bill paid`) + (bill
    ? `<button type="button" class="deal-btn bill-edit" title="Edit">${text}<span class="item-amount">${shortINR(bill.amount)}</span></button>`
    : `${text}
      <input type="number" class="amount-input" data-card="${escapeHtml(cardId)}" min="0" step="0.01" inputmode="decimal" enterkeyhint="done" placeholder="₹ Amount" aria-label="${label} bill amount">
      <button type="button" class="no-bill" title="No bill" aria-label="No ${label} bill this time"><svg class="icon"><use href="#i-none"/></svg></button>`);
}

// "Due tomorrow", or "Sat 2 Jan"
function dueDay(dueDate) {
  const days = daysBetween(dayKey(new Date()), dueDate);
  if (days < 1) return dueStatus(dueDate);
  return days === 1 ? 'Due tomorrow'
    : new Date(`${dueDate}T00:00:00`).toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short' }).replace(',', '');
}

// Redraws a list of bills without losing an amount that is being typed.
let redrawing = false;
function drawBills(list, rows) {
  const active = document.activeElement;
  const typing = list.contains(active) && active.matches('.amount-input') ? active : null;
  redrawing = true;
  list.replaceChildren(...rows);
  redrawing = false;
  const input = typing && [...list.querySelectorAll('.amount-input')].find((el) => el.dataset.card === typing.dataset.card);
  if (input) {
    input.value = typing.value;
    input.focus({ preventScroll: true });
  }
}

function addBill({ cardId, card, billDate, dueDate }, amount) {
  const bill = push(userRef('transactions/creditCards'), {
    cardId, amount, billDate, dueDate, dateAdded: new Date().toISOString(), isPaid: false
  });
  showToast(`${cardLabel(card)}: ${formatINR(amount)} added`, () => remove(bill));
}

function skipBill({ cardId, card, billDate }) {
  const skip = (date) => update(userRef(`config/creditCards/${cardId}`), { skippedBill: date });
  skip(billDate);
  showToast(`${cardLabel(card)}: no bill this time`, () => skip(card.skippedBill || null));
}

function renderCards() {
  const due = allDue();
  const noAmount = due.filter(({ bill }) => !bill).length;
  drawBills($('cc-list'), due.map((bill) => billRow(bill)));
  $('cc-total-amount').textContent = formatINR(due.reduce((sum, { bill }) => sum + (bill?.amount || 0), 0));
  $('cc-total-label').textContent = `to pay${noAmount ? `, plus ${noAmount} without amount` : ''}`;
  $('cc-empty-state').classList.toggle('hidden', due.length > 0);

  const undated = Object.values(creditCards).filter((card) => !card.billDay).map((card) => card.name);
  $('cc-undated').classList.toggle('hidden', undated.length === 0);
  $('cc-undated').textContent = `Set a bill date in Settings to get reminders for ${undated.join(', ')}.`;
  renderPending();
}

// --- Home ---
const HOME_BILLS = 3; // the rest are on Cards

function renderPending() {
  const { days, late, soon, later } = dueStrip(allDue(), dayKey(new Date()));
  const due = [...late, ...soon, ...later];
  // Every late bill, then the next ones.
  const next = soon.slice(0, Math.max(1, HOME_BILLS - late.length));
  const rows = next.map((bill) => billRow(bill, true));
  const more = due.length - late.length - next.length;
  if (more) rows.push(linkRow(`<b>${more} ${late.length || next.length ? 'more ' : ''}${more === 1 ? 'bill' : 'bills'}</b>`, '/cards'));
  const open = Object.values(deals).filter((deal) => !deal.isPaid);
  if (open.length) {
    const net = netOf(open);
    rows.push(linkRow(`<b>${open.length} open ${open.length === 1 ? 'deal' : 'deals'}</b> <span class="item-subtext">${net < 0 ? 'you owe' : 'owed'} ${shortINR(Math.abs(net))} net</span>`, '/people'));
  }
  const todo = describeOpen(openTasks, dayKey(new Date()));
  if (todo.count) rows.push(linkRow(`<b>${todo.count} to do</b>${todo.now ? ` <span class="urgent-text">${todo.now} for today</span>` : ''}`, '/tasks'));
  drawBills($('home-late'), late.map((bill) => billRow(bill, true)));
  drawBills($('home-pending'), rows);
  renderStrip(days, soon);
  $('home-pending-note').classList.toggle('hidden', billsLoaded);

  const total = addMoney(...due.map(({ bill }) => bill?.amount || 0));
  const noAmount = due.filter(({ bill }) => !bill).length;
  $('home-title').textContent = !billsLoaded ? 'Home'
    : total ? `${shortINR(total)} to pay`
      : due.length ? `${due.length} ${due.length === 1 ? 'bill' : 'bills'} to pay` : todo.count ? 'No bills to pay' : 'All clear';
  $('home-more').textContent = !noAmount ? '' : total ? `plus ${noAmount} without amount` : 'no amount yet';
}

// One line that opens another page
function linkRow(html, path) {
  const li = editRow(`<span>${html}</span><svg class="icon"><use href="#i-right"/></svg>`, () => navigateTo(path));
  li.firstElementChild.classList.add('link-row');
  return li;
}

// The next 14 days, with the days something is due in colour. The rows below name the bills.
function renderStrip(days, soon) {
  const strip = $('home-strip');
  strip.classList.toggle('hidden', soon.length === 0);
  strip.setAttribute('aria-label', `Due in the next ${days.length} days: ${soon.map(({ card, dueDate }) => `${card.name} on ${shortDate(dueDate)}`).join(', ')}`);
  strip.replaceChildren(...days.map(({ key, urgent, bills }) => {
    const cell = document.createElement('b');
    cell.textContent = Number(key.slice(8));
    cell.classList.toggle('due', bills.length > 0);
    cell.classList.toggle('urgent', bills.length > 0 && urgent);
    return cell;
  }));
}

function renderHomeLog() {
  const byId = new Map(logSeries);
  // The buttons chosen for the widget, or everything if none were chosen.
  const chosen = [...new Set(quickButtons || [])].filter((id) => byId.has(id));
  const ids = chosen.length ? chosen : [...byId.keys()];
  $('home-log-empty').classList.toggle('hidden', ids.length > 0);
  $('home-log').replaceChildren(...ids.map((id) => {
    const s = byId.get(id);
    const total = todayTotal(id);
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = `log-btn c-${colorOf(id)}`;
    btn.classList.toggle('logged', total > 0);
    btn.style.setProperty('--done', `${!total ? 0 : s.goal ? Math.min(100, (total / s.goal) * 100) : 100}%`);
    btn.innerHTML = '<span class="log-emoji"></span><span class="log-text"><span class="log-name"></span><span class="log-total"></span></span>';
    btn.querySelector('.log-emoji').textContent = s.emoji;
    btn.querySelector('.log-name').textContent = s.name;
    btn.querySelector('.log-total').textContent = total > 0
      ? s.goal ? `${formatNumber(total)} of ${describeAmount(s.goal, s.unit)}` : `${s.unit ? describeAmount(total, s.unit) : formatNumber(total)} today`
      : s.askAmount || s.askTime ? '' : `+${describeAmount(s.amounts[0], s.unit)}`;
    btn.addEventListener('click', () => (s.askAmount || s.askTime ? askThenLog(id, s) : logToday(id, s.amounts[0])));
    return btn;
  }));
}

function askThenLog(id, s) {
  const dialog = $('ask-dialog');
  $('ask-form').reset();
  $('ask-title').textContent = `${s.emoji} ${s.name}`;
  $('ask-amount-label').textContent = s.unit ? `Amount in ${s.unit}` : 'How many';
  $('ask-amount-group').classList.toggle('hidden', !s.askAmount);
  $('ask-amount').required = Boolean(s.askAmount);
  $('ask-time-group').classList.toggle('hidden', !s.askTime);
  $('ask-time').value = new Date().toTimeString().slice(0, 5);
  dialog.returnValue = '';
  dialog.onclose = () => {
    if (dialog.returnValue !== 'log') return;
    const amount = s.askAmount ? parseFloat($('ask-amount').value) : s.amounts[0];
    if (amount > 0) logToday(id, amount, s.askTime ? $('ask-time').value : undefined);
  };
  dialog.showModal();
}

// --- People ---
$('deal-type-btn').addEventListener('click', () => setDealType($('deal-type-btn').dataset.type === 'given' ? 'taken' : 'given'));

function setDealType(type) {
  const btn = $('deal-type-btn');
  btn.dataset.type = type;
  btn.textContent = type === 'given' ? '+' : '−';
  btn.classList.toggle('given', type === 'given');
  btn.classList.toggle('taken', type === 'taken');
  btn.title = type === 'given' ? 'Given (+)' : 'Taken (−)';
}

$('add-deal-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  if (!currentUser) return;
  const personId = $('person-select').value;
  const type = $('deal-type-btn').dataset.type;
  const amount = parseFloat($('deal-amount').value);
  const remarks = $('deal-remarks').value;
  if (!personId || isNaN(amount)) return;
  $('add-deal-form').reset();
  $('deal-dialog').close();
  setDealType('given');
  await push(userRef('transactions/personalDeals'), {
    personId, type, amount, remarks, dateAdded: new Date().toISOString(), isPaid: false
  });
});

const personName = (id) => (people[id] || { name: 'Unknown Person' }).name;
const signedINR = (amount) => `${amount < 0 ? '−' : '+'}${shortINR(Math.abs(amount))}`;
const amountClass = (amount) => (amount < 0 ? 'taken-amount' : amount > 0 ? 'given-amount' : '');
const paidBackTitle = (name, deal) => (deal.type === 'given' ? `${name} paid you back` : `Paid back ${name}`);
const openPeople = new Set(); // whose deals are shown

function renderDeals() {
  const groups = groupDeals(deals);
  $('deals-list').replaceChildren(...groups.map(personRow));
  const total = netOf(groups.flatMap(({ open }) => open.map(([, deal]) => deal)));
  $('deals-total-amount').textContent = shortINR(Math.abs(total));
  $('deals-total-label').textContent = total < 0 ? 'you owe, net' : 'owed to you, net';
  $('deals-empty-state').classList.toggle('hidden', groups.length > 0);
  renderPending();
}

// One line for a person with the net amount, which opens to the single deals.
function personRow(group) {
  const { personId, open, net } = group;
  const name = personName(personId);
  const single = open.length === 1;
  const li = document.createElement('li');
  li.innerHTML = `
    <details class="person">
      <summary>
        <span class="item-main">
          <span class="person-name">${escapeHtml(name)}</span>
          <span class="item-subtext">${single ? escapeHtml(open[0][1].remarks || 'No remarks') : `${open.length} deals`}</span>
        </span>
        <span class="item-amount ${amountClass(net)}">${net ? signedINR(net) : shortINR(0)}</span>
        <svg class="icon"><use href="#i-down"/></svg>
      </summary>
      <ul class="person-deals"></ul>
      <div class="button-row">
        <button type="button" class="btn primary-btn settle">${single ? 'Settle' : 'Settle all'}</button>
        ${net ? '<button type="button" class="btn quiet-btn part">Paid back some</button>' : ''}
      </div>
    </details>
  `;
  const details = li.querySelector('details');
  details.open = openPeople.has(personId);
  details.addEventListener('toggle', () => (details.open ? openPeople.add(personId) : openPeople.delete(personId)));
  li.querySelector('.person-deals').append(...open.map(([id, deal]) => dealRow(id, deal, name, open.some(([, other]) => other.type !== deal.type))));
  li.querySelector('.settle').addEventListener('click', () => settleDeals(group, Math.abs(net)));
  li.querySelector('.part')?.addEventListener('click', () => askPayment(group));
  return li;
}

// Tapping a deal opens it to edit, settle or delete. A sign only where a person has both kinds.
function dealRow(id, deal, name, mixed) {
  const amount = deal.type === 'given' ? deal.amount : -deal.amount;
  const original = originalAmount(deals, id);
  const left = original !== deal.amount ? `<span class="item-subtext">left of ${shortINR(original)}</span>` : '';
  const li = document.createElement('li');
  li.innerHTML = `
    <button type="button" class="deal-btn" title="Edit or settle">
      <span class="item-main">${escapeHtml(deal.remarks || 'No remarks')}${left}</span>
      <span class="deal-date">${dealDate(deal)}</span>
      <span class="deal-amount ${mixed ? amountClass(amount) : ''}">${mixed ? signedINR(amount) : shortINR(deal.amount)}</span>
    </button>
  `;
  li.querySelector('.deal-btn').addEventListener('click', () => editTransaction('personalDeals', id, `Deal with ${name}`));
  return li;
}

function dealDate({ dateAdded }) {
  const date = new Date(dateAdded);
  if (isNaN(date)) return '';
  const year = date.getFullYear() === new Date().getFullYear() ? {} : { year: 'numeric' };
  return date.toLocaleDateString('en-GB', { day: 'numeric', month: 'short', ...year });
}

// Settles a person's deals as far as the amount goes, in one step with one Undo.
async function settleDeals({ personId, open, net }, amount) {
  const { settled, part } = amount === Math.abs(net)
    ? { settled: open.map(([id]) => id), part: null }
    : splitPayment(open, amount) || {};
  if (!settled) return showToast('That is more than what is left.');
  const name = personName(personId);
  const now = new Date();
  const changes = {};
  const paid = [...settled];
  for (const id of settled) Object.assign(changes, paidChanges('personalDeals', id, deals[id], paidBackTitle(name, deals[id]), now));
  if (part) {
    const { type, remarks = '', dateAdded } = deals[part.id];
    const id = push(userRef('transactions/personalDeals')).key;
    const title = type === 'given' ? `${name} paid back some` : `Paid ${name} back some`;
    paid.push(id);
    Object.assign(changes,
      paidChanges('personalDeals', id, { personId, type, amount: part.paid, remarks, dateAdded, partOf: part.id }, title, now, true),
      { [`transactions/personalDeals/${part.id}/amount`]: part.left });
  }
  await update(userRef(''), changes);
  const message = amount === Math.abs(net) ? `All settled with ${name}`
    : net > 0 ? `${name} paid back ${shortINR(amount)}` : `Paid ${name} back ${shortINR(amount)}`;
  showToast(`${message}. Added to calendar`, () =>
    update(userRef(''), Object.assign({}, ...paid.map((id) => unpaidChanges(`personalDeals/${id}`, dayKey(now))))));
}

function askPayment({ personId, net }) {
  const name = personName(personId);
  const dialog = $('payment-dialog');
  $('payment-form').reset();
  $('payment-title').textContent = net > 0 ? `${name} paid back some` : `You paid ${name} back some`;
  $('payment-amount').max = Math.abs(net);
  dialog.returnValue = '';
  dialog.onclose = () => {
    if (dialog.returnValue !== 'save') return;
    // The deals as they are now: they may have changed while the form was open.
    const group = groupDeals(deals).find((g) => g.personId === personId);
    if (group) settleDeals(group, paise($('payment-amount').value) / 100);
  };
  $('payment-hint').textContent = `${shortINR(Math.abs(net))} is left. The oldest deal is paid first.`;
  dialog.showModal();
}

function loadTransactions() {
  unsubscribe.push(
    onValue(userRef('transactions/creditCards'), (snapshot) => {
      bills = snapshot.val() || {};
      billsLoaded = true;
      saveMoney();
      renderCards();
      arrived('bills');
      notifyNative();
    }),
    onValue(userRef('transactions/personalDeals'), (snapshot) => {
      deals = snapshot.val() || {};
      saveMoney();
      renderDeals();
      arrived('deals');
    })
  );
}

// --- Paid: the transaction and its calendar log change together ---
function paidButton(label) {
  return `<button type="button" class="paid-btn" aria-label="${escapeHtml(label)}" title="Mark as paid"><svg class="icon"><use href="#i-check"/></svg></button>`;
}

async function markPaid(kind, id, txn, title, isNew = false) {
  const now = new Date();
  await update(userRef(''), paidChanges(kind, id, txn, title, now, isNew));
  showToast(`${title}. Added to calendar`, () => markUnpaid(`${kind}/${id}`, dayKey(now)));
}

function paidChanges(kind, id, txn, title, now, isNew = false) {
  const txnPath = `transactions/${kind}/${id}`;
  return {
    ...(isNew
      ? { [txnPath]: { ...txn, isPaid: true, datePaid: now.toISOString() } }
      : { [`${txnPath}/isPaid`]: true, [`${txnPath}/datePaid`]: now.toISOString() }),
    [`logs/entries/${dayKey(now)}/paid-${id}`]: { payment: `${kind}/${id}`, title, amount: txn.amount, at: now.toISOString() }
  };
}

// A bill can be paid before its amount is known; the amount is then 0.
function markExpectedPaid({ cardId, billDate, dueDate }, title, amount) {
  const now = new Date().toISOString();
  const id = push(userRef('transactions/creditCards')).key;
  return markPaid('creditCards', id, { cardId, amount, billDate, dueDate, dateAdded: now }, title, true);
}

const markUnpaid = (payment, day) => update(userRef(''), unpaidChanges(payment, day));

function unpaidChanges(payment, day) {
  const [kind, id] = payment.split('/');
  const part = kind === 'personalDeals' && openPartOf(id);
  let undone = { [`transactions/${payment}/isPaid`]: false, [`transactions/${payment}/datePaid`]: null };
  // Without an amount there was no bill before it was paid, so remove it again.
  if (kind === 'creditCards' && bills[id]?.amount === 0) undone = { [`transactions/${payment}`]: null };
  // A part payment goes back into the deal it came from.
  if (part) {
    undone = {
      [`transactions/${payment}`]: null,
      [`transactions/${kind}/${part}/amount`]: addMoney(deals[part].amount, deals[id].amount)
    };
  }
  return { ...undone, [`logs/entries/${day}/paid-${id}`]: null };
}

// The open deal that a part payment belongs to, if it is still open.
function openPartOf(id) {
  const parent = deals[id]?.partOf;
  return parent && deals[parent] && !deals[parent].isPaid ? parent : null;
}

// --- Edit or delete a bill or deal ---
// paidDay is the calendar day it was logged on, for one that is already paid.
function editTransaction(kind, id, title, paidDay) {
  const isBill = kind === 'creditCards';
  const txn = (isBill ? bills : deals)[id];
  if (!navigator.onLine) return showToast('Go online to change a payment.');
  if (!txn) return showToast('Still loading. Try again in a moment.');

  const txnPath = `transactions/${kind}/${id}`;
  const entryPath = paidDay && `logs/entries/${paidDay}/paid-${id}`;
  const askDue = isBill && !paidDay;
  const due = askDue ? billDates(txn, creditCards[txn.cardId] || { dueDay: 31 }).dueDate : '';
  $('edit-title').textContent = title;
  $('edit-amount').value = txn.amount || '';
  $('edit-due-group').classList.toggle('hidden', !askDue);
  $('edit-due').required = askDue;
  $('edit-due').value = due;
  $('edit-unpaid').classList.toggle('hidden', !paidDay);
  $('edit-paid').classList.toggle('hidden', isBill || Boolean(paidDay)); // bills have a tick in their row
  $('edit-delete').textContent = isBill ? 'Delete bill' : 'Delete deal';
  // A part payment is taken back with "Mark as not paid", so nothing owed gets lost.
  const parent = isBill ? null : openPartOf(id);
  $('edit-delete').classList.toggle('hidden', Boolean(parent));
  const hasParts = !isBill && !paidDay && originalAmount(deals, id) !== txn.amount;
  $('edit-amount-label').textContent = hasParts ? 'Amount left (₹)' : 'Amount (₹)';
  if (parent) $('edit-amount').max = addMoney(txn.amount, deals[parent].amount, -0.01);
  else $('edit-amount').removeAttribute('max');

  const dialog = $('edit-dialog');
  dialog.returnValue = '';
  dialog.onclose = () => {
    if (dialog.returnValue === 'unpaid') {
      markUnpaid(`${kind}/${id}`, paidDay);
      showToast(`${title} is not paid`);
    } else if (dialog.returnValue === 'paid') {
      markPaid(kind, id, txn, paidBackTitle(personName(txn.personId), txn));
    } else if (dialog.returnValue === 'delete') {
      const entry = paidDay && {
        payment: `${kind}/${id}`, title, amount: txn.amount, at: txn.datePaid || new Date(`${paidDay}T12:00:00`).toISOString()
      };
      update(userRef(''), { [txnPath]: null, ...(entry && { [entryPath]: null }) });
      showToast(`${title} deleted`, () => update(userRef(''), { [txnPath]: txn, ...(entry && { [entryPath]: entry }) }));
    } else if (dialog.returnValue === 'save') {
      const amount = parseFloat($('edit-amount').value);
      const changes = { [`${txnPath}/amount`]: amount };
      if (paidDay) changes[`${entryPath}/amount`] = amount;
      if (parent) changes[`transactions/${kind}/${parent}/amount`] = addMoney(deals[parent].amount, txn.amount, -amount);
      if (askDue && $('edit-due').value !== due) changes[`${txnPath}/dueDate`] = $('edit-due').value;
      update(userRef(''), changes);
      showToast(`${title} saved`);
    }
  };
  dialog.showModal();
}

// From the calendar
function editPayment(entry, day) {
  const [kind, id] = entry.payment.split('/');
  editTransaction(kind, id, entry.title, day);
}

// Due dates and expected bills depend on today, so refresh them when the app comes back.
document.addEventListener('visibilitychange', () => {
  if (document.hidden || !currentUser) return;
  renderCards();
  renderHomeLog();
  // An app may have been installed or removed meanwhile.
  renderApps();
  installedApps = null;
});

// --- Updates of the Android app (the website updates itself) ---
if (typeof native?.updateStatus === 'function') {
  const row = $('menu-update');
  const draw = () => { row.querySelector('small').textContent = native.updateStatus(); };
  row.classList.remove('hidden');
  row.firstElementChild.addEventListener('click', () => { native.tapUpdate(); draw(); });
  window.addEventListener('app-update', draw);
  draw();
}

// --- Offline ---
// Lock the finance data rather than accept a bill that would be lost, or one based
// on an old copy. Calendar logging still works.
function updateOnlineState() {
  const offline = !navigator.onLine;
  document.querySelectorAll('.offline-note').forEach(el => el.classList.toggle('hidden', !offline));
  document.querySelectorAll('.needs-online').forEach(el => { el.inert = offline || awaited.size > 0; });
  document.body.classList.toggle('updating', !offline);
}
window.addEventListener('online', updateOnlineState);
window.addEventListener('offline', updateOnlineState);
updateOnlineState();

if ('serviceWorker' in navigator) {
  navigator.serviceWorker.register('/sw.js').catch(error => console.warn('Offline mode unavailable', error));
}

// Last, because it needs everything above.
const lastUser = localStorage.getItem(LAST_USER);
if (lastUser) startSession({ uid: lastUser });

// --- Utilities ---
function shortDate(key) {
  return new Date(`${key}T00:00:00`).toLocaleDateString('en-GB', { day: 'numeric', month: 'short' });
}

function ordinal(day) {
  const n = Number(day);
  const suffix = n > 10 && n < 14 ? 'th' : ['th', 'st', 'nd', 'rd'][n % 10] || 'th';
  return `${n}${suffix}`;
}

function formatINR(amount) {
  return new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(amount);
}

// Without ".00", for titles and other tight places
function shortINR(amount) {
  return formatINR(amount).replace(/\.00$/, '');
}

function escapeHtml(unsafe) {
  if (!unsafe) return '';
  return unsafe
    .toString()
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#039;");
}
