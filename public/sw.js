// Lets the app open without internet. Our own files are network-first, so a
// deploy shows up on the next load; the cache is only used when offline or slow.
const CACHE = 'shell-v2';
const NETWORK_TIMEOUT_MS = 3000;

// Keep the version in step with the imports in app.js and logs.js.
const FIREBASE = 'https://www.gstatic.com/firebasejs/10.12.0';
const SHELL = [
  '/index.html', '/style.css', '/app.js', '/logs.js', '/log-store.js', '/bills.js', '/manifest.webmanifest',
  '/icon-192.png', '/icon-512.png', '/icon-water-192.png',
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
    event.respondWith(networkFirst(target));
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

async function networkFirst(url) {
  const cache = await caches.open(CACHE);
  const network = fetchAndStore(cache, url, { cache: 'no-cache' });
  const cached = await cache.match(url);
  if (!cached) return network;
  const timeout = new Promise((resolve) => setTimeout(resolve, NETWORK_TIMEOUT_MS, cached));
  return Promise.race([network.catch(() => cached), timeout]);
}
