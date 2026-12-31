// Opens the app from the copy on the device, so it never waits for the internet.
// After each start all files are checked together, and new ones are used from the
// next start on.
const CACHE = 'shell-v13';
const CHECK_AFTER_MS = 4000; // once the page has loaded its own files and data

// Keep the version in step with the imports in app.js, apps.js, logs.js and todo.js.
const FIREBASE = 'https://www.gstatic.com/firebasejs/13.5.1';
const SHELL = [
  '/index.html', '/style.css', '/app.js', '/ui.js', '/apps.js', '/logs.js', '/log-store.js', '/bills.js', '/deals.js', '/week.js', '/todo.js', '/tasks.js', '/manifest.webmanifest',
  '/icon-192.png', '/icon-512.png', '/icon-maskable-512.png', '/icon-water-192.png',
  `${FIREBASE}/firebase-app.js`, `${FIREBASE}/firebase-auth.js`, `${FIREBASE}/firebase-database.js`
];
// Versioned or immutable files, safe to serve from cache forever.
const CACHE_FIRST = [`${FIREBASE}/`, 'https://fonts.googleapis.com/', 'https://fonts.gstatic.com/'];

self.addEventListener('install', (event) => {
  self.skipWaiting();
  event.waitUntil(caches.open(CACHE).then((cache) =>
    cache.addAll(SHELL.map((url) => new Request(url, { cache: 'no-cache' })))));
});

self.addEventListener('activate', (event) => {
  event.waitUntil((async () => {
    for (const name of await caches.keys()) {
      if (name !== CACHE) await caches.delete(name);
    }
    await self.clients.claim();
  })());
});

self.addEventListener('fetch', (event) => {
  const { request } = event;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);

  if (CACHE_FIRST.some((prefix) => request.url.startsWith(prefix))) {
    event.respondWith(cacheFirst(request));
  } else if (url.origin === self.location.origin && !url.pathname.startsWith('/__/')) {
    // Every route is served by index.html (see the rewrite in firebase.json).
    const target = request.mode === 'navigate' ? '/index.html' : request.url;
    event.respondWith(cacheFirst(target));
    if (request.mode === 'navigate') event.waitUntil(checkForNewFiles());
  }
});

async function fetchAndStore(cache, request, options) {
  const response = await fetch(request, options);
  if (response.ok) await cache.put(request, response.clone());
  return response;
}

async function cacheFirst(request) {
  const cache = await caches.open(CACHE);
  return (await cache.match(request)) || fetchAndStore(cache, request);
}

// All files or none: a mix of old and new ones might not work together.
let checking = null;
function checkForNewFiles() {
  checking ||= (async () => {
    await new Promise((resolve) => setTimeout(resolve, CHECK_AFTER_MS));
    const own = SHELL.filter((url) => url.startsWith('/'));
    const files = await Promise.all(own.map((url) => fetch(url, { cache: 'no-cache' })));
    if (!files.every((file) => file.ok)) return;
    const cache = await caches.open(CACHE);
    await Promise.all(own.map((url, i) => cache.put(url, files[i])));
  })().catch(() => {}).finally(() => { checking = null; }); // offline: next time
  return checking;
}
