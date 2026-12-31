import { ref, push, set, onValue } from "https://www.gstatic.com/firebasejs/13.5.1/firebase-database.js";
import { readCache, writeCache, clearCache, enqueue, dequeue, queuedWrites } from "/log-store.js";
import { showToast } from "/logs.js";
import { dayKey, daysBetween } from "/bills.js";
import { splitTasks } from "/tasks.js";

// The to-do list, at users/{uid}/tasks/{id}. Saved like the logs: every change goes to a queue
// on the device first and is shown at once, so it also works offline.

const $ = (id) => document.getElementById(id);
const storeKey = (user) => `${user}:tasks`; // keeps this queue apart from the one of the logs

let db = null;
let uid = null;
let server = {};
let tasks = {};
let editing = null; // id of the task open in the form, null for a new one
let stop = null;
let listener = null;

const today = () => dayKey(new Date());

export function onTasksChange(callback) {
  listener = callback;
}

function refresh() {
  tasks = { ...server };
  for (const [id, value] of queuedWrites(storeKey(uid))) {
    if (value) tasks[id] = value;
    else delete tasks[id];
  }
  render();
  window.LifeHelpers?.tasks?.(uid, JSON.stringify(tasks)); // the widget shows it at once
}

// Sent again on the next start if the app is closed before the server answers.
async function send(user, id, value) {
  try {
    await set(ref(db, `users/${user}/tasks/${id}`), value);
    dequeue(storeKey(user), id, value);
    if (user === uid) refresh();
  } catch (error) {
    if (user === uid) showToast(`Could not sync, will retry next time: ${error.message}`);
  }
}

// changes: { id: task, or null to delete it }
function save(changes) {
  try {
    for (const [id, value] of Object.entries(changes)) enqueue(storeKey(uid), id, value);
  } catch (error) {
    showToast(`Could not save on this device: ${error.message}`);
    return false;
  }
  for (const [id, value] of Object.entries(changes)) send(uid, id, value);
  refresh();
  return true;
}

function setDone(id, done) {
  const task = tasks[id];
  if (!task) return;
  const { doneAt, ...rest } = task;
  if (save({ [id]: done ? { ...rest, done, doneAt: new Date().toISOString() } : { ...rest, done } })) {
    showToast(done ? `${task.title} done` : `${task.title} is on the list again`, () => save({ [id]: task }));
  }
}

// --- Screen ---
function el(tag, props = {}, ...children) {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

function icon(name) {
  const svg = el('span');
  svg.innerHTML = `<svg class="icon"><use href="#i-${name}"/></svg>`;
  return svg.firstChild;
}

function dateLabel(date) {
  const days = daysBetween(today(), date);
  if (days === 0) return 'Today';
  if (days === 1) return 'Tomorrow';
  if (days === -1) return 'Yesterday';
  return new Date(`${date}T00:00:00`).toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short' }).replace(',', '');
}

function row([id, task]) {
  const tick = el('button', { type: 'button', className: 'paid-btn', title: task.done ? 'Mark as not done' : 'Mark as done' }, icon('check'));
  tick.setAttribute('aria-label', `${tick.title}: ${task.title}`);
  tick.addEventListener('click', () => setDone(id, !task.done));

  const main = el('span', { className: 'item-main' }, el('span', { className: 'item-name', textContent: task.title }));
  if (task.notes) main.append(el('span', { className: 'item-subtext task-notes', textContent: task.notes }));
  if (task.date) {
    const late = !task.done && task.date <= today();
    main.append(el('span', { className: `task-date ${late ? 'urgent-text' : 'item-subtext'}`, textContent: dateLabel(task.date) }));
  }
  const open = el('button', { type: 'button', className: 'deal-btn', title: 'Edit' }, main);
  open.addEventListener('click', () => openTask(id));
  const li = el('li', { className: task.done ? 'task done' : 'task' }, tick, open);

  if (!task.done) {
    const star = el('button', { type: 'button', className: 'icon-btn star' }, icon('star'));
    star.setAttribute('aria-label', `Star ${task.title}`);
    star.setAttribute('aria-pressed', Boolean(task.star));
    star.addEventListener('click', () => save({ [id]: { ...tasks[id], star: !task.star } }));
    li.append(star);
  }
  return li;
}

function render() {
  const { open, done } = splitTasks(tasks);
  $('task-list').replaceChildren(...open.map(row));
  $('task-empty').classList.toggle('hidden', open.length > 0);
  $('task-done').classList.toggle('hidden', done.length === 0);
  $('task-done-title').textContent = `Completed (${done.length})`;
  $('task-done-list').replaceChildren(...done.map(row));
  listener?.(open);
}

// Dates are shown as "Today", so draw them again when the app comes back on another day.
document.addEventListener('visibilitychange', () => { if (!document.hidden && uid) render(); });

export function openTask(id) {
  const task = tasks[id];
  editing = task ? id : null;
  $('task-dialog-title').textContent = task ? 'Edit to-do' : 'New to-do';
  $('task-title').value = task?.title || '';
  $('task-notes').value = task?.notes || '';
  $('task-date').value = task?.date || '';
  $('task-star').checked = Boolean(task?.star);
  $('task-delete').classList.toggle('hidden', !task);
  if (!$('task-dialog').open) $('task-dialog').showModal();
  // Only a new one opens the keyboard.
  $(task ? 'task-dialog-title' : 'task-title').focus();
}

$('task-form').addEventListener('submit', (e) => {
  e.preventDefault();
  const title = $('task-title').value.trim();
  if (!uid || !title) return $('task-title').focus();
  const id = editing || push(ref(db, `users/${uid}/tasks`)).key;
  const saved = save({
    [id]: {
      at: new Date().toISOString(), ...tasks[id],
      title, notes: $('task-notes').value.trim() || null, date: $('task-date').value || null, star: $('task-star').checked,
    }
  });
  if (saved) $('task-dialog').close();
});

$('task-delete').addEventListener('click', () => {
  const id = editing;
  const task = tasks[id];
  $('task-dialog').close();
  if (task && save({ [id]: null })) showToast(`${task.title} deleted`, () => save({ [id]: task }));
});

$('task-clear').addEventListener('click', () => {
  const done = splitTasks(tasks).done;
  const none = Object.fromEntries(done.map(([id]) => [id, null]));
  if (save(none)) showToast(`${done.length} completed deleted`, () => save(Object.fromEntries(done)));
});

export function startTasks(database, userId) {
  stopTasks();
  db = database;
  uid = userId;
  server = readCache(storeKey(uid), 'all') || {};
  refresh();
  queuedWrites(storeKey(uid)).forEach(([id, value]) => send(uid, id, value));
  stop = onValue(ref(db, `users/${uid}/tasks`), (snapshot) => {
    server = snapshot.val() || {};
    writeCache(storeKey(userId), 'all', server);
    refresh();
  }, (error) => showToast(`Could not load the to-do list: ${error.message}`));
}

export function stopTasks() {
  stop?.();
  stop = null;
  if (uid) clearCache(storeKey(uid));
  uid = null;
  server = {};
  tasks = {};
}
