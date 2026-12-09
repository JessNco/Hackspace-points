// Service worker for the installable PWA.
//
// Rule: cache STATIC ASSETS ONLY. Pages are per-user (claim buttons, names, CSRF tokens), so HTML pages,
// /api/**, /fragments/** and anything else not on the allowlist below are never stored: the worker doesn't even
// call respondWith() for them, except that a failed page navigation is answered with the static offline page.
// (A service worker cannot see Set-Cookie headers, so the allowlist is the guarantee; the server sets no
// cookies on these paths.) The live-update stream (/events, an EventSource request) is never touched either: it is
// not on the allowlist, and is not a navigation.
const CACHE = 'hp-static-v2';
const PRECACHE = [
  '/offline.html',
  '/css/app.css',
  '/js/theme.js',
  '/js/app.js',
  '/js/htmx.min.js',
  '/js/htmx-ext-sse.min.js',
  '/manifest.webmanifest',
  '/icons/icon.svg',
  '/icons/icon-192.png',
  '/icons/icon-512.png',
  '/icons/icon-maskable-192.png',
  '/icons/icon-maskable-512.png',
];
const STATIC = /^\/(css|js|icons)\/[^?]*$|^\/(offline\.html|manifest\.webmanifest)$/;

self.addEventListener('install', e => {
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(PRECACHE)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', e => {
  e.waitUntil(caches.keys()
    .then(keys => Promise.all(keys.filter(k => k !== CACHE).map(k => caches.delete(k))))
    .then(() => self.clients.claim()));
});

function cacheable(res) {
  return res && res.ok && res.type === 'basic' && !res.redirected && !res.headers.has('set-cookie');
}

self.addEventListener('fetch', e => {
  const req = e.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  if (url.origin !== self.location.origin) return;

  if (req.mode === 'navigate') {
    // Pages: always from the network, never stored. Offline -> static fallback page.
    e.respondWith(fetch(req).catch(() => caches.match('/offline.html')));
    return;
  }
  if (!STATIC.test(url.pathname) || url.search) return; // not a static asset: browser default, no caching

  // Static assets: network first (unfingerprinted files must not go stale after a deploy), cache as fallback.
  e.respondWith(fetch(req).then(res => {
    if (cacheable(res)) {
      const copy = res.clone();
      caches.open(CACHE).then(c => c.put(req, copy));
    }
    return res;
  }).catch(() => caches.match(req).then(hit => hit || Response.error())));
});
