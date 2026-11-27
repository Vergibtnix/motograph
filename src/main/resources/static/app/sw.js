// ===================== Motograph Service Worker =====================
// Scope /app/. Macht die App installierbar und unterwegs (Funkloch) benutzbar:
//  - Seiten:       Netz zuerst, offline aus dem Cache
//  - CSS/JS/Icons: sofort aus dem Cache, im Hintergrund aktualisieren
//  - API (GET):    Netz zuerst, offline die letzte Antwort (Routen, Ausfahrten, /api/me)
//  - Kartenkacheln: angesehene Kacheln werden gespeichert und offline wiederverwendet.
//    Gezieltes Vorab-Laden ganzer Gebiete verbietet die OSM-Tile-Policy, daher nur "was man gesehen hat".

const VERSION = "2026-11-23-2";
const SHELL_CACHE = `motograph-shell-${VERSION}`;
const API_CACHE = "motograph-api";
const TILE_CACHE = "motograph-tiles";
const MAX_TILES = 4000; // ca. 60-100 MB
const TILE_HOSTS = [/(^|\.)tile\.openstreetmap\.org$/, /(^|\.)tile\.opentopomap\.org$/];
// Vektorkarte (basemap.js): Kacheln, Schriften und Symbole aendern sich unter derselben Adresse nicht
// -> wie Rasterkacheln behandeln. Stil und Kachel-Index (/styles/..., /planet) zeigen auf die jeweils
// aktuelle Kachel-Version -> Netz zuerst, offline die letzte Fassung.
const VECTOR_HOST = "tiles.openfreemap.org";
const VECTOR_STATIC = /\.(pbf|png|json|webp)$/;
const CDN_HOSTS = ["unpkg.com"];

// Nur oeffentliche Dateien vorab laden (Seiten brauchen Login und kommen erst beim Besuch in den Cache)
const PRECACHE = [
    "/app/styles.css",
    "/app/home.css",
    "/app/mobile.css",
    "/app/ui.css",
    "/app/assets/fonts/inter-latin-wght-normal.woff2",
    "/app/assets/fonts/barlow-condensed-latin-800-italic.woff2",
    "/app/manifest.webmanifest",
    "/app/icons/icon-192.png",
    "/app/icons/favicon-32.png",
    "https://unpkg.com/leaflet@1.9.4/dist/leaflet.css",
    "https://unpkg.com/leaflet@1.9.4/dist/leaflet.js",
    "https://unpkg.com/maplibre-gl@5.6.0/dist/maplibre-gl.css",
    "https://unpkg.com/maplibre-gl@5.6.0/dist/maplibre-gl.js",
    "https://unpkg.com/@maplibre/maplibre-gl-leaflet@0.1.3/leaflet-maplibre-gl.js"
];

// Diese API-Antworten werden für offline gemerkt
const CACHEABLE_API = [/^\/api\/me$/, /^\/api\/routes(\/overview|\/favorites|\/\d+)?$/, /^\/api\/rides(\/\d+)?$/,
    /^\/api\/rides\/\d+\/comments$/,
    // Profil (Reichweite in der Navigation), Fahrtenbuch und Clubs auch im Funkloch
    /^\/api\/profile$/, /^\/api\/motorcycles$/, /^\/api\/trips(\/\d+)?$/, /^\/api\/clubs$/];

self.addEventListener("install", (event) => {
    event.waitUntil((async () => {
        const cache = await caches.open(SHELL_CACHE);
        // einzeln, damit ein nicht erreichbares CDN nicht die ganze Installation abbricht
        await Promise.all(PRECACHE.map((url) =>
            cache.add(new Request(url, { mode: url.startsWith("http") ? "cors" : "same-origin" })).catch(() => {})));
        await self.skipWaiting();
    })());
});

self.addEventListener("activate", (event) => {
    event.waitUntil((async () => {
        const names = await caches.keys();
        await Promise.all(names
            .filter((name) => name.startsWith("motograph-shell-") && name !== SHELL_CACHE)
            .map((name) => caches.delete(name)));
        await self.clients.claim();
    })());
});

// ---------- Push-Benachrichtigungen (Erinnerungen, Chat) ----------
// Der Server schickt JSON { title, body, url, tag } (PushService.Message)

self.addEventListener("push", (event) => {
    let data = {};
    try {
        data = event.data ? event.data.json() : {};
    } catch {
        data = { body: event.data?.text() };
    }
    const url = typeof data.url === "string" && data.url.startsWith("/app/") ? data.url : "/app/rides.html";
    // Durchsage des Organisators waehrend der Fahrt: bleibt stehen, bis man sie wegtippt, und vibriert deutlich
    const liveNotice = typeof data.tag === "string" && data.tag.startsWith("live-notice-");
    event.waitUntil(self.registration.showNotification(data.title || "Motograph", {
        body: data.body || "",
        icon: "/app/icons/icon-192.png",
        badge: "/app/icons/favicon-32.png",
        tag: data.tag || undefined,
        renotify: Boolean(data.tag),
        requireInteraction: liveNotice,
        vibrate: liveNotice ? [400, 150, 400, 150, 700] : undefined,
        data: { url }
    }));
});

self.addEventListener("notificationclick", (event) => {
    event.notification.close();
    const target = new URL(event.notification.data?.url || "/app/rides.html", self.location.origin);
    event.waitUntil((async () => {
        const windows = await self.clients.matchAll({ type: "window", includeUncontrolled: true });
        // Offenes Motograph-Fenster wiederverwenden
        const open = windows.find((client) => new URL(client.url).origin === target.origin);
        if (open) {
            await open.focus();
            return open.navigate(target.href).catch(() => self.clients.openWindow(target.href));
        }
        return self.clients.openWindow(target.href);
    })());
});

// Beim Abmelden loescht die Seite die gemerkten API-Daten (können persoenlich sein)
self.addEventListener("message", (event) => {
    if (event.data?.type === "clear-user-data") {
        event.waitUntil(caches.delete(API_CACHE));
    }
});

self.addEventListener("fetch", (event) => {
    const request = event.request;
    if (request.method !== "GET") return;

    const url = new URL(request.url);

    if (TILE_HOSTS.some((host) => host.test(url.hostname))) {
        event.respondWith(tile(request));
        return;
    }
    if (url.hostname === VECTOR_HOST) {
        event.respondWith(VECTOR_STATIC.test(url.pathname) ? tile(request) : networkFirst(request, TILE_CACHE, false));
        return;
    }
    if (CDN_HOSTS.includes(url.hostname)) {
        event.respondWith(cacheFirst(request, SHELL_CACHE));
        return;
    }
    if (url.origin !== self.location.origin) return; // Nominatim, Open-Meteo usw. direkt

    if (url.pathname.startsWith("/api/")) {
        if (CACHEABLE_API.some((pattern) => pattern.test(url.pathname))) {
            event.respondWith(networkFirst(request, API_CACHE, false));
        }
        return;
    }

    if (!url.pathname.startsWith("/app/") || url.pathname === "/app/sw.js") return;

    if (request.mode === "navigate" || url.pathname.endsWith(".html")) {
        event.respondWith(networkFirst(request, SHELL_CACHE, true));
    } else {
        event.respondWith(staleWhileRevalidate(request, SHELL_CACHE));
    }
});

/** Nur echte, eigene Antworten speichern: keine Fehler, keine Login-Weiterleitungen */
function cacheable(response) {
    return response && response.ok && !response.redirected && (response.type === "basic" || response.type === "cors");
}

/** Seiten mit ?route=5 usw. unter der Adresse ohne Parameter ablegen */
function pageKey(request) {
    const url = new URL(request.url);
    url.search = "";
    return url.toString();
}

async function networkFirst(request, cacheName, isPage) {
    const cache = await caches.open(cacheName);
    const key = isPage ? pageKey(request) : request;
    try {
        const response = await fetch(request);
        if (cacheable(response)) cache.put(key, response.clone());
        return response;
    } catch (error) {
        const cached = await cache.match(key);
        if (cached) return cached;
        if (isPage) return offlinePage();
        throw error;
    }
}

async function staleWhileRevalidate(request, cacheName) {
    const cache = await caches.open(cacheName);
    const cached = await cache.match(request);
    const network = fetch(request)
        .then((response) => {
            if (cacheable(response)) cache.put(request, response.clone());
            return response;
        })
        .catch(() => null);
    return cached || (await network) || Response.error();
}

async function cacheFirst(request, cacheName) {
    const cache = await caches.open(cacheName);
    const cached = await cache.match(request);
    if (cached) return cached;
    const response = await fetch(request);
    if (cacheable(response)) cache.put(request, response.clone());
    return response;
}

let tilesSinceTrim = 0;

async function tile(request) {
    const cache = await caches.open(TILE_CACHE);
    const cached = await cache.match(request);
    if (cached) return cached;

    try {
        const response = await fetch(request);
        // Nur CORS-Antworten (Leaflet laedt mit crossOrigin); "opaque" belegt pro Kachel mehrere MB Quota
        if (cacheable(response)) {
            await cache.put(request, response.clone());
            if (++tilesSinceTrim >= 100) {
                tilesSinceTrim = 0;
                trimTiles(cache);
            }
        }
        return response;
    } catch {
        return Response.error();
    }
}

/** Aelteste Kacheln zuerst entfernen (keys() liefert in Einfuege-Reihenfolge) */
async function trimTiles(cache) {
    const keys = await cache.keys();
    const excess = keys.length - MAX_TILES;
    for (let i = 0; i < excess; i++) await cache.delete(keys[i]);
}

function offlinePage() {
    const html = `<!DOCTYPE html><html lang="de"><head><meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>Motograph – offline</title>
<style>body{margin:0;min-height:100vh;display:grid;place-items:center;background:#0b1120;color:#e2e8f0;font-family:"Segoe UI",Arial,sans-serif;text-align:center;padding:1rem}
a{color:#fb923c}</style></head><body><main><h1>📡 Kein Netz</h1>
<p>Diese Seite war noch nicht offline gespeichert.<br>Seiten, die du schon einmal geöffnet hast, gehen auch ohne Netz.</p>
<p><a href="/app/map.html">Zur Karte</a> · <a href="/app/routes.html">Zu den Routen</a></p></main></body></html>`;
    return new Response(html, { status: 503, headers: { "Content-Type": "text/html; charset=utf-8" } });
}
