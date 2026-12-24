import { initializeApp } from "https://www.gstatic.com/firebasejs/10.12.0/firebase-app.js";
import { getAuth, signInWithEmailAndPassword, onAuthStateChanged, signOut } from "https://www.gstatic.com/firebasejs/10.12.0/firebase-auth.js";
import { getDatabase, ref, push, onValue, remove, update, set } from "https://www.gstatic.com/firebasejs/10.12.0/firebase-database.js";
import { startLogs, stopLogs, showToast, onSeriesChange, colorOf, todayTotal, describeAmount, logToday, showToday } from "/logs.js";
import { dayKey, addDays, daysBetween, billDates, newBillDates, missingBill } from "/bills.js";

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
const auth = getAuth(app);
const db = getDatabase(app);

const $ = (id) => document.getElementById(id);

// Present only inside the Android app, which needs the login for widgets and reminders.
const native = window.LifeHelpers;

// State
let currentUser = null;
let creditCards = {};
let people = {};
let reminders = { graceDays: 3, alarmTime: '18:00' };
let quickButtons = null; // null until chosen; the widget then shows the first eight series
let bills = {};
let deals = {};
let logSeries = [];
let billsLoaded = false;
let editingCardId = null;
let unsubscribe = [];

const userRef = (path) => ref(db, `users/${currentUser.uid}/${path}`);

// --- Routing ---
const SCREENS = { '/home': 'home', '/calendar': 'calendar', '/cards': 'cards', '/people': 'people', '/config': 'config' };

function navigateTo(path) {
  window.history.pushState({}, "", path);
  handleRoute();
}

function handleRoute() {
  const signedIn = Boolean(currentUser);
  let path = window.location.pathname;
  if (signedIn && !SCREENS[path]) {
    // /debt-tracker is the old address of the cards page.
    path = path === '/debt-tracker' ? '/cards' : '/home';
    window.history.replaceState({}, "", path);
  }

  $('login-screen').classList.toggle('hidden', signedIn);
  $('navbar').classList.toggle('hidden', !signedIn);
  for (const [route, name] of Object.entries(SCREENS)) {
    const active = signedIn && route === path;
    $(`${name}-screen`).classList.toggle('hidden', !active);
    $(`nav-${name}`).classList.toggle('active', active);
  }
  if (path === '/home') showToday();
}

// Intercept Nav clicks
document.querySelectorAll('.nav-link').forEach(link => {
  link.addEventListener('click', (e) => {
    e.preventDefault();
    navigateTo(link.getAttribute('href'));
    window.scrollTo(0, 0);
  });
});
window.addEventListener('popstate', handleRoute);

// --- Auth ---
onAuthStateChanged(auth, (user) => {
  unsubscribe.forEach((stop) => stop());
  unsubscribe = [];
  currentUser = user;
  if (user) {
    handleRoute();
    loadConfig();
    loadTransactions();
    startLogs(db, user.uid, markUnpaid);
    native?.signedIn(user.uid, user.refreshToken);
  } else {
    stopLogs();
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
function loadConfig() {
  unsubscribe.push(onValue(userRef('config'), (snapshot) => {
    const data = snapshot.val() || {};
    creditCards = data.creditCards || {};
    people = data.people || {};
    reminders = { graceDays: 3, alarmTime: '18:00', ...data.reminders };
    quickButtons = data.quickButtons || null;
    renderConfig();
    renderHomeLog();
    renderSelects();
    renderCards();
    renderDeals();
    notifyNative();
  }));
}

function resetCardForm() {
  editingCardId = null;
  $('config-cc-form').reset();
  $('config-cc-submit').textContent = 'Add card';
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
  const id = editingCardId;
  resetCardForm();
  showToast(`${data.name} saved`);
  if (id) await update(userRef(`config/creditCards/${id}`), data);
  else await push(userRef('config/creditCards'), data);
});

$('config-person-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  if (!currentUser) return;
  const name = $('config-person-name').value;
  $('config-person-form').reset();
  await push(userRef('config/people'), { name });
});

$('config-reminders-form').addEventListener('change', async () => {
  const graceDays = Number($('config-grace').value);
  const alarmTime = $('config-alarm').value;
  if (!$('config-reminders-form').reportValidity()) return;
  await set(userRef('config/reminders'), { graceDays, alarmTime });
  showToast('Reminders saved');
});

function configRow(html, actions) {
  const li = document.createElement('li');
  li.innerHTML = `<span>${html}</span><span class="row-actions"></span>`;
  actions.forEach(([label, className, onClick]) => {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = className;
    btn.textContent = label;
    btn.addEventListener('click', onClick);
    li.lastElementChild.append(btn);
  });
  return li;
}

function removeConfig(path) {
  if (confirm('Remove this configuration? Active transactions will lose their name reference.')) {
    remove(userRef(`config/${path}`));
  }
}

function renderConfig() {
  $('config-cc-list').replaceChildren(...Object.entries(creditCards).map(([id, card]) => configRow(
    `<strong>${escapeHtml(card.name)}</strong> (${escapeHtml(card.bank)})<br><span class="item-subtext">${
      card.billDay ? `Bill on ${ordinal(card.billDay)}, due on ${ordinal(card.dueDay)}` : `Due on ${ordinal(card.dueDay)}. No bill date yet`}</span>`,
    [
      ['Edit', 'text-btn', () => {
        editingCardId = id;
        $('config-cc-name').value = card.name;
        $('config-cc-bank').value = card.bank;
        $('config-cc-bill').value = card.billDay || '';
        $('config-cc-due').value = card.dueDay;
        $('config-cc-submit').textContent = 'Save card';
        $('config-cc-bill').focus();
      }],
      ['Remove', 'text-btn danger', () => {
        if (editingCardId === id) resetCardForm();
        removeConfig(`creditCards/${id}`);
      }]
    ]
  )));

  $('config-person-list').replaceChildren(...Object.entries(people).map(([id, person]) => configRow(
    escapeHtml(person.name),
    [['Remove', 'text-btn danger', () => removeConfig(`people/${id}`)]]
  )));

  $('config-grace').value = reminders.graceDays;
  $('config-alarm').value = reminders.alarmTime;
  renderQuickButtons();
}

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
      set(userRef('config/quickButtons'), values).then(() => showToast('Widget buttons saved'));
    });
    return select;
  }));
}

onSeriesChange((list) => {
  logSeries = list;
  renderQuickButtons();
  renderHomeLog();
  notifyNative();
});

if (native) {
  $('add-widgets').classList.remove('hidden');
  $('add-quick-widget').addEventListener('click', () => native.addWidget('quick'));
  $('add-single-widget').addEventListener('click', () => native.addWidget('single'));
} else {
  $('get-app-note').classList.remove('hidden');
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

// Statements that should have been added by now
function missingBills() {
  if (!billsLoaded) return [];
  const today = dayKey(new Date());
  return Object.entries(creditCards)
    .map(([id, card]) => ({ id, card, billDate: missingBill(id, card, Object.values(bills), today) }))
    .filter(({ billDate }) => billDate);
}

function billRow({ id, bill, card, dueDate }) {
  const today = dayKey(new Date());
  const daysLeft = daysBetween(today, dueDate);
  const graceEnd = addDays(dueDate, reminders.graceDays);
  let status = `Due ${shortDate(dueDate)}`;
  if (daysLeft === 0) status = 'Due today';
  if (daysLeft < 0) {
    const past = daysBetween(graceEnd, today);
    status = `Was due ${shortDate(dueDate)}. ` + (past > 0 ? `Grace ended ${shortDate(graceEnd)}`
      : past === 0 ? 'Last grace day is today' : `Grace until ${shortDate(graceEnd)}`);
  }
  const li = document.createElement('li');
  li.innerHTML = `
    ${paidButton(`Mark ${cardLabel(card)} bill paid`)}
    <div class="item-main">
      <div class="item-name">${escapeHtml(card.name)} <span class="item-subtext">${escapeHtml(card.bank)}</span></div>
      <div class="item-subtext ${daysLeft <= 7 ? 'urgent-text' : ''}">${status}</div>
    </div>
    <span class="item-amount">${formatINR(bill.amount)}</span>
  `;
  li.querySelector('.paid-btn').addEventListener('click', () => markPaid('creditCards', id, bill, `${cardLabel(card)} bill paid`));
  return li;
}

function missingRow({ id, card, billDate }) {
  return configRow(
    `<strong>${escapeHtml(card.name)}</strong> <span class="item-subtext">${escapeHtml(card.bank)}</span><br><span class="item-subtext">Bill of ${shortDate(billDate)} not added</span>`,
    [
      ['Add', 'text-btn', () => {
        if (window.location.pathname !== '/cards') navigateTo('/cards');
        selectCard(id);
        $('cc-bill-amount').focus();
      }],
      ['No bill', 'text-btn', () => {
        update(userRef(`config/creditCards/${id}`), { skippedBill: billDate });
        showToast(`${cardLabel(card)}: no bill for ${shortDate(billDate)}`, () =>
          update(userRef(`config/creditCards/${id}`), { skippedBill: card.skippedBill || null }));
      }]
    ]
  );
}

function renderCards() {
  const unpaid = unpaidBills();
  $('cc-list').replaceChildren(...unpaid.map(billRow));
  $('cc-total-amount').textContent = formatINR(unpaid.reduce((sum, { bill }) => sum + bill.amount, 0));
  $('cc-empty-state').classList.toggle('hidden', unpaid.length > 0);

  const missing = missingBills();
  $('cc-missing').classList.toggle('hidden', missing.length === 0);
  $('cc-missing-list').replaceChildren(...missing.map(missingRow));

  const undated = Object.values(creditCards).filter((card) => !card.billDay).map((card) => card.name);
  $('cc-undated').classList.toggle('hidden', undated.length === 0);
  $('cc-undated').textContent = `Set a bill date in Settings to get reminders for ${undated.join(', ')}.`;
  renderPending();
}

// --- Home ---
const SOON_DAYS = 7;

function renderPending() {
  const today = dayKey(new Date());
  const unpaid = unpaidBills();
  const soon = unpaid.filter(({ dueDate }) => daysBetween(today, dueDate) <= SOON_DAYS);
  const missing = missingBills();
  const open = Object.values(deals).filter((deal) => !deal.isPaid);
  const rows = [...soon.map(billRow), ...missing.map(missingRow)];
  if (open.length) {
    const net = open.reduce((sum, deal) => sum + (deal.type === 'given' ? deal.amount : -deal.amount), 0);
    rows.push(configRow(
      `<strong>${open.length} open ${open.length === 1 ? 'deal' : 'deals'}</strong><br><span class="item-subtext">${net < 0 ? 'You owe' : 'You are owed'} ${formatINR(Math.abs(net))}, net</span>`,
      [['Open', 'text-btn', () => navigateTo('/people')]]
    ));
  }
  $('home-pending').replaceChildren(...rows);

  const later = unpaid.length - soon.length;
  const note = !billsLoaded ? 'Loading…'
    : later ? `${rows.length ? 'Also' : 'Nothing urgent.'} ${later} ${later === 1 ? 'bill is' : 'bills are'} due later.`
    : rows.length ? '' : 'Nothing pending.';
  $('home-pending-note').textContent = note;
  $('home-pending-note').classList.toggle('hidden', !note);

  const todo = soon.length + missing.length;
  $('home-title').textContent = !billsLoaded ? 'Home' : todo ? `${todo} pending` : 'All clear';
  $('home-date').textContent = new Date().toLocaleDateString('en-GB', { weekday: 'long', day: 'numeric', month: 'long' });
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
    btn.innerHTML = '<span class="log-emoji"></span><span class="log-name"></span><span class="log-total"></span>';
    btn.children[0].textContent = s.emoji;
    btn.children[1].textContent = s.name;
    btn.children[2].textContent = total > 0 ? `${describeAmount(total, s.unit)} today`
      : s.askAmount || s.askTime ? 'Tap to enter' : `Tap for ${describeAmount(s.amounts[0], s.unit)}`;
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

document.querySelectorAll('[data-go]').forEach((btn) => btn.addEventListener('click', () => {
  navigateTo(btn.dataset.go);
  $(btn.dataset.focus).scrollIntoView({ block: 'center' });
  $(btn.dataset.focus).focus();
}));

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
  setDealType('given');
  await push(userRef('transactions/personalDeals'), {
    personId, type, amount, remarks, dateAdded: new Date().toISOString(), isPaid: false
  });
});

function renderDeals() {
  const open = Object.entries(deals).filter(([, deal]) => !deal.isPaid);
  let total = 0;
  $('deals-list').replaceChildren(...open.map(([id, deal]) => {
    const person = people[deal.personId] || { name: 'Unknown Person' };
    const given = deal.type === 'given';
    total += given ? deal.amount : -deal.amount;
    const li = document.createElement('li');
    li.innerHTML = `
      ${paidButton(`Settle deal with ${person.name}`)}
      <div class="item-main">
        <div class="item-name">${escapeHtml(person.name)}</div>
        <div class="item-subtext">${escapeHtml(deal.remarks || 'No remarks')}</div>
      </div>
      <span class="item-amount ${given ? 'given-amount' : 'taken-amount'}">${given ? '+' : '-'}${formatINR(deal.amount)}</span>
    `;
    li.querySelector('.paid-btn').addEventListener('click', () =>
      markPaid('personalDeals', id, deal, given ? `${person.name} paid you back` : `Paid back ${person.name}`));
    return li;
  }));
  $('deals-total-amount').textContent = formatINR(Math.abs(total));
  $('deals-total-label').textContent = total < 0 ? 'You owe, net' : 'You are owed, net';
  $('deals-empty-state').classList.toggle('hidden', open.length > 0);
  renderPending();
}

function loadTransactions() {
  billsLoaded = false;
  unsubscribe.push(
    onValue(userRef('transactions/creditCards'), (snapshot) => {
      bills = snapshot.val() || {};
      billsLoaded = true;
      renderCards();
      notifyNative();
    }),
    onValue(userRef('transactions/personalDeals'), (snapshot) => {
      deals = snapshot.val() || {};
      renderDeals();
    })
  );
}

// --- Paid: the transaction and its calendar log change together ---
function paidButton(label) {
  return `<button type="button" class="paid-btn" aria-label="${escapeHtml(label)}" title="Mark as paid"><svg class="icon"><use href="#i-check"/></svg></button>`;
}

async function markPaid(kind, id, txn, title) {
  const now = new Date();
  const entryPath = `logs/entries/${dayKey(now)}/paid-${id}`;
  await update(userRef(''), {
    [`transactions/${kind}/${id}/isPaid`]: true,
    [`transactions/${kind}/${id}/datePaid`]: now.toISOString(),
    [entryPath]: { payment: `${kind}/${id}`, title, amount: txn.amount, at: now.toISOString() }
  });
  showToast(`${title}. Added to calendar`, () => markUnpaid(`${kind}/${id}`, dayKey(now)));
}

function markUnpaid(payment, day) {
  return update(userRef(''), {
    [`transactions/${payment}/isPaid`]: false,
    [`transactions/${payment}/datePaid`]: null,
    [`logs/entries/${day}/paid-${payment.split('/')[1]}`]: null
  });
}

// Due dates and missing bills depend on today, so refresh them when the app comes back.
document.addEventListener('visibilitychange', () => {
  if (document.hidden || !currentUser) return;
  renderCards();
  renderHomeLog();
});

// --- Offline ---
// Finance data is not stored on the device, so lock it rather than show an
// empty list or accept a bill that would be lost. Calendar logging still works.
function updateOnlineState() {
  const offline = !navigator.onLine;
  document.querySelectorAll('.offline-note').forEach(el => el.classList.toggle('hidden', !offline));
  document.querySelectorAll('.needs-online').forEach(el => { el.inert = offline; });
}
window.addEventListener('online', updateOnlineState);
window.addEventListener('offline', updateOnlineState);
updateOnlineState();

if ('serviceWorker' in navigator) {
  navigator.serviceWorker.register('/sw.js').catch(error => console.warn('Offline mode unavailable', error));
}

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
