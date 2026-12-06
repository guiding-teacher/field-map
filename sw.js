/* عامل الخدمة: تشغيل التطبيق بدون إنترنت وحفظ البلاطات التي سبق عرضها */
const APP = "app-v8", TILES = "tiles-v1", MAX_TILES = 3000;
const SHELL = ["./", "index.html", "manifest.webmanifest", "icon.svg"];
const FILES = [
 "https://cdn.jsdelivr.net/npm/polygon-clipping@0.15.7/dist/polygon-clipping.umd.min.js",
 "https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.css",
 "https://cdnjs.cloudflare.com/ajax/libs/leaflet.markercluster/1.5.3/MarkerCluster.css",
 "https://cdnjs.cloudflare.com/ajax/libs/leaflet.markercluster/1.5.3/MarkerCluster.Default.css",
 "https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.js",
 "https://cdnjs.cloudflare.com/ajax/libs/jszip/3.10.1/jszip.min.js",
 "https://cdnjs.cloudflare.com/ajax/libs/leaflet.markercluster/1.5.3/leaflet.markercluster.js",
 "https://cdn.sheetjs.com/xlsx-0.20.3/package/dist/xlsx.full.min.js",
 "https://cdnjs.cloudflare.com/ajax/libs/proj4js/2.9.2/proj4.js",
 "https://cdn.jsdelivr.net/npm/geographiclib-geodesic@2.1.1/geographiclib-geodesic.min.js"
];
const LIBS = ["cdnjs.cloudflare.com", "cdn.jsdelivr.net", "cdn.sheetjs.com"];
const TILE_HOSTS = /(^|\.)(tile\.openstreetmap\.org|basemaps\.cartocdn\.com|tile\.opentopomap\.org)$/;
self.addEventListener("install", e => e.waitUntil(caches.open(APP).then(c => c.addAll(SHELL).then(() => Promise.allSettled(FILES.map(u => c.add(new Request(u, {mode: "cors"})))))).then(() => self.skipWaiting())));
self.addEventListener("activate", e => e.waitUntil(caches.keys().then(k => Promise.all(k.filter(n => n !== APP && n !== TILES).map(n => caches.delete(n)))).then(() => self.clients.claim())));
async function put(name, req, res) {
  if (!res.ok && res.type !== "opaque") return;
  const c = await caches.open(name); await c.put(req, res);
  if (name === TILES && Math.random() < .02) { const k = await c.keys(); await Promise.all(k.slice(0, Math.max(0, k.length - MAX_TILES)).map(x => c.delete(x))); }
}
self.addEventListener("fetch", e => {
  const req = e.request, url = new URL(req.url);
  if (req.method !== "GET") return;
  const fetchAndStore = name => fetch(req).then(r => { e.waitUntil(put(name, req, r.clone()).catch(() => {})); return r; });
  if (TILE_HOSTS.test(url.hostname) || LIBS.includes(url.hostname)) {
    const name = LIBS.includes(url.hostname) ? APP : TILES;
    e.respondWith(caches.match(req).then(hit => hit || fetchAndStore(name)));
  } else if (url.origin === location.origin) {
    e.respondWith(fetchAndStore(APP).catch(() => caches.match(req, {ignoreSearch: true})));
  }
});
