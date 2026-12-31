import { push, remove, set } from "https://www.gstatic.com/firebasejs/13.5.1/firebase-database.js";
import { $, el, showToast } from "/ui.js";

// My apps in Settings, and the bank apps of cards.
// An app: { name, package } for one on the phone, { name, url } for a website.

// Present only inside the Android app (see Bridge in MainActivity.kt).
export const native = window.LifeHelpers;
// Versions before 2.3 cannot open other apps.
export const canOpenApps = typeof native?.openApp === 'function';

let userRef = null; // from app.js: a place in the database of the signed-in user, null if there is none
let onNames = null;
let myApps = {};

// Names come with the list of installed apps, which is slow to read, so they are kept.
const APP_NAMES = 'app-names';
let appNames = JSON.parse(localStorage.getItem(APP_NAMES)) || {};
let namesRequested = false;
let installedApps = null;
const icons = new Map();

// namesArrived is called once the names of bank apps are known.
export function setupApps(refOf, namesArrived) {
  userRef = refOf;
  onNames = namesArrived;
}

// A data URL, or '' if the app is not on this phone
function appIcon(pkg) {
  if (!icons.get(pkg)) icons.set(pkg, native.appIcon(pkg));
  return icons.get(pkg);
}

export function appName(pkg) {
  if (!appNames[pkg] && !namesRequested) {
    namesRequested = true;
    setTimeout(() => {
      loadInstalledApps();
      onNames();
    });
  }
  return appNames[pkg] || 'Bank app';
}

export function openApp(pkg, name) {
  if (!native.openApp(pkg)) showToast(`${name} is not on this phone`);
}

// Tapping a row opens the app or website.
function appRow([id, app]) {
  const opens = app.url || canOpenApps;
  const src = app.url || !canOpenApps ? '' : appIcon(app.package);
  const image = src ? el('img', { className: 'app-icon', src, alt: '' })
    : el('span', { className: 'app-icon', ariaHidden: 'true', textContent: [...app.name][0].toUpperCase() });
  const note = app.url ? app.url.replace(/^https?:\/\/([^/]+).*/, '$1')
    : !opens ? `Opens only from the Android app${native ? ', version 2.3 or later' : ''}`
      : src ? '' : 'Not on this phone';
  const text = el('span', { className: 'item-main' }, el('span', { className: 'item-name', textContent: app.name }));
  if (note) text.append(el('span', { className: 'item-subtext', textContent: note }));

  const open = app.url
    ? el('a', { className: 'menu-row app-row', href: app.url, target: '_blank', rel: 'noopener' }, image, text)
    : el('button', { className: 'menu-row app-row', type: 'button', disabled: !opens }, image, text);
  if (!app.url) open.addEventListener('click', () => openApp(app.package, app.name));

  const removeBtn = el('button', { type: 'button', className: 'text-btn danger', textContent: 'Remove', ariaLabel: `Remove ${app.name}` });
  removeBtn.addEventListener('click', () => {
    if (!navigator.onLine) return showToast('Go online to remove an app.');
    remove(userRef(`config/apps/${id}`));
    showToast(`${app.name} removed`, () => set(userRef(`config/apps/${id}`), app));
  });
  return el('li', {}, open, removeBtn);
}

export function renderApps(apps = myApps) {
  myApps = apps;
  const all = Object.entries(myApps);
  $('config-app-list').replaceChildren(...all.map(appRow));
  $('apps-empty').classList.toggle('hidden', all.length > 0);
  $('menu-apps').textContent = all.length;
}

// Reading every app's name takes a moment, so only when Settings opens.
export function loadInstalledApps() {
  if (!canOpenApps || installedApps) return;
  installedApps = JSON.parse(native.installedApps());
  appNames = Object.fromEntries(installedApps.map((app) => [app.package, app.name]));
  localStorage.setItem(APP_NAMES, JSON.stringify(appNames));
  const options = () => installedApps.map((app) => new Option(app.name, app.package));
  $('config-app').replaceChildren(new Option('Select app', ''), ...options());
  $('config-cc-app').replaceChildren(new Option('None', ''), ...options());
}

// An app may have been installed or removed while this one was in the background.
export function refreshApps() {
  renderApps();
  installedApps = null;
}

// The bank app in the form of a card
export function selectBankApp(card) {
  const select = $('config-cc-app');
  select.value = card?.app || '';
  // Keep a choice made on another phone.
  if (select.selectedIndex < 0) select.append(new Option(`${card.bank} app (not on this phone)`, card.app, false, true));
}

$('config-app-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  const apps = userRef('config/apps');
  if (!apps) return;
  const { value, text } = $('config-app').selectedOptions[0];
  $('config-app-form').reset();
  $('app-dialog').close();
  if (Object.values(myApps).some((app) => app.package === value)) return showToast(`${text} is already in My apps`);
  showToast(`${text} added to My apps`);
  await push(apps, { name: text, package: value });
});

$('config-link-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  const apps = userRef('config/apps');
  const name = $('config-link-name').value.trim();
  const url = $('config-link-url').value;
  if (!apps || !name) return;
  $('config-link-form').reset();
  $('app-dialog').close();
  showToast(`${name} added to My apps`);
  await push(apps, { name, url });
});

$('config-app-form').classList.toggle('hidden', !canOpenApps);
$('config-cc-app-group').classList.toggle('hidden', !canOpenApps);
