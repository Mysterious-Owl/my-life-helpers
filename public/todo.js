import { ref, push, set, onValue } from "https://www.gstatic.com/firebasejs/13.5.1/firebase-database.js";
import { readCache, writeCache, clearCache, enqueue, dequeue, queuedWrites } from "/log-store.js";
import { showToast } from "/logs.js";
import { dayKey, daysBetween } from "/bills.js";
import { splitTasks, listNames, listOf, tasksIn, MAIN } from "/tasks.js";

// The to-do lists: tasks at users/{uid}/tasks/{id} and lists at users/{uid}/taskLists/{id}.
// Saved like the logs: every change goes to a queue on the device first and is shown at once,
// so it also works offline.

const $ = (id) => document.getElementById(id);
const CURRENT_LIST = 'todo-list'; // the list opened last on this device

let db = null;
let uid = null;
let editing = null; // id of the task open in the form, null for a new one
let editingList = null; // the same for a list
let current = MAIN;
let listener = null;

const today = () => dayKey(new Date());

export function onTasksChange(callback) {
  listener = callback;
}

// Everything under one path, as { id: value }: what the server last said plus the queued changes.
function collection(path) {
  const storeKey = (user) => `${user}:${path}`; // keeps this queue apart from the others
  let server = {};
  let stop = null;
  function combine() {
    self.all = { ...server };
    for (const [id, value] of queuedWrites(storeKey(uid))) {
      if (value) self.all[id] = value;
      else delete self.all[id];
    }
  }
  const self = {
    all: {},
    refresh() {
      combine();
      changed();
    },
    // Sent again on the next start if the app is closed before the server answers.
    async send(user, id, value) {
      try {
        await set(ref(db, `users/${user}/${path}/${id}`), value);
        dequeue(storeKey(user), id, value);
        if (user === uid) self.refresh();
      } catch (error) {
        if (user === uid) showToast(`Could not sync, will retry next time: ${error.message}`);
      }
    },
    // changes: { id: value, or null to delete it }
    save(changes) {
      try {
        for (const [id, value] of Object.entries(changes)) enqueue(storeKey(uid), id, value);
      } catch (error) {
        showToast(`Could not save on this device: ${error.message}`);
        return false;
      }
      for (const [id, value] of Object.entries(changes)) self.send(uid, id, value);
      self.refresh();
      return true;
    },
    newId: () => push(ref(db, `users/${uid}/${path}`)).key,
    // The copy on this device, before the server answers.
    load() {
      server = readCache(storeKey(uid), 'all') || {};
      combine();
    },
    start() {
      const user = uid;
      queuedWrites(storeKey(user)).forEach(([id, value]) => self.send(user, id, value));
      stop = onValue(ref(db, `users/${user}/${path}`), (snapshot) => {
        server = snapshot.val() || {};
        writeCache(storeKey(user), 'all', server);
        self.refresh();
      }, (error) => showToast(`Could not load the to-do list: ${error.message}`));
    },
    stop() {
      stop?.();
      stop = null;
      if (uid) clearCache(storeKey(uid));
      server = {};
      self.all = {};
    },
  };
  return self;
}

const tasks = collection('tasks');
const lists = collection('taskLists');
const save = (changes) => tasks.save(changes);

function changed() {
  render();
  // The widget shows it at once.
  window.LifeHelpers?.taskLists?.(uid, JSON.stringify(lists.all));
  window.LifeHelpers?.tasks?.(uid, JSON.stringify(tasks.all));
}

function setDone(id, done) {
  const task = tasks.all[id];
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
    star.addEventListener('click', () => save({ [id]: { ...tasks.all[id], star: !task.star } }));
    li.append(star);
  }
  return li;
}

// The list on screen: the main one if the chosen one was deleted.
const shownList = () => (lists.all[current]?.name ? current : MAIN);

function showList(id) {
  current = id;
  localStorage.setItem(CURRENT_LIST, id);
  render();
}

function render() {
  const shown = shownList();
  const names = listNames(lists.all);
  $('task-list-name').textContent = names.find(([id]) => id === shown)[1];
  $('task-lists').replaceChildren(...names.map(([id, name]) => {
    const count = splitTasks(tasksIn(id, tasks.all, lists.all)).open.length;
    const tab = el('button', { type: 'button', className: 'list-tab' }, el('span', { textContent: name }));
    if (count) tab.append(el('small', { textContent: count }));
    if (id === shown) tab.setAttribute('aria-current', 'true');
    tab.addEventListener('click', () => showList(id));
    return tab;
  }), $('list-add'));

  const { open, done } = splitTasks(tasksIn(shown, tasks.all, lists.all));
  $('task-list').replaceChildren(...open.map(row));
  $('task-empty').classList.toggle('hidden', open.length > 0);
  $('task-done').classList.toggle('hidden', done.length === 0);
  $('task-done-title').textContent = `Completed (${done.length})`;
  $('task-done-list').replaceChildren(...done.map(row));
  listener?.(splitTasks(tasks.all).open);
}

// --- Lists ---
export function openList(id) {
  editingList = id;
  $('list-dialog-title').textContent = id ? 'Edit list' : 'New list';
  $('list-name').value = id ? listNames(lists.all).find(([other]) => other === id)[1] : '';
  $('list-delete').classList.toggle('hidden', !id || id === MAIN);
  if (!$('list-dialog').open) $('list-dialog').showModal();
  $('list-name').focus();
}
$('list-edit').addEventListener('click', () => openList(shownList()));

$('list-form').addEventListener('submit', (e) => {
  e.preventDefault();
  const name = $('list-name').value.trim();
  if (!uid || !name) return $('list-name').focus();
  const id = editingList || lists.newId();
  if (!lists.save({ [id]: { at: new Date().toISOString(), ...lists.all[id], name } })) return;
  $('list-dialog').close();
  showList(id);
});

$('list-delete').addEventListener('click', () => {
  const id = editingList;
  const list = lists.all[id];
  if (!list) return;
  const inside = tasksIn(id, tasks.all, lists.all);
  const count = Object.keys(inside).length;
  if (count && !confirm(`Delete ${list.name} and the ${count} ${count === 1 ? 'to-do' : 'to-dos'} in it?`)) return;
  $('list-dialog').close();
  // The to-dos first, so they do not show on the main list in between.
  if (!save(Object.fromEntries(Object.keys(inside).map((task) => [task, null]))) || !lists.save({ [id]: null })) return;
  showToast(`${list.name} deleted`, () => {
    lists.save({ [id]: list });
    save(inside);
    showList(id);
  });
});

// Dates are shown as "Today", so draw them again when the app comes back on another day.
document.addEventListener('visibilitychange', () => { if (!document.hidden && uid) render(); });

export function openTask(id) {
  const task = tasks.all[id];
  editing = task ? id : null;
  $('task-dialog-title').textContent = task ? 'Edit to-do' : 'New to-do';
  $('task-title').value = task?.title || '';
  $('task-notes').value = task?.notes || '';
  $('task-date').value = task?.date || '';
  $('task-star').checked = Boolean(task?.star);
  const names = listNames(lists.all);
  $('task-list-select').replaceChildren(...names.map(([list, name]) => new Option(name, list)));
  $('task-list-select').value = task ? listOf(task, lists.all) : shownList();
  $('task-list-group').classList.toggle('hidden', names.length === 1);
  $('task-delete').classList.toggle('hidden', !task);
  if (!$('task-dialog').open) $('task-dialog').showModal();
  // Only a new one opens the keyboard.
  $(task ? 'task-dialog-title' : 'task-title').focus();
}

$('task-form').addEventListener('submit', (e) => {
  e.preventDefault();
  const title = $('task-title').value.trim();
  if (!uid || !title) return $('task-title').focus();
  const id = editing || tasks.newId();
  const saved = save({
    [id]: {
      at: new Date().toISOString(), ...tasks.all[id],
      title, notes: $('task-notes').value.trim() || null, date: $('task-date').value || null, star: $('task-star').checked,
      list: $('task-list-select').value === MAIN ? null : $('task-list-select').value,
    }
  });
  if (saved) $('task-dialog').close();
});

$('task-delete').addEventListener('click', () => {
  const id = editing;
  const task = tasks.all[id];
  $('task-dialog').close();
  if (task && save({ [id]: null })) showToast(`${task.title} deleted`, () => save({ [id]: task }));
});

$('task-clear').addEventListener('click', () => {
  const done = splitTasks(tasksIn(shownList(), tasks.all, lists.all)).done;
  const none = Object.fromEntries(done.map(([id]) => [id, null]));
  if (save(none)) showToast(`${done.length} completed deleted`, () => save(Object.fromEntries(done)));
});

export function startTasks(database, userId) {
  stopTasks();
  db = database;
  uid = userId;
  current = localStorage.getItem(CURRENT_LIST) || MAIN;
  // From the widget: /tasks?list={id}
  const params = new URLSearchParams(window.location.search);
  if (params.has('list')) {
    current = params.get('list');
    localStorage.setItem(CURRENT_LIST, current);
    window.history.replaceState({}, '', window.location.pathname);
  }
  // Both before the first drawing, or the to-dos of other lists would show on the main one.
  lists.load();
  tasks.load();
  changed();
  lists.start();
  tasks.start();
}

export function stopTasks() {
  lists.stop();
  tasks.stop();
  if (uid) localStorage.removeItem(CURRENT_LIST);
  uid = null;
}
