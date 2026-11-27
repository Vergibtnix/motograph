const state = {
    users: [],
    routes: [],
    favorites: new Set(),
    ratings: new Map(),
    routeFilter: { text: "", minKm: 0, maxKm: Infinity, onlyFavorites: false },
    cardMaps: []
};

const views = ["dashboard", "map", "users", "routes"];
const currentPage = document.body.dataset.page || "dashboard";

function byId(id) {
    return document.getElementById(id);
}

function setStatus(message, type = "") {
    const status = byId("global-status");
    if (!status) {
        return;
    }

    status.textContent = message;
    status.className = `status ${type}`.trim();
}

function escapeHtml(value) {
    return String(value ?? "").replace(/[&<>"']/g, (char) => ({
        "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
    })[char]);
}

/**
 * Ereignisse für Erweiterungen (map-extras.js, recorder.js): "moto:drive-start", "moto:drive-stop",
 * "moto:drive-position", "moto:drive-render", "moto:drive-route", "moto:route-changed", "moto:route-saved"
 */
function motoEmit(name, detail = {}) {
    try {
        window.dispatchEvent(new CustomEvent(`moto:${name}`, { detail }));
    } catch (error) {
        console.warn(`moto:${name}`, error);
    }
}

// ---------- Leerzustaende ----------

const EMPTY_ICONS = {
    route: '<circle cx="6" cy="18" r="2.2"/><circle cx="18" cy="6" r="2.2"/><path d="M8 18h7.5a3.5 3.5 0 0 0 0-7h-7a3.5 3.5 0 0 1 0-7H16"/>',
    filter: '<path d="M4 5h16l-6 7.5V19l-4 1.5v-8L4 5z"/>',
    users: '<circle cx="9" cy="8" r="3.4"/><path d="M3 20a6 6 0 0 1 12 0"/><path d="M16 4.5a3.2 3.2 0 0 1 0 6.2M18 14.5a5.5 5.5 0 0 1 3 5.5"/>',
    flag: '<path d="M5 21V4"/><path d="M5 4h12l-2 4 2 4H5"/>',
    map: '<path d="M9 4 3 6v14l6-2 6 2 6-2V4l-6 2-6-2z"/><path d="M9 4v14M15 6v14"/>',
    globe: '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"/>'
};

/** Leerzustand mit Icon, Titel, Text und optionalen Aktionen ({ label, href } oder { label, id }) */
function emptyStateHtml({ icon = "route", title, text = "", actions = [] }) {
    const buttons = actions.map((action, index) => {
        const cls = `nav-btn${index === 0 ? " primary" : ""}`;
        return action.href
            ? `<a class="${cls}" href="${escapeHtml(action.href)}">${escapeHtml(action.label)}</a>`
            : `<button type="button" class="${cls}" id="${escapeHtml(action.id)}">${escapeHtml(action.label)}</button>`;
    }).join("");
    return `<div class="empty-state">
        <span class="empty-state__icon" aria-hidden="true"><svg viewBox="0 0 24 24">${EMPTY_ICONS[icon] || ""}</svg></span>
        <h3 class="empty-state__title">${escapeHtml(title)}</h3>
        ${text ? `<p class="empty-state__text">${escapeHtml(text)}</p>` : ""}
        ${buttons ? `<div class="empty-state__actions">${buttons}</div>` : ""}
    </div>`;
}

/**
 * Foto vor dem Hochladen verkleinern (längste Seite max. 1600 px) und als JPEG neu speichern.
 * Dabei fallen alle EXIF-Daten weg, auch der GPS-Ort, an dem das Foto gemacht wurde.
 */
async function resizeImage(file, maxSize = 1600, quality = 0.82) {
    if (!file || !file.type.startsWith("image/")) throw new Error("Bitte ein Bild auswählen.");
    let source;
    if ("createImageBitmap" in window) {
        source = await createImageBitmap(file, { imageOrientation: "from-image" }).catch(() => null);
    }
    if (!source) {
        source = await new Promise((resolve, reject) => {
            const img = new Image();
            img.onload = () => resolve(img);
            img.onerror = () => reject(new Error("Bild konnte nicht gelesen werden."));
            img.src = URL.createObjectURL(file);
        });
    }
    const width = source.width || source.naturalWidth;
    const height = source.height || source.naturalHeight;
    const scale = Math.min(1, maxSize / Math.max(width, height));
    const canvas = document.createElement("canvas");
    canvas.width = Math.round(width * scale);
    canvas.height = Math.round(height * scale);
    canvas.getContext("2d").drawImage(source, 0, 0, canvas.width, canvas.height);
    source.close?.();
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, "image/jpeg", quality));
    if (!blob) throw new Error("Bild konnte nicht umgewandelt werden.");
    return blob;
}

/** Foto verkleinern und an url hochladen (POST multipart, Feld "file") */
async function uploadPhoto(url, file, caption = "") {
    const blob = await resizeImage(file);
    const form = new FormData();
    form.append("file", blob, "foto.jpg");
    if (caption) form.append("caption", caption);
    return fetchForm(url, form);
}

// ---------- Tour-Fahrplan: Route planen -> Ausfahrt -> Einladen -> Fahren -> Rückblick ----------

const TOUR_FLOW = [
    { key: "plan", icon: "🗺", label: "Route planen" },
    { key: "ride", icon: "📅", label: "Ausfahrt anlegen" },
    { key: "invite", icon: "✉", label: "Freunde einladen" },
    { key: "go", icon: "📡", label: "Gemeinsam fahren" },
    { key: "recap", icon: "📸", label: "Rückblick" }
];

/** done = erledigte Schritte (Set/Array von keys), current = aktueller Schritt */
function tourFlowHtml({ done = [], current = null, compact = false } = {}) {
    const finished = new Set(done);
    const items = TOUR_FLOW.map((step, index) => {
        const cls = finished.has(step.key) ? "done" : step.key === current ? "current" : "";
        const mark = finished.has(step.key) ? "✓" : String(index + 1);
        return `<li class="tour-flow__step ${cls}"${step.key === current ? ' aria-current="step"' : ""}>`
            + `<span class="tour-flow__dot" aria-hidden="true">${mark}</span>`
            + `<span class="tour-flow__label">${compact ? "" : `${step.icon} `}${escapeHtml(step.label)}</span></li>`;
    }).join("");
    return `<ol class="tour-flow${compact ? " tour-flow--compact" : ""}" aria-label="Tour-Fahrplan">${items}</ol>`;
}

/** Wo steht eine Ausfahrt im Fahrplan? (für Ausfahrten-Karte und Dashboard) */
function rideFlowState(ride, now = Date.now()) {
    const done = ["ride"];
    if (ride.route) done.push("plan");
    const others = (ride.participants || []).filter((p) => p.userId !== ride.organizer?.id && p.status !== "NO").length;
    if ((ride.invited || []).length || others) done.push("invite");
    const startsIn = ride.startsAt - now;
    let current;
    if (startsIn < -12 * 3600000) {
        done.push("go");
        current = "recap";
    } else if (startsIn < 6 * 3600000) {
        current = "go";
    } else if (!done.includes("plan")) {
        current = "plan";
    } else if (!done.includes("invite")) {
        current = "invite";
    } else {
        current = "go";
    }
    return { done, current };
}

function toFixedNumber(value, decimals = 1) {
    if (typeof value !== "number" || Number.isNaN(value)) {
        return "0";
    }
    return value.toFixed(decimals);
}

// ===================== Tourenplaner =====================

const planner = {
    stops: [],
    nextId: 1,
    map: null,
    markers: [],
    line: null,
    result: null,
    timer: null,
    requestSeq: 0,
    dragId: null,
    defaultCenter: [47.4, 11.3],
    defaultZoom: 8,
    poiLayer: null,
    poiResult: null,
    poiSeq: 0,
    hoverMarker: null,
    routeKm: [],
    // Tankstellen/Raststätten im Kartenausschnitt, solange keine Route berechnet ist
    poiAbort: null,
    areaPois: { result: null, bounds: null, seq: 0, timer: null, abort: null, pendingBounds: null },
    weather: { seq: 0, timer: null, points: [], layer: null },
    live: { watchId: null, lat: null, lng: null, accuracy: null, name: null, nameAt: null, error: null, marker: null, circle: null }
};

const ROUTE_OPTIONS_KEY = "motograph.routeOptions";

function newStop(label = "") {
    return { id: planner.nextId++, label, lat: null, lng: null };
}

function hasCoords(stop) {
    return typeof stop.lat === "number" && typeof stop.lng === "number";
}

function stopRole(index, total) {
    if (index === 0) return "start";
    if (index === total - 1) return "end";
    return "via";
}

function formatDuration(minutes) {
    if (typeof minutes !== "number" || Number.isNaN(minutes)) return "-";
    const total = Math.round(minutes);
    const h = Math.floor(total / 60);
    const m = total % 60;
    return h > 0 ? `${h} h ${m} min` : `${m} min`;
}

function updateSummary() {
    const points = planner.stops.filter(hasCoords).length;
    const result = planner.result;
    const pointsNode = byId("map-points");
    const distanceNode = byId("map-distance");
    const durationNode = byId("map-duration");
    if (pointsNode) pointsNode.textContent = String(points);
    if (distanceNode) distanceNode.textContent = result ? `${toFixedNumber(result.distanceKm)} km` : "0.0 km";
    if (durationNode) durationNode.textContent = result ? formatDuration(result.durationMin) : "-";
    const elevationNode = byId("map-elevation");
    if (elevationNode) {
        elevationNode.textContent = result?.elevationProfile?.length ? `${toFixedNumber(result.elevationGain, 0)} hm` : "-";
    }
    const curvinessNode = byId("map-curviness");
    if (curvinessNode) {
        const label = curvinessLabel(result?.curviness);
        curvinessNode.textContent = label ? label.text : "-";
        curvinessNode.title = label ? `${Math.round(result.curviness)}° Richtungswechsel pro km` : "";
        curvinessNode.className = label ? `curvy-${label.level}` : "";
    }

    const saveButton = byId("route-save");
    if (saveButton) saveButton.disabled = !result;
    const gpxButton = byId("gpx-export");
    if (gpxButton) gpxButton.disabled = !result?.geometry?.length;
    const driveButton = byId("drive-start");
    if (driveButton) driveButton.disabled = !result?.geometry?.length;
}

/**
 * Kurvigkeit (Grad Richtungsaenderung pro km, siehe GeoUtils.curviness) in Worten.
 * Gemessen: Autobahn ~26, Garmisch-Innsbruck über Land ~140, Timmelsjoch ~370.
 */
function curvinessLabel(value) {
    if (typeof value !== "number" || !(value > 0)) return null;
    if (value < 40) return { level: 0, text: "kaum Kurven" };
    if (value < 80) return { level: 1, text: "leicht kurvig" };
    if (value < 150) return { level: 2, text: "kurvig" };
    return { level: 3, text: "sehr kurvig" };
}

// ---------- Stopps-Liste ----------

function renderStops() {
    const list = byId("stops-list");
    if (!list) return;

    list.innerHTML = "";
    const total = planner.stops.length;

    planner.stops.forEach((stop, index) => {
        const role = stopRole(index, total);
        const placeholder = role === "start" ? "Wo geht es los?"
            : role === "end" ? "Wohin soll es gehen?" : "Zwischenstopp";

        const row = document.createElement("div");
        row.className = "stop-row";
        row.dataset.id = String(stop.id);
        row.dataset.role = role;
        row.draggable = false;
        row.innerHTML = `
            <span class="stop-handle" title="Verschieben">⋮⋮</span>
            <span class="stop-badge">${String.fromCharCode(65 + index)}</span>
            <input type="text" class="stop-input" placeholder="${placeholder}" autocomplete="off">
            <button type="button" class="stop-remove" title="Entfernen" ${total <= 2 ? "disabled" : ""}>✕</button>
        `;

        const input = row.querySelector(".stop-input");
        input.value = stop.label;
        attachAutocomplete(row, input, stop);

        input.addEventListener("input", () => {
            stop.label = input.value;
            if (!input.value.trim() && hasCoords(stop)) {
                stop.lat = null;
                stop.lng = null;
                refreshMarkers();
                scheduleRouting();
            }
        });

        input.addEventListener("keydown", async (event) => {
            if (event.key !== "Enter") return;
            event.preventDefault();
            await geocodeIntoStop(stop, input.value);
        });

        row.querySelector(".stop-remove").addEventListener("click", () => {
            planner.stops = planner.stops.filter((s) => s.id !== stop.id);
            renderStops();
            refreshMarkers();
            scheduleRouting();
        });

        // Drag & Drop nur über den Griff, damit Text im Feld markierbar bleibt
        const handle = row.querySelector(".stop-handle");
        handle.addEventListener("mousedown", () => { row.draggable = true; });
        row.addEventListener("dragstart", (event) => {
            planner.dragId = stop.id;
            event.dataTransfer.effectAllowed = "move";
            event.dataTransfer.setData("text/plain", String(stop.id));
            row.classList.add("dragging");
        });
        row.addEventListener("dragover", (event) => {
            event.preventDefault();
            row.classList.add("drag-over");
        });
        row.addEventListener("dragleave", () => row.classList.remove("drag-over"));
        row.addEventListener("drop", (event) => {
            event.preventDefault();
            moveStop(planner.dragId, stop.id);
        });
        row.addEventListener("dragend", () => {
            row.draggable = false;
            row.classList.remove("dragging");
            renderStops();
        });

        list.appendChild(row);
    });

    renderTripCard();
}

function moveStop(fromId, toId) {
    if (fromId == null || fromId === toId) return;
    const from = planner.stops.findIndex((s) => s.id === fromId);
    const to = planner.stops.findIndex((s) => s.id === toId);
    if (from < 0 || to < 0) return;

    const [moved] = planner.stops.splice(from, 1);
    planner.stops.splice(to, 0, moved);
    planner.dragId = null;
    renderStops();
    refreshMarkers();
    scheduleRouting();
}

function addViaStop() {
    const stop = newStop();
    planner.stops.splice(planner.stops.length - 1, 0, stop);
    renderStops();
    const inputs = document.querySelectorAll(".stop-input");
    inputs[planner.stops.length - 2]?.focus();
}

// ---------- Geocoding ----------

function shortLabel(displayName) {
    return displayName.split(",").slice(0, 2).join(",").trim();
}

async function searchPlaces(query, limit = 5, signal) {
    const response = await fetch(
        `https://nominatim.openstreetmap.org/search?format=jsonv2&limit=${limit}&accept-language=de&q=${encodeURIComponent(query)}`,
        { headers: { Accept: "application/json" }, signal }
    );
    if (!response.ok) throw new Error(`HTTP ${response.status}`);

    const results = await response.json();
    if (!Array.isArray(results)) return [];

    return results.map((match) => {
        const full = match.display_name || query;
        return {
            lat: Number(match.lat),
            lng: Number(match.lon),
            label: shortLabel(full),
            detail: full.split(",").slice(2).join(",").trim()
        };
    });
}

async function geocode(query) {
    const results = await searchPlaces(query, 1);
    if (results.length === 0) throw new Error("Kein Treffer gefunden");
    return results[0];
}

// ---------- Autocomplete ----------

function attachAutocomplete(row, input, stop) {
    const box = document.createElement("ul");
    box.className = "suggest-list";
    box.setAttribute("role", "listbox");
    box.hidden = true;
    row.appendChild(box);

    let items = [];
    let active = -1;
    let timer = null;
    let controller = null;

    const close = () => {
        box.hidden = true;
        active = -1;
    };

    const highlight = (index) => {
        active = index;
        box.querySelectorAll("li").forEach((li, i) => li.classList.toggle("active", i === index));
    };

    const choose = (item) => {
        close();
        setStopPosition(stop, item.lat, item.lng, item.label);
        setStatus(`Gefunden: ${item.label}`, "ok");
    };

    const render = () => {
        box.innerHTML = "";
        if (items.length === 0) {
            box.innerHTML = '<li class="suggest-empty">Keine Treffer</li>';
        }
        items.forEach((item, index) => {
            const li = document.createElement("li");
            li.setAttribute("role", "option");
            li.innerHTML = '<strong></strong><span></span>';
            li.querySelector("strong").textContent = item.label;
            li.querySelector("span").textContent = item.detail;
            // mousedown statt click, damit das Feld nicht vorher den Fokus verliert
            li.addEventListener("mousedown", (event) => {
                event.preventDefault();
                choose(item);
            });
            li.addEventListener("mouseenter", () => highlight(index));
            box.appendChild(li);
        });
        box.hidden = false;
        active = -1;
    };

    input.addEventListener("input", () => {
        window.clearTimeout(timer);
        controller?.abort();
        const text = input.value.trim();
        if (text.length < 3) {
            items = [];
            close();
            return;
        }
        // Nominatim erlaubt max. 1 Anfrage pro Sekunde -> entprellen
        timer = window.setTimeout(async () => {
            controller = new AbortController();
            try {
                items = await searchPlaces(text, 5, controller.signal);
                if (document.activeElement === input) render();
            } catch (error) {
                if (error.name !== "AbortError") close();
            }
        }, 450);
    });

    input.addEventListener("keydown", (event) => {
        if (box.hidden || items.length === 0) return;
        if (event.key === "ArrowDown") {
            event.preventDefault();
            highlight((active + 1) % items.length);
        } else if (event.key === "ArrowUp") {
            event.preventDefault();
            highlight((active - 1 + items.length) % items.length);
        } else if (event.key === "Enter" && active >= 0) {
            event.preventDefault();
            event.stopImmediatePropagation();
            choose(items[active]);
        } else if (event.key === "Escape") {
            close();
        }
    });

    input.addEventListener("blur", () => {
        window.clearTimeout(timer);
        close();
    });
}

async function reverseGeocode(lat, lng) {
    try {
        const response = await fetch(
            `https://nominatim.openstreetmap.org/reverse?format=jsonv2&accept-language=de&lat=${lat}&lon=${lng}`,
            { headers: { Accept: "application/json" } }
        );
        if (!response.ok) return null;
        const data = await response.json();
        return data.display_name ? shortLabel(data.display_name) : null;
    } catch {
        return null;
    }
}

async function geocodeIntoStop(stop, query) {
    const text = query.trim();
    if (!text) {
        setStatus("Bitte einen Ort oder eine Adresse eingeben.", "error");
        return;
    }
    try {
        setStatus(`Suche nach ${text}...`);
        const found = await geocode(text);
        setStopPosition(stop, found.lat, found.lng, found.label);
        setStatus(`Gefunden: ${found.label}`, "ok");
    } catch (error) {
        setStatus(`Suche fehlgeschlagen: ${error.message}`, "error");
    }
}

// ---------- Punkte setzen ----------

function setStopPosition(stop, lat, lng, label, fit = true) {
    stop.lat = lat;
    stop.lng = lng;
    stop.label = label;
    renderStops();
    refreshMarkers();
    if (planner.stops.filter(hasCoords).length === 1 && planner.map) {
        planner.map.setView([lat, lng], Math.max(planner.map.getZoom(), 12));
    }
    scheduleRouting(fit);
}

async function placeOnMap(lat, lng) {
    let stop = planner.stops.find((s) => !hasCoords(s));
    if (!stop) {
        stop = newStop();
        planner.stops.splice(planner.stops.length - 1, 0, stop);
    }

    const fallback = `${lat.toFixed(4)}, ${lng.toFixed(4)}`;
    setStopPosition(stop, lat, lng, fallback);

    const name = await reverseGeocode(lat, lng);
    if (name && stop.lat === lat && stop.lng === lng) {
        stop.label = name;
        renderStops();
    }
}

// ---------- Marker & Linie ----------

function refreshMarkers() {
    if (!planner.map) return;

    planner.markers.forEach((marker) => marker.remove());
    planner.markers = [];

    const total = planner.stops.length;
    planner.stops.forEach((stop, index) => {
        if (!hasCoords(stop)) return;

        const role = stopRole(index, total);
        const icon = L.divIcon({
            className: "",
            html: `<div class="stop-marker ${role}">${String.fromCharCode(65 + index)}</div>`,
            iconSize: [30, 30],
            iconAnchor: [15, 15]
        });

        const marker = L.marker([stop.lat, stop.lng], { icon, draggable: true }).addTo(planner.map);
        marker.on("dragend", async () => {
            const pos = marker.getLatLng();
            setStopPosition(stop, pos.lat, pos.lng, `${pos.lat.toFixed(4)}, ${pos.lng.toFixed(4)}`, false);
            const name = await reverseGeocode(pos.lat, pos.lng);
            if (name) {
                stop.label = name;
                renderStops();
            }
        });
        planner.markers.push(marker);
    });

    updateSummary();
}

function clearLine() {
    if (planner.line) {
        planner.line.remove();
        planner.line = null;
    }
    planner.exitMarkers?.remove();
    planner.exitMarkers = null;
}

function drawLine(geometry, fit = true) {
    clearLine();
    if (!planner.map || !Array.isArray(geometry) || geometry.length === 0) return;

    planner.line = L.polyline(geometry.map(([lng, lat]) => [lat, lng]), {
        color: "#f97316",
        weight: 5,
        opacity: 0.92
    }).addTo(planner.map);
    // Ausfahrtsnummern der berechneten Route (gespeicherte Routen haben keine Abbiegehinweise)
    if (planner.result?.geometry === geometry) planner.exitMarkers = exitMarkers(planner.result.steps).addTo(planner.map);

    if (fit) planner.map.fitBounds(planner.line.getBounds(), { padding: [40, 40] });
}

// ---------- Routing ----------

function scheduleRouting(fit = true) {
    window.clearTimeout(planner.timer);
    planner.timer = window.setTimeout(() => calculateRoute(fit), 350);
}

async function calculateRoute(fit = true) {
    const points = planner.stops.filter(hasCoords);
    const seq = ++planner.requestSeq;

    if (points.length < 2) {
        planner.result = null;
        clearLine();
        updateSummary();
        routeChanged();
        return;
    }

    // Haengende POI-Abfragen freigeben, damit die Route sofort an die Reihe kommt
    cancelPoiRequests();

    try {
        setStatus("Route wird berechnet...");
        const result = await fetchJson("/api/routing/calculate", {
            method: "POST",
            body: JSON.stringify({ points: points.map((p) => ({ lat: p.lat, lng: p.lng })), ...routingOptions() })
        });
        if (seq !== planner.requestSeq) return; // veraltete Antwort
        planner.result = result;
        drawLine(result.geometry, fit);
        updateSummary();
        routeChanged();
        setStatus("Route berechnet.", "ok");
    } catch (error) {
        if (seq !== planner.requestSeq) return;
        planner.result = null;
        clearLine();
        updateSummary();
        routeChanged();
        setStatus(`Routenberechnung fehlgeschlagen: ${error.message}`, "error");
    }
}

// Alles, was an der fertigen Strecke hängt, neu aufbauen
function routeChanged() {
    const geometry = planner.result?.geometry || [];
    planner.routeKm = cumulativeKm(geometry);
    renderElevationProfile();
    renderRouteOptionsInfo();
    renderTripCard();
    loadPois();
    scheduleWeather();
    motoEmit("route-changed", { result: planner.result });
}

// ---------- Wetter unterwegs (Open-Meteo über /api/weather) ----------

const WEATHER_MAX_DAYS = 16;

/** WMO-Wettercode -> Symbol + Text */
function weatherInfo(code) {
    if (code == null) return { icon: "·", text: "unbekannt" };
    if (code === 0) return { icon: "☀️", text: "klar" };
    if (code === 1) return { icon: "🌤", text: "überwiegend klar" };
    if (code === 2) return { icon: "⛅", text: "teils bewölkt" };
    if (code === 3) return { icon: "☁️", text: "bedeckt" };
    if (code === 45 || code === 48) return { icon: "🌫", text: "Nebel" };
    if (code >= 51 && code <= 57) return { icon: "🌦", text: "Nieselregen" };
    if (code === 66 || code === 67) return { icon: "🧊", text: "gefrierender Regen" };
    if (code >= 61 && code <= 65) return { icon: "🌧", text: "Regen" };
    if ((code >= 71 && code <= 77) || code === 85 || code === 86) return { icon: "🌨", text: "Schnee" };
    if (code >= 80 && code <= 82) return { icon: "🌧", text: "Regenschauer" };
    if (code >= 95) return { icon: "⛈", text: "Gewitter" };
    return { icon: "☁️", text: "wechselhaft" };
}

function formatClock(ms) {
    return new Date(ms).toLocaleTimeString("de-DE", { hour: "2-digit", minute: "2-digit" });
}

/** Nächste Viertelstunde */
function defaultDeparture() {
    const quarter = 15 * 60 * 1000;
    return Math.ceil(Date.now() / quarter) * quarter;
}

/** ms -> "YYYY-MM-DDTHH:MM" in Ortszeit (Format von input[type=datetime-local]) */
function toLocalInputValue(ms) {
    const d = new Date(ms);
    const pad = (n) => String(n).padStart(2, "0");
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function departureTime() {
    const value = byId("depart-at")?.value;
    const parsed = value ? new Date(value).getTime() : NaN;
    return Number.isNaN(parsed) ? Date.now() : parsed;
}

/** Fahrminuten bis Streckenkilometer km (gleichmäßig über die Gesamtdauer verteilt) */
function minutesAtKm(km) {
    const total = planner.routeKm.at(-1) || 0;
    return total && planner.result ? planner.result.durationMin * km / total : 0;
}

/** Halte + etwa alle 30 Fahrminuten ein Punkt dazwischen (höchstens 30 insgesamt) */
function weatherSamples() {
    const result = planner.result;
    if (!result?.geometry?.length || !planner.routeKm.length) return [];

    const totalKm = planner.routeKm.at(-1);
    const samples = stopPositions()
        .filter((p) => p.km != null)
        .map((p) => ({ kind: "stop", index: p.index, km: p.km }));

    const stepMin = Math.max(30, result.durationMin / 12);
    for (let minutes = stepMin; minutes < result.durationMin - stepMin / 2; minutes += stepMin) {
        const km = totalKm * minutes / result.durationMin;
        if (samples.some((s) => Math.abs(s.km - km) < 5)) continue;
        samples.push({ kind: "along", km });
    }

    const departure = departureTime();
    return samples.slice(0, 30).map((sample) => {
        const [lat, lng] = pointAtKm(sample.km);
        return { ...sample, lat, lng, at: departure + minutesAtKm(sample.km) * 60000 };
    });
}

function scheduleWeather() {
    if (!byId("weather-info")) return;
    window.clearTimeout(planner.weather.timer);
    planner.weather.timer = window.setTimeout(loadWeather, 600);
}

async function loadWeather() {
    const seq = ++planner.weather.seq;
    const samples = weatherSamples();
    if (!samples.length) {
        planner.weather.points = [];
        renderWeather();
        return;
    }

    // Weiter als 16 Tage voraus gibt es keine Vorhersage; gar nicht erst fragen
    const daysAhead = (samples[0].at - Date.now()) / 86400000;
    if (daysAhead > WEATHER_MAX_DAYS - 1) {
        planner.weather.points = [];
        renderWeather(`🗓 Wettervorhersage gibt es erst ca. ${WEATHER_MAX_DAYS} Tage vor der Abfahrt.`);
        return;
    }

    try {
        const forecast = await fetchJson("/api/weather", {
            method: "POST",
            body: JSON.stringify({
                points: samples.map((s) => ({ lat: s.lat, lng: s.lng, time: Math.round(s.at / 1000) }))
            })
        });
        if (seq !== planner.weather.seq) return;
        planner.weather.points = samples.map((s, i) => ({ ...s, weather: forecast[i] }));
        renderWeather();
    } catch (error) {
        if (seq !== planner.weather.seq) return;
        planner.weather.points = [];
        renderWeather(`Wetter nicht verfügbar: ${error.message}`);
    }
}

function weatherShort(w) {
    if (!w?.available) return "";
    const parts = [`${weatherInfo(w.weatherCode).icon} ${Math.round(w.temperature)} °C`];
    if (w.precipitationProbability != null) parts.push(`${w.precipitationProbability} % Regen`);
    return parts.join(" · ");
}

function renderWeather(message = "") {
    const info = byId("weather-info");
    const stat = byId("map-weather");
    if (!info) return;

    planner.weather.layer?.remove();
    planner.weather.layer = null;

    const points = planner.weather.points.filter((p) => p.weather?.available);
    if (!points.length) {
        info.hidden = !message;
        info.className = "poi-info";
        info.textContent = message;
        if (stat) stat.textContent = "-";
        renderTripCard();
        return;
    }

    // Kleine Wetter-Marker zwischen den Halten (die Halte zeigen ihr Wetter in der Unterwegs-Karte)
    if (planner.map) {
        planner.weather.layer = L.layerGroup(points.filter((p) => p.kind === "along").map((p) => {
            const w = p.weather;
            const icon = L.divIcon({
                className: "",
                html: `<div class="weather-marker">${weatherInfo(w.weatherCode).icon}<span>${Math.round(w.temperature)}°</span></div>`,
                iconSize: [54, 24],
                iconAnchor: [27, 12]
            });
            const tip = `ca. ${formatClock(p.at)} · km ${toFixedNumber(p.km, 0)}<br>${weatherInfo(w.weatherCode).text}, `
                + `${toFixedNumber(w.temperature)} °C<br>Regen ${w.precipitationProbability ?? "?"} %`
                + (w.windGusts != null ? `, Böen ${Math.round(w.windGusts)} km/h` : "");
            return L.marker([p.lat, p.lng], { icon, keyboard: false }).bindTooltip(tip, { direction: "top" });
        })).addTo(planner.map);
    }

    const temps = points.map((p) => p.weather.temperature);
    const min = Math.round(Math.min(...temps));
    const max = Math.round(Math.max(...temps));
    const rainy = points.find((p) => (p.weather.precipitationProbability ?? 0) >= 50);
    const wettest = points.reduce((a, b) => ((b.weather.precipitationProbability ?? 0) > (a.weather.precipitationProbability ?? 0) ? b : a));
    const gusty = points.reduce((a, b) => ((b.weather.windGusts ?? 0) > (a.weather.windGusts ?? 0) ? b : a));
    const coldest = points.reduce((a, b) => (b.weather.temperature < a.weather.temperature ? b : a));

    const warnings = [];
    if (rainy) {
        warnings.push(`🌧 Regen wahrscheinlich (${rainy.weather.precipitationProbability} %) ab ca. ${formatClock(rainy.at)} bei km ${toFixedNumber(rainy.km, 0)}.`);
    }
    if ((gusty.weather.windGusts ?? 0) >= 60) {
        warnings.push(`💨 Sturmböen bis ${Math.round(gusty.weather.windGusts)} km/h um ${formatClock(gusty.at)}.`);
    }
    if (coldest.weather.temperature <= 3) {
        warnings.push(`❄ Glättegefahr: nur ${toFixedNumber(coldest.weather.temperature)} °C um ${formatClock(coldest.at)}.`);
    }

    const range = min === max ? `${min} °C` : `${min}–${max} °C`;
    if (stat) {
        stat.textContent = `${weatherInfo(wettest.weather.weatherCode).icon} ${range}`;
        stat.title = rainy ? "Regen wahrscheinlich" : "Unterwegs trocken";
    }
    info.hidden = false;
    info.className = warnings.length ? "poi-info warn" : "poi-info";
    info.textContent = warnings.length
        ? warnings.join(" ")
        : `Unterwegs ${range}, Regenrisiko höchstens ${wettest.weather.precipitationProbability ?? 0} %. Gute Fahrt!`;
    renderTripCard();
}

// ---------- Streckenoptionen (Autobahn / Maut) ----------

/**
 * Optionen für /api/routing/calculate. departAt (Tag der Fahrt) und noiseDb (Standgeräusch des
 * Hauptmotorrads, setzt map-extras.js in planner.bike) entscheiden über saisonale Sperren.
 */
function routingOptions() {
    const depart = byId("depart-at") ? departureTime() : Date.now();
    return {
        avoidMotorways: byId("avoid-motorway")?.checked ?? false,
        avoidTolls: byId("avoid-toll")?.checked ?? false,
        curvy: byId("curvy")?.checked ?? false,
        seasonal: byId("seasonal")?.checked ?? true,
        departAt: Number.isFinite(depart) ? depart : Date.now(),
        noiseDb: planner.bike?.noiseDb ?? null
    };
}

function restoreRoutingOptions() {
    try {
        const saved = JSON.parse(localStorage.getItem(ROUTE_OPTIONS_KEY) || "{}");
        if (byId("avoid-motorway")) byId("avoid-motorway").checked = Boolean(saved.avoidMotorways);
        if (byId("avoid-toll")) byId("avoid-toll").checked = Boolean(saved.avoidTolls);
        if (byId("curvy")) byId("curvy").checked = Boolean(saved.curvy);
        if (byId("seasonal")) byId("seasonal").checked = saved.seasonal !== false;
    } catch {
        // ohne gespeicherte Einstellung einfach mit allem rechnen
    }
}

function saveRoutingOptions() {
    try {
        const { avoidMotorways, avoidTolls, curvy, seasonal } = routingOptions();
        localStorage.setItem(ROUTE_OPTIONS_KEY, JSON.stringify({ avoidMotorways, avoidTolls, curvy, seasonal }));
    } catch {
        // nicht schlimm, gilt dann nur für diese Sitzung
    }
}

// Nicht immer gibt es einen Weg ganz ohne Autobahn/Maut (z.B. Tunnel, Grenzuebergaenge)
function renderRouteOptionsInfo() {
    const info = byId("route-options-info");
    if (!info) return;

    const result = planner.result;
    const options = routingOptions();
    const missed = [];
    if (result && options.avoidMotorways && result.hasMotorway) missed.push("Autobahn");
    if (result && options.avoidTolls && result.hasToll) missed.push("Mautstrecke");

    const lines = [];
    if (missed.length) lines.push(`⚠ Ließ sich nicht ganz vermeiden: ${missed.join(" und ")} auf der Route.`);
    // Valhalla liefert Alternativrouten nur ohne Zwischenstopps
    if (result && options.curvy && planner.stops.filter(hasCoords).length > 2) {
        lines.push("〰 Mit Zwischenstopps werden nur Autobahnen gemieden. Für die kurvigste Variante Start und Ziel ohne Stopps planen oder eine Rundtour erzeugen.");
    }
    // Saisonale Sperren (Wintersperre, Lärm-Fahrverbot) am geplanten Fahrtag
    (result?.closures || []).forEach((closure) => {
        const what = closure.kind === "NOISE" ? "🔇" : "❄";
        if (closure.avoided) {
            lines.push(`${what} ${closure.name} umfahren: ${closure.note} (${closure.season}).`);
        } else if (closure.noiseUnknown) {
            lines.push(`${what} ${closure.name}: ${closure.note}. Trag im Profil das Standgeräusch deines Motorrads ein, dann umfährt Motograph das bei Bedarf.`);
        } else if (closure.onRoute) {
            lines.push(`⚠ ${closure.name} ist am Fahrtag voraussichtlich gesperrt (${closure.note}, ${closure.season}) – ließ sich nicht umfahren.`);
        }
    });

    info.hidden = lines.length === 0;
    info.textContent = lines.join(" ");
}

function haversineKm(lat1, lng1, lat2, lng2) {
    const toRad = Math.PI / 180;
    const dLat = (lat2 - lat1) * toRad;
    const dLng = (lng2 - lng1) * toRad;
    const a = Math.sin(dLat / 2) ** 2 + Math.cos(lat1 * toRad) * Math.cos(lat2 * toRad) * Math.sin(dLng / 2) ** 2;
    return 6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

/** geometry = [[lng, lat], ...] -> Streckenkilometer je Punkt */
function cumulativeKm(geometry) {
    const km = geometry.length ? [0] : [];
    for (let i = 1; i < geometry.length; i++) {
        const [lng1, lat1] = geometry[i - 1];
        const [lng2, lat2] = geometry[i];
        km.push(km[i - 1] + haversineKm(lat1, lng1, lat2, lng2));
    }
    return km;
}

/** Position bei Streckenkilometer km -> [lat, lng] */
function pointAtKm(km) {
    const geometry = planner.result?.geometry;
    const cumulative = planner.routeKm;
    if (!geometry?.length) return null;

    let i = cumulative.findIndex((value) => value >= km);
    if (i <= 0) i = i === 0 ? 0 : cumulative.length - 1;
    if (i === 0) return [geometry[0][1], geometry[0][0]];

    const span = cumulative[i] - cumulative[i - 1] || 1;
    const t = (km - cumulative[i - 1]) / span;
    const [lng1, lat1] = geometry[i - 1];
    const [lng2, lat2] = geometry[i];
    return [lat1 + (lat2 - lat1) * t, lng1 + (lng2 - lng1) * t];
}

// ---------- Höhenprofil ----------

function renderElevationProfile() {
    const panel = byId("elevation-panel");
    const svg = byId("elevation-svg");
    if (!panel || !svg) return;

    const profile = planner.result?.elevationProfile || [];
    if (profile.length < 2) {
        panel.hidden = true;
        hideElevationHover();
        return;
    }

    const heights = profile.map(([, ele]) => ele);
    const minEle = Math.min(...heights);
    const maxEle = Math.max(...heights);
    const totalKm = profile[profile.length - 1][0] || 1;
    // etwas Luft ober- und unterhalb, flache Strecken nicht kuenstlich aufblasen
    const pad = Math.max(30, (maxEle - minEle) * 0.12);
    const low = Math.max(0, minEle - pad);
    const high = maxEle + pad;

    const width = 1000;
    const height = 200;
    const x = (km) => (km / totalKm) * width;
    const y = (ele) => height - ((ele - low) / (high - low)) * height;

    const line = profile.map(([km, ele], i) => `${i ? "L" : "M"}${x(km).toFixed(1)} ${y(ele).toFixed(1)}`).join(" ");
    svg.setAttribute("viewBox", `0 0 ${width} ${height}`);
    svg.innerHTML = `
        <defs>
            <linearGradient id="elevation-fill" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0%" stop-color="#f97316" stop-opacity="0.55"/>
                <stop offset="100%" stop-color="#f97316" stop-opacity="0.04"/>
            </linearGradient>
        </defs>
        <path d="${line} L${width} ${height} L0 ${height} Z" fill="url(#elevation-fill)"/>
        <path d="${line}" fill="none" stroke="#fb923c" stroke-width="2.5" vector-effect="non-scaling-stroke"/>
    `;

    const result = planner.result;
    byId("elevation-summary").textContent =
        `↑ ${toFixedNumber(result.elevationGain, 0)} hm  ↓ ${toFixedNumber(result.elevationLoss || 0, 0)} hm  ·  ${Math.round(minEle)}–${Math.round(maxEle)} m`;
    panel.hidden = false;
}

function hideElevationHover() {
    byId("elevation-cursor")?.setAttribute("hidden", "");
    byId("elevation-tip")?.setAttribute("hidden", "");
    planner.hoverMarker?.remove();
    planner.hoverMarker = null;
}

function wireElevationPanel() {
    const chart = byId("elevation-chart");
    if (!chart) return;

    byId("elevation-toggle").addEventListener("click", () => {
        byId("elevation-panel").classList.toggle("collapsed");
    });

    chart.addEventListener("pointermove", (event) => {
        const profile = planner.result?.elevationProfile;
        if (!profile?.length) return;

        const rect = chart.getBoundingClientRect();
        const ratio = Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width));
        const km = ratio * profile[profile.length - 1][0];
        const nearest = profile.reduce((best, p) => (Math.abs(p[0] - km) < Math.abs(best[0] - km) ? p : best));

        const cursor = byId("elevation-cursor");
        const tip = byId("elevation-tip");
        cursor.hidden = false;
        tip.hidden = false;
        cursor.style.left = `${ratio * 100}%`;
        tip.style.left = `${Math.min(Math.max(ratio * 100, 8), 92)}%`;
        tip.textContent = `km ${toFixedNumber(km)} · ${Math.round(nearest[1])} m`;

        const position = pointAtKm(km);
        if (!position || !planner.map) return;
        if (!planner.hoverMarker) {
            planner.hoverMarker = L.circleMarker(position, {
                radius: 7, color: "#fff", weight: 3, fillColor: "#f97316", fillOpacity: 1, interactive: false
            }).addTo(planner.map);
        } else {
            planner.hoverMarker.setLatLng(position);
        }
    });
    chart.addEventListener("pointerleave", hideElevationHover);
}

// ---------- Tankstellen, Raststätten & Rastplätze ----------

const POI_SVG = {
    // Zapfsäule
    fuel: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M5 3h8a1 1 0 0 1 1 1v7h1a2 2 0 0 1 2 2v4a1 1 0 0 0 2 0V9.4l-2.7-2.7 1.4-1.4 3 3c.2.2.3.4.3.7V17a3 3 0 0 1-6 0v-4h-1v8H4V4a1 1 0 0 1 1-1zm1 2v5h6V5H6z"/></svg>',
    // Tasse
    services: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M4 8h13v5a6 6 0 0 1-6 6H10a6 6 0 0 1-6-6V8zm13 1h1.5a2.5 2.5 0 0 1 0 5H17v-2h1.5a.5.5 0 0 0 0-1H17V9zM3 20h16v2H3v-2zM8 2c1 1.2 1 2.3 0 3.5M12 2c1 1.2 1 2.3 0 3.5" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"/></svg>',
    // P
    rest_area: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M7 3h6.5a5.5 5.5 0 0 1 0 11H10v7H7V3zm3 3v5h3.5a2.5 2.5 0 0 0 0-5H10z"/></svg>'
};

const POI_STYLE = {
    fuel: { name: "Tankstelle", plural: "Tankstellen" },
    services: { name: "Raststätte", plural: "Raststätten" },
    rest_area: { name: "Rastplatz", plural: "Rastplätze" }
};

// Darunter wäre der Ausschnitt zu groß für eine Overpass-Abfrage
const AREA_POI_MIN_ZOOM = 11;
// So viele Einträge zeigt die Liste ohne Route (nach Entfernung zur Kartenmitte)
const AREA_POI_LIST_MAX = 15;

function poiTitle(poi) {
    return poi.name || poi.brand || POI_STYLE[poi.type]?.name || "Halt";
}

function poiKey(poi) {
    return `${poi.type}:${poi.lat.toFixed(5)}:${poi.lng.toFixed(5)}`;
}

function poiIcon(poi) {
    const closed = poi.openNow === false ? " closed" : "";
    const label = poi.brand || poi.name;
    return L.divIcon({
        className: "poi-icon",
        html: `<div class="poi-pin ${poi.type}${closed}">${POI_SVG[poi.type] || ""}</div>`
            + (label ? `<span class="poi-pin__label">${escapeHtml(label)}</span>` : ""),
        iconSize: [28, 28],
        iconAnchor: [14, 14]
    });
}

function poiVisible(poi) {
    const typeOn = poi.type === "fuel" ? byId("poi-fuel").checked : byId("poi-rest").checked;
    if (!typeOn) return false;
    // "Nur geöffnet": unbekannte Öffnungszeiten nicht ausblenden, die meisten Tankstellen haben keine Angabe
    return !(byId("poi-open")?.checked && poi.openNow === false);
}

function poiStatusHtml(poi) {
    if (poi.openNow === true) {
        return `<span class="poi-status open">● ${poi.openingHours === "24/7" ? "24 h geöffnet" : "Jetzt geöffnet"}</span>`;
    }
    if (poi.openNow === false) return '<span class="poi-status closed">● Jetzt geschlossen</span>';
    return "";
}

function poiRouteText(poi) {
    if (poi.km == null) return "";
    const off = poi.offKm ?? 0;
    const side = off < 0.15 ? "direkt an der Strecke" : `${formatDriveDistance(off)} neben der Strecke`;
    return `km ${toFixedNumber(poi.km, 0)} · ${side}`;
}

function poiChips(values, cls) {
    return (values || []).length
        ? `<div class="poi-chips">${values.map((v) => `<span class="${cls}">${escapeHtml(v)}</span>`).join("")}</div>`
        : "";
}

function poiPopupHtml(poi) {
    const title = poiTitle(poi);
    const typeName = POI_STYLE[poi.type]?.name || "";
    const brand = poi.brand && poi.brand !== title ? ` · ${escapeHtml(poi.brand)}` : "";
    const hours = poi.openingHours && poi.openingHours !== "24/7"
        ? `<div class="poi-popup__hours">🕘 ${escapeHtml(poi.openingHours)}</div>` : "";
    const route = poiRouteText(poi);
    const canAdd = !drive.active && planner.stops.filter(hasCoords).length >= 1;
    return `<div class="poi-popup">
        <strong>${escapeHtml(title)}</strong>
        <small>${typeName}${brand}</small>
        ${poiStatusHtml(poi)}
        ${hours}
        ${poiChips(poi.fuels, "poi-chip fuel")}
        ${poiChips(poi.features, "poi-chip")}
        ${route ? `<div class="poi-popup__route">${route}</div>` : ""}
        ${canAdd ? '<button type="button" class="poi-popup__add" data-poi-add>➕ Als Zwischenstopp</button>' : ""}
    </div>`;
}

function renderPois() {
    if (!planner.map) return;
    if (!planner.poiLayer) planner.poiLayer = L.layerGroup().addTo(planner.map);
    planner.poiLayer.clearLayers();
    planner.poiMarkers = new Map();

    const info = byId("poi-info");
    const list = byId("poi-list");
    const alongRoute = Boolean(planner.result);
    const data = alongRoute ? planner.poiResult : planner.areaPois.result;
    if (list) list.innerHTML = "";
    if (!data) return;

    if (!data.available) {
        info.hidden = false;
        info.className = "poi-info warn";
        info.innerHTML = 'OpenStreetMap-Server gerade ausgelastet. <button type="button" class="link-btn" id="poi-retry">Erneut versuchen</button>';
        byId("poi-retry").addEventListener("click", () => (alongRoute ? loadPois(true) : loadAreaPois(true)));
        return;
    }

    const visible = data.pois.filter(poiVisible);
    visible.forEach((poi) => {
        const marker = L.marker([poi.lat, poi.lng], { icon: poiIcon(poi), keyboard: false })
            .bindTooltip(poiTitle(poi), { direction: "top", offset: [0, -14] })
            .bindPopup(() => poiPopupHtml(poi), { className: "poi-popup-wrap", maxWidth: 260, offset: [0, -8] })
            .on("popupopen", (event) => {
                event.popup.getElement()?.querySelector("[data-poi-add]")?.addEventListener("click", () => {
                    planner.map.closePopup();
                    addPoiAsStop(poi);
                });
            })
            .addTo(planner.poiLayer);
        planner.poiMarkers.set(poiKey(poi), marker);
    });
    renderPoiList(visible, alongRoute);
    updateDrivePois();

    const count = (...types) => data.pois.filter((p) => types.includes(p.type)).length;
    const fuelCount = count("fuel");
    const restCount = count("services", "rest_area");
    const openCount = data.pois.filter((p) => p.type === "fuel" && p.openNow === true).length;
    const openText = openCount ? ` (${openCount} jetzt offen)` : "";

    info.hidden = false;
    if (!alongRoute) {
        info.className = "poi-info";
        info.textContent = `${fuelCount} Tankstellen${openText} · ${restCount} Raststätten/Rastplätze im Kartenausschnitt`;
        return;
    }

    const gap = data.longestFuelGap;
    const parts = `${fuelCount} Tankstellen${openText} · ${restCount} Raststätten/Rastplätze`;
    if (gap && gap.lengthKm >= 150) {
        info.className = "poi-info warn";
        info.textContent = `⚠ Zwischen km ${Math.round(gap.fromKm)} und km ${Math.round(gap.toKm)} keine Tankstelle (${Math.round(gap.lengthKm)} km) – vorher volltanken! · ${parts}`;
    } else {
        info.className = "poi-info";
        info.textContent = `${parts} entlang der Route${gap ? ` · max. ${Math.round(gap.lengthKm)} km ohne Tankstelle` : ""}`;
    }
}

/** Liste unter den Schaltern: entlang der Route nach km, sonst die nächsten zur Kartenmitte */
function renderPoiList(pois, alongRoute) {
    const list = byId("poi-list");
    if (!list) return;

    let items = pois;
    if (!alongRoute) {
        const center = planner.map.getCenter();
        items = pois
            .map((poi) => ({ ...poi, distKm: haversineKm(center.lat, center.lng, poi.lat, poi.lng) }))
            .sort((a, b) => a.distKm - b.distKm)
            .slice(0, AREA_POI_LIST_MAX);
    }
    list.hidden = items.length === 0;

    list.innerHTML = items.map((poi) => {
        const where = alongRoute ? `km ${toFixedNumber(poi.km, 0)}` : formatDriveDistance(poi.distKm);
        const status = poi.openNow === true ? '<i class="open">offen</i>' : poi.openNow === false ? '<i class="closed">zu</i>' : "";
        const detail = [poi.brand && poi.brand !== poiTitle(poi) ? poi.brand : "", (poi.fuels || []).join(", ")]
            .filter(Boolean).join(" · ");
        return `<li><button type="button" class="poi-row" data-poi="${escapeHtml(poiKey(poi))}">
            <span class="poi-pin ${poi.type}${poi.openNow === false ? " closed" : ""}">${POI_SVG[poi.type] || ""}</span>
            <span class="poi-row__text"><b>${escapeHtml(poiTitle(poi))}</b>${detail ? `<small>${escapeHtml(detail)}</small>` : ""}</span>
            <span class="poi-row__where">${where}${status}</span>
        </button></li>`;
    }).join("");

    list.querySelectorAll("[data-poi]").forEach((button) => button.addEventListener("click", () => {
        const marker = planner.poiMarkers.get(button.dataset.poi);
        if (!marker) return;
        planner.map.setView(marker.getLatLng(), Math.max(planner.map.getZoom(), 15));
        marker.openPopup();
        // Auf dem Handy liegt die Liste unter der Karte -> zur Karte springen
        if (window.matchMedia("(max-width: 900px)").matches) byId("tour-map")?.scrollIntoView({ behavior: "smooth", block: "center" });
    }));
}

/** Index des Routenpunkts, der (lat, lng) am nächsten liegt, ab Index from (vorwärts, wichtig bei Rundtouren) */
function nearestRouteIndex(geometry, lat, lng, from = 0) {
    let best = Infinity;
    let bestIndex = from;
    for (let i = from; i < geometry.length; i++) {
        const d = haversineKm(lat, lng, geometry[i][1], geometry[i][0]);
        if (d < best) {
            best = d;
            bestIndex = i;
        }
    }
    return bestIndex;
}

/** Tankstelle/Raststätte an der passenden Stelle der Route als Zwischenstopp einfügen */
function addPoiAsStop(poi) {
    const stop = { ...newStop(poiTitle(poi)), lat: poi.lat, lng: poi.lng };
    const stops = planner.stops;
    const geometry = planner.result?.geometry;
    let index = Math.max(1, stops.length - 1); // ohne Route: vor das Ziel

    if (geometry?.length && poi.km != null) {
        const poiIndex = nearestRouteIndex(geometry, poi.lat, poi.lng);
        let from = 0;
        for (let i = 0; i < stops.length; i++) {
            if (!hasCoords(stops[i])) continue;
            from = nearestRouteIndex(geometry, stops[i].lat, stops[i].lng, from);
            if (i > 0 && from >= poiIndex) {
                index = i;
                break;
            }
        }
    }

    stops.splice(index, 0, stop);
    renderStops();
    refreshMarkers();
    scheduleRouting(false);
    setStatus(`${poiTitle(poi)} als Zwischenstopp eingefügt.`, "ok");
}

// ---------- Tankstellen & Raststätten in der Fahreransicht ----------

/** POIs auf die Navigationsroute legen (km entlang der Fahrt, auch nach Neuberechnung) */
function updateDrivePois() {
    if (!drive.active || !drive.route) return;
    const pois = (planner.poiResult?.available && planner.poiResult.pois) || [];
    const last = drive.route.geometry.length - 1;
    drive.pois = pois
        .map((poi) => {
            const hit = projectOnLine(drive.route, poi.lat, poi.lng, 0, last);
            return { ...poi, km: hit.km, offKm: hit.offKm };
        })
        .filter((poi) => poi.offKm <= 2)
        .sort((a, b) => a.km - b.km);
}

function renderDrivePois() {
    const box = byId("drive-pois");
    if (!box) return;
    const progress = drive.progressKm || 0;
    const ahead = (types) => (drive.pois || []).find((poi) => types.includes(poi.type) && poi.km > progress + 0.2
        && poi.openNow !== false);
    const fuel = ahead(["fuel"]);
    const rest = ahead(["services", "rest_area"]);
    const chip = (poi) => `<span class="drive-poi"><span class="poi-pin ${poi.type}">${POI_SVG[poi.type]}</span>`
        + `<b>${formatDriveDistance(poi.km - progress)}</b> ${escapeHtml(poi.brand || poi.name || POI_STYLE[poi.type].name)}</span>`;

    const html = [fuel, rest].filter(Boolean).map(chip).join("");
    box.hidden = !html || drive.arrived;
    if (box.innerHTML !== html) box.innerHTML = html;
}

async function loadPois(force = false) {
    const info = byId("poi-info");
    if (!info) return;

    cancelPoiRequests();
    const seq = planner.poiSeq;
    const geometry = planner.result?.geometry;
    planner.poiResult = null;
    renderPois();

    if (!geometry?.length) {
        loadAreaPois();
        return;
    }

    const wanted = ["poi-fuel", "poi-rest"].some((id) => byId(id).checked);
    if (!wanted && !force) {
        info.hidden = true;
        return;
    }

    info.hidden = false;
    info.className = "poi-info";
    info.textContent = "Suche Tankstellen und Raststätten entlang der Route...";

    planner.poiAbort = new AbortController();
    try {
        const result = await fetchJson("/api/routing/pois", {
            method: "POST",
            body: JSON.stringify({ geometry }),
            signal: planner.poiAbort.signal
        });
        if (seq !== planner.poiSeq) return;
        planner.poiResult = result;
    } catch (error) {
        if (seq !== planner.poiSeq) return;
        planner.poiResult = { available: false, pois: [] };
    }
    renderPois();
    motoEmit("pois-loaded");
}

// Laufende POI-Abfragen abbrechen. Wichtig: Der Browser haelt nur ~6 Verbindungen pro Server offen;
// haengende Overpass-Abfragen wuerden sonst die Routenberechnung blockieren.
function cancelPoiRequests() {
    planner.poiSeq++;
    planner.poiAbort?.abort();
    planner.poiAbort = null;

    const area = planner.areaPois;
    area.seq++;
    area.abort?.abort();
    area.abort = null;
    area.pendingBounds = null;
}

// Auf ein 0,05°-Raster runden: fast gleiche Ausschnitte ergeben dieselbe Abfrage, dann greift der Server-Cache
function snapBounds(bounds) {
    const step = 0.05;
    const down = (value) => Math.floor(value / step) * step;
    const up = (value) => Math.ceil(value / step) * step;
    return L.latLngBounds(
        [down(bounds.getSouth()), down(bounds.getWest())],
        [up(bounds.getNorth()), up(bounds.getEast())]
    );
}

function scheduleAreaPois() {
    window.clearTimeout(planner.areaPois.timer);
    planner.areaPois.timer = window.setTimeout(() => loadAreaPois(), 600);
}

async function loadAreaPois(force = false) {
    const info = byId("poi-info");
    const area = planner.areaPois;
    if (!planner.map || !info || planner.result) return;

    if (!byId("poi-fuel").checked && !byId("poi-rest").checked) {
        renderPois();
        info.hidden = true;
        return;
    }

    if (planner.map.getZoom() < AREA_POI_MIN_ZOOM) {
        cancelPoiRequests();
        area.result = null;
        area.bounds = null;
        renderPois();
        info.hidden = false;
        info.className = "poi-info";
        info.textContent = "Näher heranzoomen, um Tankstellen und Raststätten zu sehen.";
        return;
    }

    // Etwas mehr als sichtbar laden, damit nicht jedes kleine Verschieben eine neue Abfrage ausloest
    const view = planner.map.getBounds();
    if (!force && area.result?.available && area.bounds?.contains(view)) {
        renderPois();
        return;
    }

    // Laeuft schon eine Abfrage, die den Ausschnitt abdeckt? Dann nicht noch eine starten
    if (!force && area.pendingBounds?.contains(view)) return;

    cancelPoiRequests();
    const bounds = snapBounds(view.pad(0.25));
    const seq = area.seq;
    area.pendingBounds = bounds;
    area.abort = new AbortController();
    info.hidden = false;
    info.className = "poi-info";
    info.textContent = "Suche Tankstellen und Raststätten im Kartenausschnitt...";

    try {
        const result = await fetchJson("/api/routing/pois/area", {
            method: "POST",
            body: JSON.stringify({
                south: bounds.getSouth(),
                west: bounds.getWest(),
                north: bounds.getNorth(),
                east: bounds.getEast()
            }),
            signal: area.abort.signal
        });
        if (seq !== area.seq) return;
        area.result = result;
        area.bounds = result.available ? bounds : null;
    } catch {
        if (seq !== area.seq) return;
        area.result = { available: false, pois: [] };
        area.bounds = null;
    }
    area.pendingBounds = null;
    area.abort = null;
    if (!planner.result) renderPois();
}

// ---------- Unterwegs: Standort & Halte ----------

/** Nächster Routenpunkt ab Index from: Streckenkilometer und Abstand zur Route */
function nearestOnRoute(lat, lng, from = 0) {
    const geometry = planner.result?.geometry || [];
    let best = Infinity;
    let bestIndex = -1;
    for (let i = from; i < geometry.length; i++) {
        const distance = haversineKm(lat, lng, geometry[i][1], geometry[i][0]);
        if (distance < best) {
            best = distance;
            bestIndex = i;
        }
    }
    return { index: bestIndex, km: bestIndex >= 0 ? planner.routeKm[bestIndex] : null, offKm: best };
}

// Halte der Reihe nach auf die Strecke legen (vorwaerts suchen, damit bei Rundtouren das Ziel nicht bei km 0 landet)
function stopPositions() {
    const hasRoute = Boolean(planner.result?.geometry?.length);
    let from = 0;
    return planner.stops
        .map((stop, index) => ({ stop, index }))
        .filter(({ stop }) => hasCoords(stop))
        .map((entry) => {
            if (!hasRoute) return { ...entry, km: null };
            const hit = nearestOnRoute(entry.stop.lat, entry.stop.lng, from);
            from = Math.max(hit.index, 0);
            return { ...entry, km: hit.km };
        });
}

function renderTripCard() {
    const list = byId("trip-stops");
    if (!list) return;

    const live = planner.live;
    const total = planner.stops.length;
    const positions = stopPositions();
    const routeKmTotal = planner.routeKm.at(-1) || 0;
    const minutesAt = (km) => (routeKmTotal ? planner.result.durationMin * km / routeKmTotal : 0);

    // Wo auf der Route bin ich gerade? Mehr als 1 km daneben gilt als "abseits"
    let hereKm = null;
    if (live.lat != null && planner.result) {
        const hit = nearestOnRoute(live.lat, live.lng);
        if (hit.offKm <= 1) hereKm = hit.km;
    }
    const next = hereKm == null ? null : positions.find((p) => p.km != null && p.km > hereKm + 0.2);

    list.innerHTML = "";
    if (!positions.length) {
        const empty = document.createElement("li");
        empty.className = "trip-empty";
        empty.textContent = "Noch keine Halte gesetzt.";
        list.appendChild(empty);
    }

    positions.forEach((position) => {
        const { stop, index, km } = position;
        let detail = "";
        if (km != null && hereKm != null && km > hereKm + 0.2) {
            detail = `noch ${toFixedNumber(km - hereKm)} km · ${formatDuration(minutesAt(km) - minutesAt(hereKm))}`;
        } else if (km != null && hereKm != null) {
            detail = "erreicht";
        } else if (km != null) {
            detail = km < 0.05 ? "Start" : `km ${toFixedNumber(km)} · ${formatDuration(minutesAt(km))}`;
        }
        if (hereKm == null && live.lat != null) {
            const air = haversineKm(live.lat, live.lng, stop.lat, stop.lng);
            detail += `${detail ? " · " : ""}${toFixedNumber(air)} km Luftlinie`;
        }

        const item = document.createElement("li");
        item.className = `trip-stop ${stopRole(index, total)}`;
        if (position === next) item.classList.add("next");
        if (detail === "erreicht") item.classList.add("done");
        item.innerHTML = `<span class="stop-badge">${String.fromCharCode(65 + index)}</span><div><strong></strong><span class="trip-detail"></span><span class="trip-weather"></span></div>`;
        item.querySelector("strong").textContent = shortLabel(stop.label || "Punkt");
        item.querySelector(".trip-detail").textContent = detail;
        const stopWeather = planner.weather.points.find((p) => p.kind === "stop" && p.index === index);
        if (stopWeather?.weather?.available) {
            item.querySelector(".trip-weather").textContent = `${weatherShort(stopWeather.weather)} · an ca. ${formatClock(stopWeather.at)}`;
            item.querySelector(".trip-weather").title = weatherInfo(stopWeather.weather.weatherCode).text;
        }
        item.title = "Auf der Karte zeigen";
        item.addEventListener("click", () => planner.map?.setView([stop.lat, stop.lng], Math.max(planner.map.getZoom(), 13)));
        list.appendChild(item);
    });

    const hereName = byId("trip-here-name");
    const hereDetail = byId("trip-here-detail");
    if (live.lat == null) {
        hereName.textContent = live.error || (live.watchId != null ? "Wird ermittelt..." : "Noch nicht ermittelt");
        hereDetail.textContent = "";
    } else {
        hereName.textContent = live.name || `${live.lat.toFixed(4)}, ${live.lng.toFixed(4)}`;
        if (next) {
            hereDetail.textContent = `Nächster Halt ${String.fromCharCode(65 + next.index)} in ${toFixedNumber(next.km - hereKm)} km`;
        } else if (hereKm != null) {
            hereDetail.textContent = "Auf der Route";
        } else if (planner.result) {
            hereDetail.textContent = "Abseits der Route";
        } else {
            hereDetail.textContent = `Genauigkeit ± ${Math.round(live.accuracy)} m`;
        }
    }
    byId("trip-live").textContent = live.watchId != null ? "Stopp" : "Anzeigen";
}

function toggleLiveLocation() {
    const live = planner.live;
    if (live.watchId != null) {
        stopLiveLocation();
        return;
    }
    if (!navigator.geolocation) {
        live.error = "Vom Browser nicht unterstützt";
        renderTripCard();
        return;
    }

    live.error = null;
    live.watchId = navigator.geolocation.watchPosition(
        onLivePosition,
        (error) => {
            stopLiveLocation();
            live.error = error.code === error.PERMISSION_DENIED ? "Standortfreigabe verweigert" : "Standort nicht verfügbar";
            renderTripCard();
            if (drive.active) renderDrive();
        },
        { enableHighAccuracy: true, maximumAge: 10000, timeout: 20000 }
    );
    renderTripCard();
}

function stopLiveLocation() {
    const live = planner.live;
    if (live.watchId != null) navigator.geolocation.clearWatch(live.watchId);
    live.marker?.remove();
    live.circle?.remove();
    Object.assign(live, { watchId: null, lat: null, lng: null, accuracy: null, name: null, nameAt: null, marker: null, circle: null });
    renderTripCard();
}

async function onLivePosition(position) {
    const live = planner.live;
    const { latitude: lat, longitude: lng, accuracy } = position.coords;
    const firstFix = live.lat == null;
    Object.assign(live, { lat, lng, accuracy, error: null });
    reportPresence(lat, lng, position.coords);

    if (planner.map) {
        if (!live.marker) {
            live.circle = L.circle([lat, lng], { radius: accuracy, color: "#2563eb", weight: 1, fillOpacity: 0.12, interactive: false }).addTo(planner.map);
            live.marker = L.circleMarker([lat, lng], { radius: 7, color: "#fff", weight: 3, fillColor: "#2563eb", fillOpacity: 1 })
                .bindTooltip("Dein Standort", { direction: "top" })
                .addTo(planner.map);
        } else {
            live.marker.setLatLng([lat, lng]);
            live.circle.setLatLng([lat, lng]).setRadius(accuracy);
        }
        // Nur hinspringen, wenn noch nichts geplant ist
        if (firstFix && !planner.stops.some(hasCoords) && !drive.active) {
            planner.map.setView([lat, lng], Math.max(planner.map.getZoom(), 13));
        }
        // In der Fahreransicht zeigt der Navigationspfeil den Standort
        if (drive.active) {
            live.marker.remove();
            live.circle.remove();
        }
    }
    if (drive.active && !drive.simTimer) handleDrivePosition(position.coords, position.timestamp);
    renderTripCard();

    // Ortsnamen nur bei groesseren Bewegungen neu holen (Nominatim: max. 1 Anfrage pro Sekunde)
    if (!live.nameAt || haversineKm(live.nameAt.lat, live.nameAt.lng, lat, lng) > 0.5) {
        live.nameAt = { lat, lng };
        const name = await reverseGeocode(lat, lng);
        if (name && live.lat != null) {
            live.name = name;
            renderTripCard();
        }
    }
}

// War der Standort schon einmal freigegeben, gleich mitlaufen lassen (sonst erst auf Klick fragen)
function autoStartLiveLocation() {
    navigator.permissions?.query({ name: "geolocation" })
        .then((status) => {
            if (status.state === "granted" && planner.live.watchId == null) toggleLiveLocation();
        })
        .catch(() => {});
}

// ---------- Navigation (Fahreransicht wie bei Google Maps) ----------

const drive = {
    active: false,
    // { geometry, km, totalKm, durationMin, steps: [{..., km}], targets: [{lat, lng, label, km}] }
    route: null,
    progressKm: 0,
    progressIndex: 0,
    hasFix: false,
    shown: null,          // [lat, lng] des Navigationspfeils
    lastFix: null,        // { lat, lng, time }
    speedKmh: null,
    onRoute: true,
    follow: true,
    headingUp: true,
    heading: 0,           // fortlaufend (nicht auf 0-360 begrenzt), damit die Karte nicht einmal herumwirbelt
    offCount: 0,
    rerouting: false,
    lastRerouteAt: 0,
    generation: 0,
    announced: new Set(),
    arrived: false,
    muted: false,
    wakeLock: null,
    size: 0,
    view: { w: 0, h: 0 },
    mapOptions: null,
    layers: { done: null, casing: null, line: null, marker: null, exits: null },
    simTimer: null,
    simKm: 0
};

const DRIVE_PREFS_KEY = "motograph.drive";
const DRIVE_CENTER_Y = 0.68; // Fahrer sitzt im unteren Drittel, damit man mehr von der Strecke voraus sieht
const DRIVE_ZOOM = 17;

const DRIVE_SIGN_TEXT = {
    depart: "Losfahren",
    straight: "Geradeaus",
    "slight-right": "Leicht rechts",
    right: "Rechts abbiegen",
    "sharp-right": "Scharf rechts",
    "slight-left": "Leicht links",
    left: "Links abbiegen",
    "sharp-left": "Scharf links",
    uturn: "Wenden",
    roundabout: "Kreisverkehr",
    waypoint: "Zwischenstopp",
    arrive: "Ziel"
};

const DRIVE_SIGN_ANGLE = {
    depart: 0, straight: 0,
    "slight-right": 45, right: 90, "sharp-right": 135,
    "slight-left": -45, left: -90, "sharp-left": -135
};

function driveIconSvg(sign, exit) {
    const open = '<svg viewBox="0 0 48 48" fill="none" stroke="currentColor" stroke-width="5" stroke-linecap="round" stroke-linejoin="round">';
    if (sign === "arrive" || sign === "waypoint") {
        return `${open}<path d="M24 44S12 31.5 12 23a12 12 0 0 1 24 0c0 8.5-12 21-12 21z"/><circle cx="24" cy="23" r="3.5" fill="currentColor"/></svg>`;
    }
    if (sign === "uturn") {
        return `${open}<path d="M32 44V20a8 8 0 0 0-16 0v12"/><path d="M10 26l6 7 6-7"/></svg>`;
    }
    if (sign === "roundabout") {
        const label = exit ? `<text x="24" y="24.5" font-size="12" font-weight="800" text-anchor="middle" fill="currentColor" stroke="none">${Number(exit)}</text>` : "";
        return `${open}<circle cx="24" cy="20" r="10"/><path d="M24 44V30"/><path d="M31 13l7-7M32 6h6v6"/>${label}</svg>`;
    }

    // Stamm von unten, dann in Abbiegerichtung mit Pfeilspitze
    const angle = (DRIVE_SIGN_ANGLE[sign] ?? 0) * Math.PI / 180;
    const ex = 24 + 15 * Math.sin(angle);
    const ey = 22 - 15 * Math.cos(angle);
    const wing = (offset) => {
        const a = angle + Math.PI + offset;
        return `${(ex + 9 * Math.sin(a)).toFixed(1)} ${(ey - 9 * Math.cos(a)).toFixed(1)}`;
    };
    return `${open}<path d="M24 44V22L${ex.toFixed(1)} ${ey.toFixed(1)}"/><path d="M${wing(-0.65)}L${ex.toFixed(1)} ${ey.toFixed(1)}L${wing(0.65)}"/></svg>`;
}

function formatDriveDistance(km) {
    if (km < 0.995) {
        const meters = km * 1000;
        const step = meters < 300 ? 10 : 50;
        return `${Math.max(0, Math.round(meters / step) * step)} m`;
    }
    return `${(km < 10 ? km.toFixed(1) : Math.round(km).toString()).replace(".", ",")} km`;
}

function spokenDistance(km) {
    if (km < 0.95) {
        const meters = km * 1000;
        const step = meters < 200 ? 50 : 100;
        return `${Math.max(50, Math.round(meters / step) * step)} Metern`;
    }
    const rounded = Math.round(km * 2) / 2;
    return rounded === 1 ? "einem Kilometer" : `${String(rounded).replace(".", ",")} Kilometern`;
}

function lowerFirst(text) {
    return text ? text.charAt(0).toLowerCase() + text.slice(1) : "";
}

function bearingDeg(lat1, lng1, lat2, lng2) {
    const toRad = Math.PI / 180;
    const y = Math.sin((lng2 - lng1) * toRad) * Math.cos(lat2 * toRad);
    const x = Math.cos(lat1 * toRad) * Math.sin(lat2 * toRad)
        - Math.sin(lat1 * toRad) * Math.cos(lat2 * toRad) * Math.cos((lng2 - lng1) * toRad);
    return (Math.atan2(y, x) / toRad + 360) % 360;
}

/** Fortlaufenden Winkel auf kürzestem Weg Richtung Ziel (0-360) drehen */
function turnTowards(current, target) {
    const delta = ((target - current) % 360 + 540) % 360 - 180;
    return current + delta;
}

/** Erster Routenpunkt ab Index from, der dem Punkt am nächsten liegt */
function forwardNearest(route, lat, lng, from) {
    const geometry = route.geometry;
    let best = Infinity;
    let bestIndex = from;
    for (let i = from; i < geometry.length; i++) {
        const distance = haversineKm(lat, lng, geometry[i][1], geometry[i][0]);
        if (distance < best) {
            best = distance;
            bestIndex = i;
        }
        if (distance < 0.005) break; // Hinweise/Halte liegen praktisch auf der Linie
    }
    return { index: bestIndex, km: route.km[bestIndex] ?? 0 };
}

/** Position auf die Linie projizieren (Segmente from..to) -> Streckenkilometer, Abstand, Fusspunkt */
function projectOnLine(route, lat, lng, from, to) {
    const geometry = route.geometry;
    const kx = 111.32 * Math.cos(lat * Math.PI / 180);
    const ky = 110.574;
    let best = { offKm: Infinity, km: 0, index: 0, lat, lng };
    const last = Math.min(to, geometry.length - 2);

    for (let i = Math.max(0, from); i <= last; i++) {
        const [lngA, latA] = geometry[i];
        const [lngB, latB] = geometry[i + 1];
        const ax = (lngA - lng) * kx;
        const ay = (latA - lat) * ky;
        const dx = (lngB - lngA) * kx;
        const dy = (latB - latA) * ky;
        const len2 = dx * dx + dy * dy;
        const t = len2 ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len2)) : 0;
        const off = Math.hypot(ax + dx * t, ay + dy * t);
        if (off < best.offKm) {
            best = {
                offKm: off,
                index: i,
                km: route.km[i] + (route.km[i + 1] - route.km[i]) * t,
                lat: latA + (latB - latA) * t,
                lng: lngA + (lngB - lngA) * t
            };
        }
    }
    return best;
}

/** Punkt bei Streckenkilometer km -> [lat, lng] */
function pointAlong(route, km) {
    const { geometry, km: cumulative } = route;
    if (km <= 0) return [geometry[0][1], geometry[0][0]];
    if (km >= cumulative.at(-1)) return [geometry.at(-1)[1], geometry.at(-1)[0]];

    let lo = 0;
    let hi = cumulative.length - 1;
    while (hi - lo > 1) {
        const mid = (lo + hi) >> 1;
        if (cumulative[mid] <= km) lo = mid;
        else hi = mid;
    }
    const t = (km - cumulative[lo]) / ((cumulative[hi] - cumulative[lo]) || 1);
    return [geometry[lo][1] + (geometry[hi][1] - geometry[lo][1]) * t, geometry[lo][0] + (geometry[hi][0] - geometry[lo][0]) * t];
}

function prepareDriveRoute(result, targets) {
    const geometry = result.geometry;
    const km = cumulativeKm(geometry);
    const route = { geometry, km, totalKm: km.at(-1) || 0, durationMin: result.durationMin || 0, steps: [], targets: [] };

    // Hinweise und Halte der Reihe nach auf die Strecke legen (vorwaerts, wichtig bei Rundtouren)
    let from = 0;
    route.steps = (result.steps || []).map((step) => {
        const hit = forwardNearest(route, step.lat, step.lng, from);
        from = hit.index;
        return { ...step, km: hit.km };
    });
    from = 0;
    route.targets = targets.map((target) => {
        const hit = forwardNearest(route, target.lat, target.lng, from);
        from = hit.index;
        return { ...target, km: hit.km };
    });
    return route;
}

function loadDrivePrefs() {
    try {
        const saved = JSON.parse(localStorage.getItem(DRIVE_PREFS_KEY) || "{}");
        drive.muted = Boolean(saved.muted);
        drive.headingUp = saved.headingUp !== false;
    } catch {
        // Standard: Ansagen an, Fahrtrichtung oben
    }
}

function saveDrivePrefs() {
    try {
        localStorage.setItem(DRIVE_PREFS_KEY, JSON.stringify({ muted: drive.muted, headingUp: drive.headingUp }));
    } catch {
        // gilt dann nur für diese Fahrt
    }
}

function speak(text) {
    if (drive.muted || !text || !("speechSynthesis" in window)) return;
    const utterance = new SpeechSynthesisUtterance(text);
    utterance.lang = "de-DE";
    utterance.rate = 1.05;
    const voice = window.speechSynthesis.getVoices().find((v) => v.lang?.toLowerCase().startsWith("de"));
    if (voice) utterance.voice = voice;
    window.speechSynthesis.cancel();
    window.speechSynthesis.speak(utterance);
}

async function requestWakeLock() {
    try {
        drive.wakeLock = await navigator.wakeLock?.request("screen");
    } catch {
        // z.B. Akku-Sparmodus; dann geht das Display eben aus
    }
}

/** Kartenfläche so groß machen, dass sie gedreht den ganzen Bildschirm abdeckt */
function sizeDriveMap() {
    const container = byId("tour-map");
    const host = container.parentElement;
    const w = host.clientWidth;
    const h = host.clientHeight;
    const radius = Math.hypot(w / 2, h * Math.max(DRIVE_CENTER_Y, 1 - DRIVE_CENTER_Y));
    drive.size = Math.ceil(radius * 2) + 32;
    drive.view = { w, h };
    container.style.setProperty("--drive-size", `${drive.size}px`);
    planner.map.invalidateSize({ pan: false });
}

function applyDriveRotation() {
    const rotated = drive.headingUp && drive.follow;
    // "Norden oben" auf das nächste Vielfache von 360 setzen, damit die Drehung kurz bleibt
    const value = rotated ? -drive.heading : -Math.round(drive.heading / 360) * 360;
    byId("tour-map").style.setProperty("--drive-rotate", `${value}deg`);
    // Auf gedrehter Karte wuerde Leaflet in die falsche Richtung ziehen
    if (rotated) planner.map.dragging.disable();
    else planner.map.dragging.enable();
    byId("drive-compass").classList.toggle("on", drive.headingUp);
}

function drawDriveRoute() {
    const map = planner.map;
    ["done", "casing", "line", "exits"].forEach((key) => drive.layers[key]?.remove());
    const latlngs = drive.route.geometry.map(([lng, lat]) => [lat, lng]);
    drive.layers.done = L.polyline([], { color: "#94a3b8", weight: 7, opacity: 0.85, interactive: false }).addTo(map);
    drive.layers.casing = L.polyline(latlngs, { color: "#1e3a8a", weight: 13, opacity: 0.95, interactive: false }).addTo(map);
    drive.layers.line = L.polyline(latlngs, { color: "#3b82f6", weight: 8, opacity: 1, interactive: false }).addTo(map);
    drive.layers.exits = exitMarkers(drive.route.steps).addTo(map);
    updateDrivePois();
}

/** Ausfahrtsnummern entlang der Route als Schildchen auf der Karte (wie bei Google Maps) */
function exitMarkers(steps) {
    const group = L.layerGroup();
    (steps || []).filter((step) => step.exitNumber).forEach((step) => {
        L.marker([step.lat, step.lng], {
            icon: L.divIcon({
                className: "exit-marker",
                html: `<span><b>${escapeHtml(exitBadgeText(step.exitNumber))}</b></span>`,
                iconSize: null,
                iconAnchor: [0, 0]
            }),
            interactive: false,
            keyboard: false
        }).addTo(group);
    });
    return group;
}

function exitBadgeText(exitNumber) {
    return `↗ ${exitNumber}`;
}

/** Spurpfeil in die Richtung, die für das kommende Manöver zählt */
function laneIndication(lane, sign) {
    const names = (lane.indications || []).map((value) => (value === "none" ? "straight" : value.replace(" ", "-")));
    if (lane.valid && names.includes(sign)) return sign;
    if (lane.valid) {
        // "leicht rechts" Manöver auf einer reinen Rechts-Spur usw.
        const side = sign.includes("right") ? "right" : sign.includes("left") ? "left" : "straight";
        const match = names.find((name) => name.includes(side));
        if (match) return match;
    }
    return names[0] || "straight";
}

function laneIconSvg(direction) {
    if (direction === "uturn") return driveIconSvg("uturn");
    return driveIconSvg(direction in DRIVE_SIGN_ANGLE ? direction : "straight");
}

function renderDriveSign(next, distanceKm) {
    const sign = byId("drive-sign");
    const hasSign = Boolean(next && (next.exitNumber || next.toward));
    sign.hidden = !hasSign;
    if (hasSign) {
        const badge = byId("drive-exitno");
        badge.hidden = !next.exitNumber;
        badge.textContent = next.exitNumber ? `Ausfahrt ${next.exitNumber}` : "";
        byId("drive-toward").textContent = next.toward || "";
    }

    // Spuren erst kurz vor dem Manöver, sonst verwirren sie
    const lanes = byId("drive-lanes");
    const showLanes = Boolean(next?.lanes?.length) && distanceKm < 2;
    lanes.hidden = !showLanes;
    lanes.innerHTML = showLanes
        ? next.lanes.map((lane) => `<span class="drive-lane${lane.valid ? " on" : ""}">${laneIconSvg(laneIndication(lane, next.sign))}</span>`).join("")
        : "";
}

function updateDriveLines(snap) {
    const geometry = drive.route.geometry;
    const here = [snap.lat, snap.lng];
    const done = geometry.slice(0, snap.index + 1).map(([lng, lat]) => [lat, lng]);
    done.push(here);
    const rest = [here, ...geometry.slice(snap.index + 1).map(([lng, lat]) => [lat, lng])];
    drive.layers.done.setLatLngs(done);
    drive.layers.casing.setLatLngs(rest);
    drive.layers.line.setLatLngs(rest);
}

function updateDriveMarker(lat, lng) {
    let marker = drive.layers.marker;
    if (!marker) {
        marker = L.marker([lat, lng], {
            icon: L.divIcon({
                className: "drive-me",
                html: '<div class="drive-me__arrow"><svg viewBox="0 0 44 44" aria-hidden="true"><circle cx="22" cy="22" r="20" fill="#fff"/><path d="M22 7L33 33 22 27 11 33z" fill="#2563eb" stroke="#1e3a8a" stroke-width="1.5" stroke-linejoin="round"/></svg></div>',
                iconSize: [44, 44],
                iconAnchor: [22, 22]
            }),
            interactive: false,
            keyboard: false,
            zIndexOffset: 1000
        }).addTo(planner.map);
        drive.layers.marker = marker;
        // Gleitende Bewegung erst nach der ersten Platzierung, sonst fliegt der Pfeil von der Ecke herein
        window.requestAnimationFrame(() => marker.getElement()?.classList.add("drive-me--smooth"));
    } else {
        marker.setLatLng([lat, lng]);
    }
    const arrow = marker.getElement()?.querySelector(".drive-me__arrow");
    if (arrow) arrow.style.transform = `rotate(${drive.heading}deg)`;
}

function showDriveAlert(text) {
    const alert = byId("drive-alert");
    alert.hidden = !text;
    alert.textContent = text || "";
}

function nearestTargetLabel(km) {
    let best = null;
    for (const target of drive.route.targets) {
        if (!best || Math.abs(target.km - km) < Math.abs(best.km - km)) best = target;
    }
    return best ? shortLabel(best.label || "") : "";
}

function renderDrive() {
    const route = drive.route;
    if (!route) return;
    const progress = drive.progressKm;
    const steps = route.steps;
    const nextIndex = steps.findIndex((step) => step.sign !== "depart" && step.km > progress + 0.01);
    const next = drive.arrived ? null : steps[nextIndex];
    const remainingKm = Math.max(0, route.totalKm - progress);

    let distanceKm = remainingKm;
    let sign = "straight";
    let road = "Der Route folgen";
    let instruction = "";
    if (drive.arrived) {
        sign = "arrive";
        road = "Ziel erreicht";
        instruction = shortLabel(route.targets.at(-1)?.label || "");
        distanceKm = 0;
    } else if (next) {
        distanceKm = next.km - progress;
        sign = next.sign;
        road = next.sign === "arrive" || next.sign === "waypoint"
            ? nearestTargetLabel(next.km) || DRIVE_SIGN_TEXT[next.sign]
            : next.road || DRIVE_SIGN_TEXT[next.sign] || "";
        instruction = next.instruction || "";
    }

    byId("drive-icon").innerHTML = driveIconSvg(sign, next?.exit);
    renderDriveSign(drive.arrived ? null : next, distanceKm);
    renderDrivePois();
    const live = planner.live;
    if (!drive.hasFix) {
        byId("drive-distance").textContent = "GPS…";
        byId("drive-road").textContent = live.error || "Warte auf deinen Standort";
    } else {
        byId("drive-distance").textContent = drive.arrived ? "Angekommen" : formatDriveDistance(distanceKm);
        byId("drive-road").textContent = road;
    }
    const instructionNode = byId("drive-instruction");
    instructionNode.textContent = instruction && instruction !== road ? instruction : "";

    const banner = byId("drive-banner");
    banner.classList.toggle("arrived", drive.arrived);
    banner.classList.toggle("off", drive.hasFix && !drive.onRoute && !drive.arrived);

    // "Dann ..." bei kurz aufeinander folgenden Manoevern
    const after = next ? steps[nextIndex + 1] : null;
    const thenNode = byId("drive-then");
    thenNode.hidden = !(after && after.km - next.km < 0.3);
    if (!thenNode.hidden) byId("drive-then-icon").innerHTML = driveIconSvg(after.sign, after.exit);

    const minutes = route.totalKm ? route.durationMin * remainingKm / route.totalKm : 0;
    const eta = new Date(Date.now() + minutes * 60000);
    byId("drive-eta").textContent = `${eta.toLocaleTimeString("de-DE", { hour: "2-digit", minute: "2-digit" })} Uhr`;
    byId("drive-rest").textContent = `${formatDuration(minutes)} · ${formatDriveDistance(remainingKm)}`;

    const speed = drive.speedKmh;
    byId("drive-speed").querySelector("strong").textContent = speed == null ? "–" : String(Math.round(speed));

    if (drive.rerouting) showDriveAlert("Neue Route wird berechnet…");
    else if (drive.hasFix && !drive.onRoute && !drive.arrived) showDriveAlert("Abseits der Route");
    else showDriveAlert("");

    if (drive.hasFix && drive.onRoute && next) announceStep(nextIndex, next, distanceKm);
    motoEmit("drive-render");
}

function announceStep(index, step, distanceKm) {
    const speed = drive.speedKmh || 50;
    const farKm = speed > 90 ? 1.5 : speed > 60 ? 0.8 : 0.4;
    const nowKm = Math.max(0.05, speed / 3.6 * 5 / 1000); // ca. 5 Sekunden vorher
    const key = (stage) => `${drive.generation}:${index}:${stage}`;

    if (distanceKm <= nowKm) {
        if (!drive.announced.has(key("now"))) {
            drive.announced.add(key("now"));
            drive.announced.add(key("far"));
            speak(step.instruction);
        }
    } else if (distanceKm <= farKm && distanceKm > nowKm * 2 && !drive.announced.has(key("far"))) {
        drive.announced.add(key("far"));
        speak(`In ${spokenDistance(distanceKm)} ${lowerFirst(step.instruction)}`);
    }
}

function handleDrivePosition(coords, time = Date.now()) {
    if (!drive.active || !drive.route || drive.route.geometry.length < 2) return;
    const lat = coords.latitude;
    const lng = coords.longitude;
    const accuracy = Number.isFinite(coords.accuracy) ? coords.accuracy : 20;
    const route = drive.route;
    const firstFix = !drive.hasFix;
    const last = drive.lastFix;
    const movedKm = last ? haversineKm(last.lat, last.lng, lat, lng) : 0;

    let speed = Number.isFinite(coords.speed) ? coords.speed * 3.6 : null;
    if (speed == null && last && time > last.time) speed = movedKm / ((time - last.time) / 3600000);
    drive.speedKmh = speed;

    // Erst in der Naehe der letzten Position suchen, sonst auf der ganzen restlichen Strecke
    const tolerance = Math.max(0.04, Math.min(accuracy, 150) / 1000 + 0.02);
    let snap = projectOnLine(route, lat, lng, drive.progressIndex - 5, drive.progressIndex + 400);
    if (snap.offKm > tolerance) {
        const wide = projectOnLine(route, lat, lng, drive.progressIndex - 5, Infinity);
        if (wide.offKm < snap.offKm) snap = wide;
    }
    drive.onRoute = snap.offKm <= tolerance;

    let heading = null;
    if (drive.onRoute) {
        drive.offCount = 0;
        drive.progressKm = snap.km;
        drive.progressIndex = snap.index;
        // Blickrichtung = Strecke ein Stueck voraus, das ist ruhiger als der GPS-Kurs
        const ahead = pointAlong(route, snap.km + 0.04);
        if (haversineKm(snap.lat, snap.lng, ahead[0], ahead[1]) > 0.005) {
            heading = bearingDeg(snap.lat, snap.lng, ahead[0], ahead[1]);
        }
        updateDriveLines(snap);
    } else {
        drive.offCount++;
        if (Number.isFinite(coords.heading) && (speed ?? 0) > 5) heading = coords.heading;
        else if (last && movedKm > 0.008) heading = bearingDeg(last.lat, last.lng, lat, lng);
    }
    if (heading != null) drive.heading = turnTowards(drive.heading, heading);

    drive.lastFix = { lat, lng, time };
    drive.hasFix = true;
    motoEmit("drive-position", { coords, time, movedKm: last ? movedKm : 0 });
    drive.shown = drive.onRoute ? [snap.lat, snap.lng] : [lat, lng];
    updateDriveMarker(...drive.shown);

    if (drive.follow) {
        if (firstFix) planner.map.setView(drive.shown, DRIVE_ZOOM, { animate: false });
        else planner.map.panTo(drive.shown, { animate: true, duration: 0.9, easeLinearity: 1 });
    }
    applyDriveRotation();

    const lastTarget = route.targets.at(-1);
    if (!drive.arrived && drive.onRoute && route.totalKm - drive.progressKm < 0.03
        && (!lastTarget || haversineKm(lat, lng, lastTarget.lat, lastTarget.lng) < 0.1)) {
        drive.arrived = true;
        speak("Sie haben Ihr Ziel erreicht.");
    }

    if (firstFix && drive.onRoute) {
        const next = route.steps.find((step) => step.sign !== "depart" && step.km > drive.progressKm + 0.01);
        if (next) {
            speak(`Los geht's. In ${spokenDistance(next.km - drive.progressKm)} ${lowerFirst(next.instruction)}`);
            drive.announced.add(`${drive.generation}:${route.steps.indexOf(next)}:far`);
        }
    }

    renderDrive();

    // Abseits: nach 3 Messungen (bzw. sofort, wenn man noch gar nicht auf der Route war) neu berechnen
    const needReroute = !drive.onRoute && !drive.arrived && !drive.rerouting
        && (drive.offCount >= 3 || firstFix)
        && Date.now() - drive.lastRerouteAt > 10000;
    if (needReroute) rerouteDrive(lat, lng);
}

async function rerouteDrive(lat, lng) {
    const remaining = drive.route.targets.filter((target) => target.km > drive.progressKm + 0.05);
    if (!remaining.length) return;

    drive.rerouting = true;
    drive.lastRerouteAt = Date.now();
    renderDrive();
    try {
        const result = await fetchJson("/api/routing/calculate", {
            method: "POST",
            body: JSON.stringify({
                points: [{ lat, lng }, ...remaining.map((target) => ({ lat: target.lat, lng: target.lng }))],
                ...routingOptions()
            })
        });
        if (!drive.active) return;
        drive.route = prepareDriveRoute(result, remaining.map(({ lat: tLat, lng: tLng, label }) => ({ lat: tLat, lng: tLng, label })));
        Object.assign(drive, { progressKm: 0, progressIndex: 0, offCount: 0, onRoute: true, simKm: 0 });
        drive.generation++;
        drive.announced.clear();
        drawDriveRoute();
        drive.rerouting = false;
        motoEmit("drive-route");
        speak("Route wurde neu berechnet.");
        if (drive.lastFix) handleDrivePosition({ latitude: drive.lastFix.lat, longitude: drive.lastFix.lng, accuracy: 10 }, drive.lastFix.time);
    } catch {
        drive.rerouting = false;
        if (drive.active) {
            renderDrive();
            showDriveAlert("Neuberechnung fehlgeschlagen – folge der Linie");
        }
    }
}

function driveOverview() {
    if (!drive.route) return;
    drive.follow = false;
    applyDriveRotation();
    byId("drive-recenter").hidden = false;

    const rest = drive.route.geometry.slice(drive.progressIndex).map(([lng, lat]) => [lat, lng]);
    if (drive.shown) rest.push(drive.shown);
    const bounds = L.latLngBounds(rest);
    // Die Karte ist groesser als der Bildschirm: nur auf den sichtbaren Teil einpassen
    const { w, h } = drive.view;
    const size = drive.size;
    const left = size / 2 - w / 2;
    const top = size / 2 - h * DRIVE_CENTER_Y;
    planner.map.fitBounds(bounds, {
        paddingTopLeft: [left + 30, top + 160],
        paddingBottomRight: [size - left - w + 30, size - top - h + 120],
        maxZoom: 16
    });
}

function driveRecenter() {
    drive.follow = true;
    byId("drive-recenter").hidden = true;
    applyDriveRotation();
    const target = drive.shown || pointAlong(drive.route, drive.progressKm);
    planner.map.setView(target, Math.max(planner.map.getZoom(), 15));
}

function onDriveMapDrag() {
    if (!drive.active || !drive.follow) return;
    drive.follow = false;
    byId("drive-recenter").hidden = false;
    applyDriveRotation();
}

async function startDrive() {
    if (drive.active) return;
    initMap();
    if (!planner.map || !planner.result?.geometry?.length) {
        setStatus("Bitte zuerst eine Route berechnen.", "error");
        return;
    }

    const button = byId("drive-start");
    const stops = planner.stops.filter(hasCoords);

    // Gespeicherte Routen haben keine Abbiegehinweise -> einmal frisch berechnen
    if (!planner.result.steps) {
        button.disabled = true;
        setStatus("Abbiegehinweise werden geladen...");
        try {
            const fresh = await fetchJson("/api/routing/calculate", {
                method: "POST",
                body: JSON.stringify({ points: stops.map((p) => ({ lat: p.lat, lng: p.lng })), ...routingOptions() })
            });
            planner.result = fresh;
            drawLine(fresh.geometry, false);
            updateSummary();
            routeChanged();
            if (!planner.poiResult?.available) loadPois(); // für "Nächste Tankstelle" in der Fahreransicht
        } catch (error) {
            setStatus(`Keine Abbiegehinweise verfügbar (${error.message}) – Navigation nur mit Linie.`, "error");
        } finally {
            button.disabled = false;
        }
    }

    loadDrivePrefs();
    const targets = stops.slice(1).map((stop) => ({ lat: stop.lat, lng: stop.lng, label: stop.label }));
    Object.assign(drive, {
        active: true,
        route: prepareDriveRoute(planner.result, targets),
        progressKm: 0, progressIndex: 0, hasFix: false, shown: null, lastFix: null, speedKmh: null,
        onRoute: true, follow: true, offCount: 0, rerouting: false, lastRerouteAt: 0, generation: 0, arrived: false
    });
    drive.announced.clear();

    const map = planner.map;
    document.body.classList.add("drive-active");
    byId("drive").hidden = false;
    byId("drive-recenter").hidden = true;
    byId("drive-mute").textContent = drive.muted ? "🔇" : "🔊";
    byId("drive-mute").setAttribute("aria-pressed", String(drive.muted));

    // Zoomen immer um den Fahrer herum (die Karte ist ja gedreht)
    drive.mapOptions = { scrollWheelZoom: map.options.scrollWheelZoom, touchZoom: map.options.touchZoom };
    map.options.scrollWheelZoom = "center";
    map.options.touchZoom = "center";
    planner.markers.forEach((marker) => marker.dragging?.disable());
    planner.line?.remove();
    planner.live.marker?.remove();
    planner.live.circle?.remove();

    sizeDriveMap();
    drawDriveRoute();

    // Bis zum ersten GPS-Signal am Start stehen, Blick in Fahrtrichtung
    const start = pointAlong(drive.route, 0);
    const ahead = pointAlong(drive.route, 0.05);
    drive.heading = bearingDeg(start[0], start[1], ahead[0], ahead[1]);
    map.setView(start, DRIVE_ZOOM, { animate: false });
    applyDriveRotation();
    renderDrive();

    requestWakeLock();
    if (window.matchMedia("(pointer: coarse)").matches) {
        document.documentElement.requestFullscreen?.().catch(() => {});
    }
    motoEmit("drive-start", { routeId: planner.savedRouteId ?? null, name: byId("route-save-name")?.value.trim() || "" });

    if (new URLSearchParams(window.location.search).has("sim")) {
        startDriveSimulation();
    } else if (!window.isSecureContext || !navigator.geolocation) {
        planner.live.error = "Standort nur über HTTPS oder localhost verfügbar";
        renderDrive();
    } else if (planner.live.watchId == null) {
        toggleLiveLocation();
    } else if (planner.live.lat != null) {
        handleDrivePosition({ latitude: planner.live.lat, longitude: planner.live.lng, accuracy: planner.live.accuracy });
    }
}

function stopDrive() {
    if (!drive.active) return;
    drive.active = false;
    motoEmit("drive-stop");
    window.clearInterval(drive.simTimer);
    drive.simTimer = null;
    window.speechSynthesis?.cancel();
    drive.wakeLock?.release().catch(() => {});
    drive.wakeLock = null;
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});

    Object.values(drive.layers).forEach((layer) => layer?.remove());
    drive.layers = { done: null, casing: null, line: null, marker: null, exits: null };

    document.body.classList.remove("drive-active");
    byId("drive").hidden = true;
    const container = byId("tour-map");
    container.style.removeProperty("--drive-size");
    container.style.removeProperty("--drive-rotate");

    const map = planner.map;
    Object.assign(map.options, drive.mapOptions || {});
    map.dragging.enable();
    planner.markers.forEach((marker) => marker.dragging?.enable());
    map.invalidateSize({ pan: false });
    if (planner.result) drawLine(planner.result.geometry, true);
    const live = planner.live;
    if (live.marker) {
        live.circle.addTo(map);
        live.marker.addTo(map);
    }
    renderTripCard();
}

/** Zum Ausprobieren am PC: map.html?sim fährt die Route automatisch ab */
function startDriveSimulation() {
    const speedKmh = 60;
    const timeLapse = 3;
    drive.simKm = 0;
    drive.simTimer = window.setInterval(() => {
        if (!drive.route) return;
        drive.simKm = Math.min(drive.route.totalKm, drive.simKm + speedKmh * timeLapse / 3600);
        const [lat, lng] = pointAlong(drive.route, drive.simKm);
        handleDrivePosition({ latitude: lat, longitude: lng, accuracy: 5, speed: speedKmh / 3.6, heading: null });
    }, 1000);
}

function wireDrive() {
    if (!byId("drive")) return;

    byId("drive-start").addEventListener("click", startDrive);
    byId("drive-exit").addEventListener("click", stopDrive);
    byId("drive-overview").addEventListener("click", driveOverview);
    byId("drive-recenter").addEventListener("click", driveRecenter);
    byId("drive-zoom-in").addEventListener("click", () => planner.map?.zoomIn());
    byId("drive-zoom-out").addEventListener("click", () => planner.map?.zoomOut());
    byId("drive-mute").addEventListener("click", (event) => {
        drive.muted = !drive.muted;
        if (drive.muted) window.speechSynthesis?.cancel();
        event.currentTarget.textContent = drive.muted ? "🔇" : "🔊";
        event.currentTarget.setAttribute("aria-pressed", String(drive.muted));
        saveDrivePrefs();
    });
    byId("drive-compass").addEventListener("click", () => {
        drive.headingUp = !drive.headingUp;
        saveDrivePrefs();
        applyDriveRotation();
    });

    document.addEventListener("keydown", (event) => {
        if (event.key === "Escape" && drive.active) stopDrive();
    });
    // Bildschirmsperre wird beim Wechsel in eine andere App aufgehoben
    document.addEventListener("visibilitychange", () => {
        if (drive.active && document.visibilityState === "visible") requestWakeLock();
    });
}

// ---------- Rundtour ----------

/** Punkt in km-Entfernung und Richtung (Grad, 0 = Norden) */
function offsetPoint(lat, lng, km, bearingDeg) {
    const bearing = bearingDeg * Math.PI / 180;
    return {
        lat: lat + (km / 111.32) * Math.cos(bearing),
        lng: lng + (km / (111.32 * Math.cos(lat * Math.PI / 180))) * Math.sin(bearing)
    };
}

function roundTripStops(start, radiusKm, bearing) {
    // Kreis, dessen Rand durch den Start geht; 3 Wegpunkte gleichmäßig darauf verteilt
    const center = offsetPoint(start.lat, start.lng, radiusKm, bearing);
    const vias = [1, 2, 3].map((i) => {
        const jitter = (Math.random() - 0.5) * 30;
        const point = offsetPoint(center.lat, center.lng, radiusKm, bearing + 180 + i * 90 + jitter);
        return { ...newStop(`Rundtour-Punkt ${i}`), lat: point.lat, lng: point.lng };
    });
    const end = { ...newStop(start.label || "Start"), lat: start.lat, lng: start.lng };
    return [start, ...vias, end];
}

/** Route berechnen, ohne den Planer anzufassen (für Rundtour-Kandidaten) */
async function routeFor(stops) {
    return fetchJson("/api/routing/calculate", {
        method: "POST",
        body: JSON.stringify({ points: stops.map((s) => ({ lat: s.lat, lng: s.lng })), ...routingOptions() })
    });
}

async function generateRoundTrip() {
    const start = planner.stops[0];
    if (!hasCoords(start)) {
        setStatus("Bitte zuerst einen Startpunkt setzen (Adresse, Karte oder Standort).", "error");
        byId("stops-list")?.querySelector(".stop-input")?.focus();
        return;
    }

    const byKm = byId("roundtrip-mode")?.value === "km";
    const hours = Number(byId("roundtrip-hours").value) || 2;
    const targetKm = Number(byId("roundtrip-km")?.value) || 100;
    const directionValue = byId("roundtrip-direction")?.value ?? "";
    const fixedDirection = directionValue !== "";
    const curvy = routingOptions().curvy;

    // Wie weit liegt das Ergebnis neben dem Ziel? 1 = genau getroffen
    const ratioOf = (result) => (byKm ? result.distanceKm / targetKm : result.durationMin / (hours * 60));
    // ~55 km/h Landstrasse, Straßen sind ca. 1,35x länger als die Luftlinie
    let radiusKm = (byKm ? targetKm : hours * 55) / (1.35 * 2 * Math.PI);
    const baseBearing = fixedDirection ? Number(directionValue) : Math.random() * 360;
    // Bei fester Richtung nur leicht streuen, sonst ganz beliebig
    const bearingFor = (i) => (i === 0 ? baseBearing
        : fixedDirection ? baseBearing + (i % 2 ? 1 : -1) * 25 * Math.ceil(i / 2) : Math.random() * 360);

    const button = byId("roundtrip-go");
    button.disabled = true;
    // Laufende Einzelberechnungen verwerfen, der Generator setzt das Ergebnis selbst
    window.clearTimeout(planner.timer);
    const seq = ++planner.requestSeq;
    cancelPoiRequests();

    try {
        // 1. Kandidat: Radius so lange anpassen, bis Zeit/Strecke ungefaehr passt
        let stops = null;
        let result = null;
        for (let attempt = 0; attempt < 3; attempt++) {
            setStatus(attempt === 0 ? "Rundtour wird erzeugt..." : `Rundtour wird an die ${byKm ? "Strecke" : "Fahrzeit"} angepasst...`);
            stops = roundTripStops(start, radiusKm, bearingFor(0));
            result = await routeFor(stops);
            const ratio = ratioOf(result);
            if (Math.abs(1 - ratio) < 0.15) break;
            radiusKm /= ratio;
        }
        let best = { stops, result };

        // 2. Kurvig: weitere Runden mit dem gefundenen Radius probieren, die kurvigste mit passender Länge gewinnt
        if (curvy) {
            for (let i = 1; i <= 2; i++) {
                if (seq !== planner.requestSeq) return;
                setStatus(`Suche kurvigere Runde (${i + 1}/3)...`);
                try {
                    const candidateStops = roundTripStops(start, radiusKm, bearingFor(i));
                    const candidate = await routeFor(candidateStops);
                    const fits = Math.abs(1 - ratioOf(candidate)) < 0.25;
                    if (fits && (candidate.curviness || 0) > (best.result.curviness || 0)) {
                        best = { stops: candidateStops, result: candidate };
                    }
                } catch {
                    // ein Kandidat ohne Weg (z.B. Punkt im See) ist kein Problem
                }
            }
        }

        if (seq !== planner.requestSeq) return; // inzwischen wurde etwas anderes geplant
        planner.stops = best.stops;
        planner.result = best.result;
        renderStops();
        refreshMarkers();
        drawLine(best.result.geometry, true);
        updateSummary();
        routeChanged();

        const curve = curvinessLabel(best.result.curviness);
        setStatus(`Rundtour: ${toFixedNumber(best.result.distanceKm)} km, ${formatDuration(best.result.durationMin)}`
            + `${curve ? `, ${curve.text}` : ""}.`, "ok");
        const size = byKm ? `${targetKm} km` : `${String(hours).replace(".", ",")} h`;
        byId("route-save-name").value ||= `Rundtour ${size} ab ${shortLabel(start.label || "Start")}`;
        nameRoundTripPoints();
    } catch (error) {
        if (seq === planner.requestSeq) setStatus(`Rundtour fehlgeschlagen: ${error.message}`, "error");
    } finally {
        button.disabled = false;
    }
}

// Wegpunkte nacheinander benennen (Nominatim erlaubt nur 1 Anfrage pro Sekunde)
async function nameRoundTripPoints() {
    for (const stop of planner.stops) {
        if (!stop.label.startsWith("Rundtour-Punkt") || !hasCoords(stop)) continue;
        await new Promise((resolve) => window.setTimeout(resolve, 1100));
        const name = await reverseGeocode(stop.lat, stop.lng);
        if (name && planner.stops.includes(stop)) {
            stop.label = name;
            renderStops();
        }
    }
}

// ---------- Speichern / Laden ----------

async function saveRoute() {
    if (!planner.result) {
        setStatus("Bitte zuerst eine Route berechnen.", "error");
        return;
    }

    const stops = planner.stops.filter(hasCoords).map((s) => ({ label: s.label, lat: s.lat, lng: s.lng }));
    const typedName = byId("route-save-name").value.trim();
    const name = typedName || `${stops[0].label} → ${stops[stops.length - 1].label}`;

    try {
        const saved = await fetchJson("/api/routes", {
            method: "POST",
            body: JSON.stringify({
                name,
                distanceKm: planner.result.distanceKm,
                elevationGain: planner.result.elevationGain || 0,
                durationMin: planner.result.durationMin,
                curviness: planner.result.curviness ?? null,
                waypointsJson: JSON.stringify(stops),
                geometryJson: JSON.stringify(planner.result.geometry),
                elevationProfileJson: JSON.stringify(planner.result.elevationProfile || [])
            })
        });
        planner.savedRouteId = saved.id;
        setStatus(`Route "${saved.name}" gespeichert.`, "ok");
        motoEmit("route-saved", { route: saved });
    } catch (error) {
        setStatus(`Speichern fehlgeschlagen: ${error.message}`, "error");
    }
}

/** Gespeicherte, geteilte oder importierte Route (gleiche Felder) in den Planer laden */
function applyRouteToPlanner(route) {
    const waypoints = parseJson(route.waypointsJson, []);

    planner.stops = waypoints.map((w) => ({ ...newStop(w.label), lat: w.lat, lng: w.lng }));
    while (planner.stops.length < 2) planner.stops.push(newStop());

    byId("route-save-name").value = route.name || "";
    renderStops();
    refreshMarkers();

    const geometry = parseJson(route.geometryJson, []);
    if (geometry.length >= 2) {
        planner.result = {
            distanceKm: route.distanceKm,
            durationMin: route.durationMin,
            geometry,
            elevationGain: route.elevationGain,
            elevationLoss: null,
            elevationProfile: parseJson(route.elevationProfileJson, []),
            curviness: route.curviness
        };
        drawLine(planner.result.geometry, true);
        routeChanged();
    } else {
        // nur Wegpunkte (z.B. GPX-Route ohne Track): Motograph rechnet die Strecke selbst
        scheduleRouting();
    }
    updateSummary();
}

// ---------- GPX ----------

const GPX_MAX_BYTES = 15 * 1024 * 1024; // wie GpxService.MAX_BYTES

/** Liest eine GPX-Datei auf dem Server ein; speichert nichts. Liefert Felder wie eine gespeicherte Route. */
async function parseGpxFile(file) {
    if (file.size > GPX_MAX_BYTES) throw new Error("Die Datei ist zu groß (max. 15 MB).");
    const response = await fetch("/api/gpx/import", {
        method: "POST",
        headers: {
            "Content-Type": "application/gpx+xml",
            "X-XSRF-TOKEN": csrfCookie(),
            "X-File-Name": encodeURIComponent(file.name)
        },
        body: file
    });
    if (response.status === 401) {
        window.location.reload();
        throw new Error("Nicht angemeldet");
    }
    if (!response.ok) {
        let message = `HTTP ${response.status}`;
        try {
            const body = await response.json();
            message = body.message || body.error || message;
        } catch {
            // kein JSON
        }
        throw new Error(message);
    }
    return response.json();
}

/** Dateiauswahl öffnen und die gewählte GPX-Datei an onFile geben */
function pickGpxFile(onFile) {
    const input = document.createElement("input");
    input.type = "file";
    input.accept = ".gpx,application/gpx+xml,application/xml,text/xml";
    input.addEventListener("change", () => {
        const file = input.files?.[0];
        if (file) onFile(file);
    });
    input.click();
}

function gpxImportSummary(draft) {
    const parts = [`${toFixedNumber(draft.distanceKm)} km`];
    if (draft.trackPoints) parts.push(`${draft.trackPoints.toLocaleString("de-DE")} Trackpunkte`);
    if (draft.geometryJson == null) parts.push("Strecke wird neu berechnet");
    else if (!draft.elevationFromFile) parts.push("Höhen aus dem Höhenmodell");
    return parts.join(", ");
}

/** Karte: GPX in den Planer laden; gespeichert wird wie gewohnt mit "Speichern" */
function importGpxIntoPlanner() {
    pickGpxFile(async (file) => {
        setStatus(`„${file.name}“ wird gelesen…`);
        try {
            const draft = await parseGpxFile(file);
            initMap();
            applyRouteToPlanner(draft);
            setStatus(`GPX geladen: ${draft.name} (${gpxImportSummary(draft)}). „Speichern“ übernimmt sie in deine Routen.`, "ok");
        } catch (error) {
            setStatus(`GPX-Import fehlgeschlagen: ${error.message}`, "error");
        }
    });
}

/** Routen-Seite: GPX direkt als neue Route speichern */
function importGpxAsRoute() {
    pickGpxFile(async (file) => {
        setStatus(`„${file.name}“ wird gelesen…`);
        try {
            const draft = await parseGpxFile(file);
            if (draft.geometryJson == null) {
                // ohne Track erst im Planer berechnen lassen
                setStatus("Die Datei enthält nur Wegpunkte – öffne sie auf der Karte (📂 GPX), dort wird die Strecke berechnet.", "error");
                return;
            }
            const saved = await fetchJson("/api/routes", {
                method: "POST",
                body: JSON.stringify({
                    name: draft.name,
                    distanceKm: draft.distanceKm,
                    elevationGain: draft.elevationGain,
                    durationMin: draft.durationMin,
                    curviness: draft.curviness,
                    waypointsJson: draft.waypointsJson,
                    geometryJson: draft.geometryJson,
                    elevationProfileJson: draft.elevationProfileJson
                })
            });
            await refreshCurrentPageData();
            setStatus(`„${saved.name}“ importiert (${gpxImportSummary(draft)}).`, "ok");
        } catch (error) {
            setStatus(`GPX-Import fehlgeschlagen: ${error.message}`, "error");
        }
    });
}

function downloadBlob(blob, fileName) {
    const url = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.href = url;
    link.download = fileName;
    document.body.appendChild(link);
    link.click();
    link.remove();
    window.setTimeout(() => URL.revokeObjectURL(url), 10000);
}

/** Karte: aktuelle (auch ungespeicherte) Route als GPX herunterladen */
async function exportPlannerGpx() {
    if (!planner.result) {
        setStatus("Bitte zuerst eine Route berechnen.", "error");
        return;
    }
    const stops = planner.stops.filter(hasCoords).map((s) => ({ label: s.label, lat: s.lat, lng: s.lng }));
    const name = byId("route-save-name").value.trim() || `${stops[0]?.label || "Start"} → ${stops.at(-1)?.label || "Ziel"}`;
    try {
        const response = await fetch("/api/gpx/export", {
            method: "POST",
            headers: { "Content-Type": "application/json", "X-XSRF-TOKEN": csrfCookie() },
            body: JSON.stringify({
                name,
                waypointsJson: JSON.stringify(stops),
                geometryJson: JSON.stringify(planner.result.geometry),
                elevationProfileJson: JSON.stringify(planner.result.elevationProfile || [])
            })
        });
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        const disposition = response.headers.get("Content-Disposition") || "";
        const fileName = decodeURIComponent((disposition.match(/filename\*=UTF-8''([^;]+)/i) || [])[1]
            || (disposition.match(/filename="?([^";]+)"?/i) || [])[1] || "motograph-tour.gpx");
        downloadBlob(await response.blob(), fileName);
        setStatus("GPX heruntergeladen – z.B. in TomTom MyDrive, Garmin BaseCamp/Explore oder Kurviger importieren.", "ok");
    } catch (error) {
        setStatus(`GPX-Export fehlgeschlagen: ${error.message}`, "error");
    }
}

async function loadRouteFromQuery() {
    const params = new URLSearchParams(window.location.search);
    const id = params.get("route");
    const shareToken = params.get("share");
    if (!id && !shareToken) return;

    try {
        // Geteilte Route: gleiche Felder, kommt aber über den öffentlichen Link
        const route = shareToken
            ? await fetchJson(`/api/share/${encodeURIComponent(shareToken)}`)
            : await fetchJson(`/api/routes/${id}`);
        applyRouteToPlanner(route);
        planner.savedRouteId = shareToken ? null : route.id;
        setStatus(shareToken
            ? `Geteilte Route "${route.name}" geladen${route.sharedBy ? ` (von ${route.sharedBy})` : ""} – „Speichern“ übernimmt sie in deine Routen.`
            : `Route "${route.name}" geladen.`, "ok");
    } catch (error) {
        setStatus(`Route konnte nicht geladen werden: ${error.message}`, "error");
    }
}

// ---------- Karte ----------

function resetMapPlanner() {
    planner.stops = [newStop(), newStop()];
    planner.result = null;
    window.clearTimeout(planner.timer);
    planner.requestSeq++;
    clearLine();
    renderStops();
    refreshMarkers();
    routeChanged();
    byId("route-save-name").value = "";
    planner.weather.seq++;
    planner.weather.points = [];
    renderWeather();
    planner.map?.setView(planner.defaultCenter, planner.defaultZoom);
    setStatus("Route entfernt.", "ok");
}

function initMap() {
    if (planner.map || typeof window.L === "undefined") return;

    const container = byId("tour-map");
    if (!container) return;

    // Link "Rundtour erzeugen" vom Dashboard: Bereich gleich aufklappen
    if (window.location.hash === "#rundtour") {
        const roundtrip = byId("rundtour");
        if (roundtrip) roundtrip.open = true;
    }

    const map = L.map(container, { zoomControl: false }).setView(planner.defaultCenter, planner.defaultZoom);
    L.control.zoom({ position: "topright" }).addTo(map);
    L.control.scale({ position: "bottomright", imperial: false }).addTo(map);

    // Vektorkarte (OpenFreeMap) mit Auswahl Straße/Nacht/Klassisch/Topo, siehe basemap.js
    window.motoBasemap(map, { position: "topright" });

    map.on("click", (event) => {
        if (drive.active) return; // in der Fahreransicht keine Punkte setzen
        // "Hinweis setzen" (map-extras.js): der nächste Klick wählt den Ort statt eines Stopps
        if (typeof planner.picking === "function") {
            const pick = planner.picking;
            planner.picking = null;
            pick(event.latlng);
            return;
        }
        placeOnMap(event.latlng.lat, event.latlng.lng);
    });
    map.on("moveend", scheduleAreaPois);
    map.on("moveend", scheduleOfflineTiles);
    // Ausfahrtsschilder erst ab Regionalzoom, sonst kleben sie entlang der Autobahn aneinander
    const toggleExitLabels = () => {
        container.classList.toggle("hide-exits", map.getZoom() < 11);
        container.classList.toggle("hide-poi-labels", map.getZoom() < 14);
    };
    map.on("zoomend", toggleExitLabels);
    toggleExitLabels();
    map.on("dragstart", onDriveMapDrag);
    window.addEventListener("resize", () => (drive.active ? sizeDriveMap() : map.invalidateSize()));
    planner.map = map;

    planner.stops = [newStop(), newStop()];
    renderStops();
    updateSummary();
    window.setTimeout(() => map.invalidateSize(), 50);

    loadAreaPois();
    autoStartLiveLocation();
    loadRouteFromQuery();
    initPresence();
}

// ---------- Andere Fahrer auf der Karte (wie bei Waze) ----------
// Einwilligung + "wer darf mich sehen" speichert der Server pro Konto (MapPresenceService),
// der Standort selbst bleibt nur im Speicher und verfaellt nach 5 Minuten.

const presence = {
    settings: null,       // { decided, sharing, visibility, allowedUserIds }
    people: null,         // [{ id, username }] für die Auswahl
    selected: new Set(),  // Auswahl im Dialog
    markers: new Map(),   // userId -> Leaflet-Marker
    riders: [],
    pollTimer: null,
    lastSent: { at: 0, lat: null, lng: null }
};

const PRESENCE_POLL_MS = 10000;
const PRESENCE_SEND_MS = 10000;     // höchstens alle 10 s senden ...
const PRESENCE_SEND_MOVE_KM = 0.05; // ... außer man ist > 50 m weiter

async function initPresence() {
    if (!byId("presence-dialog")) return;
    wirePresenceDialog();
    try {
        presence.settings = await fetchJson("/api/presence/settings");
    } catch {
        return; // offline: dann eben ohne
    }
    renderPresenceFab();
    if (!presence.settings.decided) openPresenceDialog();
    else if (presence.settings.sharing) startPresence();
}

function initialsOf(name) {
    return (name || "?").split(/[\s._-]+/).filter(Boolean).slice(0, 2).map((p) => p[0].toUpperCase()).join("") || "?";
}

function renderPresenceFab() {
    const fab = byId("presence-fab");
    const s = presence.settings;
    if (!fab || !s) return;
    fab.hidden = false;
    fab.classList.toggle("on", s.sharing);
    if (!s.sharing) {
        fab.textContent = "🙈 Unsichtbar";
        fab.title = "Du bist für andere unsichtbar und siehst niemanden. Tippen zum Ändern.";
        return;
    }
    const who = s.visibility === "ALL" ? "alle" : `${s.allowedUserIds.length} ${s.allowedUserIds.length === 1 ? "Fahrer" : "Fahrer"}`;
    const online = presence.riders.length;
    fab.textContent = `👁 Sichtbar für ${who}${online ? ` · ${online} unterwegs` : ""}`;
    fab.title = "Wer dich sehen darf – tippen zum Ändern";
}

async function openPresenceDialog() {
    const dialog = byId("presence-dialog");
    const s = presence.settings || { decided: false, sharing: false, visibility: "ALL", allowedUserIds: [] };
    presence.selected = new Set(s.allowedUserIds || []);
    dialog.querySelectorAll('input[name="presence-visibility"]').forEach((radio) => {
        radio.checked = radio.value === (s.visibility || "ALL");
    });
    byId("presence-title").textContent = s.decided ? "📍 Deine Sichtbarkeit" : "📍 Auf der Karte sichtbar sein?";
    byId("presence-accept").textContent = s.decided && s.sharing ? "Speichern" : "Sichtbar werden";
    byId("presence-decline").textContent = s.decided && s.sharing ? "🙈 Unsichtbar werden" : "🙈 Unsichtbar bleiben";
    byId("presence-status").textContent = "";
    byId("presence-people-search").value = "";
    await renderPresencePeople();
    if (!dialog.open) dialog.showModal();
}

function presenceVisibility() {
    return byId("presence-dialog").querySelector('input[name="presence-visibility"]:checked')?.value || "ALL";
}

async function renderPresencePeople() {
    const box = byId("presence-people");
    box.hidden = presenceVisibility() !== "SELECTED";
    if (box.hidden) return;

    if (!presence.people) {
        try {
            presence.people = await fetchJson("/api/presence/people");
        } catch (error) {
            byId("presence-status").textContent = `Fahrerliste nicht ladbar: ${error.message}`;
            return;
        }
    }
    const filter = byId("presence-people-search").value.trim().toLowerCase();
    const list = byId("presence-people-list");
    list.innerHTML = "";
    const shown = presence.people.filter((p) => !filter || p.username.toLowerCase().includes(filter));
    if (!presence.people.length) {
        list.innerHTML = '<li class="presence-people__empty">Noch keine anderen Fahrer registriert.</li>';
    } else if (!shown.length) {
        list.innerHTML = '<li class="presence-people__empty">Niemand gefunden.</li>';
    }
    shown.forEach((person) => {
        const item = document.createElement("li");
        const label = document.createElement("label");
        const box = document.createElement("input");
        box.type = "checkbox";
        box.checked = presence.selected.has(person.id);
        box.addEventListener("change", () => {
            if (box.checked) presence.selected.add(person.id);
            else presence.selected.delete(person.id);
            renderPresenceCount();
        });
        const avatar = document.createElement("span");
        avatar.className = "presence-avatar";
        avatar.style.setProperty("--hue", avatarHue(person.username));
        avatar.textContent = initialsOf(person.username);
        const name = document.createElement("span");
        name.textContent = person.username;
        label.append(box, avatar, name);
        item.appendChild(label);
        list.appendChild(item);
    });
    renderPresenceCount();
}

function renderPresenceCount() {
    const n = presence.selected.size;
    byId("presence-people-count").textContent = n ? `${n} ${n === 1 ? "Fahrer darf" : "Fahrer dürfen"} dich sehen` : "Noch niemand ausgewählt";
}

async function savePresence(sharing) {
    const visibility = presenceVisibility();
    const status = byId("presence-status");
    try {
        presence.settings = await fetchJson("/api/presence/settings", {
            method: "PUT",
            body: JSON.stringify({ sharing, visibility, allowedUserIds: [...presence.selected] })
        });
    } catch (error) {
        status.textContent = error.message;
        status.className = "status error";
        return;
    }
    byId("presence-dialog").close();
    if (sharing) {
        startPresence();
        setStatus(visibility === "ALL"
            ? "Du bist jetzt für alle Fahrer auf der Karte sichtbar."
            : `Du bist jetzt für ${presence.selected.size} ausgewählte Fahrer sichtbar.`, "ok");
    } else {
        stopPresence();
        setStatus("Du bist unsichtbar. Andere Fahrer siehst du dann auch nicht.", "ok");
    }
    renderPresenceFab();
}

function wirePresenceDialog() {
    const dialog = byId("presence-dialog");
    byId("presence-fab").addEventListener("click", openPresenceDialog);
    byId("presence-accept").addEventListener("click", () => savePresence(true));
    byId("presence-decline").addEventListener("click", () => savePresence(false));
    dialog.querySelectorAll('input[name="presence-visibility"]').forEach((radio) => {
        radio.addEventListener("change", renderPresencePeople);
    });
    byId("presence-people-search").addEventListener("input", renderPresencePeople);
    // Klick neben den Dialog = später entscheiden (beim nächsten Öffnen der Karte wird wieder gefragt)
    dialog.addEventListener("click", (event) => {
        if (event.target === dialog) dialog.close();
    });

    // Karte geschlossen: sofort von der Karte der anderen verschwinden
    window.addEventListener("pagehide", leavePresence);
    document.addEventListener("visibilitychange", () => {
        if (!presence.settings?.sharing) return;
        if (document.visibilityState === "visible") {
            presence.lastSent.at = 0;
            if (planner.live.lat != null) reportPresence(planner.live.lat, planner.live.lng, null);
            pollPresence();
        }
    });
}

function startPresence() {
    // Eigener Standort läuft über die vorhandene Standortanzeige (ein GPS-Zugriff für alles)
    if (planner.live.watchId == null) toggleLiveLocation();
    else if (planner.live.lat != null) reportPresence(planner.live.lat, planner.live.lng, null);
    window.clearInterval(presence.pollTimer);
    presence.pollTimer = window.setInterval(() => {
        if (document.visibilityState === "visible") pollPresence();
    }, PRESENCE_POLL_MS);
    pollPresence();
}

function stopPresence() {
    window.clearInterval(presence.pollTimer);
    presence.pollTimer = null;
    presence.markers.forEach((marker) => marker.remove());
    presence.markers.clear();
    presence.riders = [];
    presence.lastSent = { at: 0, lat: null, lng: null };
}

function leavePresence() {
    if (!presence.settings?.sharing) return;
    // keepalive: kommt auch beim Schliessen des Tabs noch an
    fetch("/api/presence/position", { method: "DELETE", keepalive: true, headers: { "X-XSRF-TOKEN": csrfCookie() } }).catch(() => {});
}

/** Aus onLivePosition: eigene Position (gedrosselt) melden */
function reportPresence(lat, lng, coords) {
    if (!presence.settings?.sharing || document.visibilityState !== "visible") return;
    const now = Date.now();
    const last = presence.lastSent;
    const moved = last.lat == null ? Infinity : haversineKm(last.lat, last.lng, lat, lng);
    if (now - last.at < PRESENCE_SEND_MS && moved < PRESENCE_SEND_MOVE_KM) return;
    presence.lastSent = { at: now, lat, lng };

    const speed = coords && typeof coords.speed === "number" && coords.speed >= 0 ? coords.speed * 3.6 : null;
    const heading = coords && typeof coords.heading === "number" && !Number.isNaN(coords.heading) ? coords.heading : null;
    fetchJson("/api/presence/position", {
        method: "POST",
        body: JSON.stringify({ lat, lng, heading, speedKmh: speed, accuracy: coords?.accuracy ?? null })
    }).catch(() => {
        // Funkloch: nächste Position versucht es wieder
        presence.lastSent.at = 0;
    });
}

async function pollPresence() {
    if (!presence.settings?.sharing || !planner.map) return;
    let view;
    try {
        view = await fetchJson("/api/presence");
    } catch {
        return;
    }
    if (!view.sharing) {
        // auf einem anderen Geraet unsichtbar geschaltet
        presence.settings.sharing = false;
        stopPresence();
        renderPresenceFab();
        return;
    }
    presence.riders = view.riders;
    renderPresenceMarkers();
    renderPresenceFab();
}

function presenceAgo(ms) {
    const seconds = Math.round(ms / 1000);
    if (seconds < 60) return "gerade eben";
    return `vor ${Math.round(seconds / 60)} min`;
}

function renderPresenceMarkers() {
    const seen = new Set();
    presence.riders.forEach((rider) => {
        seen.add(rider.userId);
        const stale = rider.ageMs > 90000;
        const moving = rider.speedKmh != null && rider.speedKmh >= 5;
        const arrow = moving && rider.heading != null
            ? `<span class="presence-marker__arrow" style="transform:rotate(${Math.round(rider.heading)}deg)"></span>` : "";
        const icon = L.divIcon({
            className: "",
            html: `<div class="presence-marker${stale ? " stale" : ""}" style="--hue:${avatarHue(rider.username || "?")}">${arrow}<span>${initialsOf(rider.username)}</span></div>`,
            iconSize: [34, 34],
            iconAnchor: [17, 17]
        });
        const parts = [rider.username];
        if (moving) parts.push(`${Math.round(rider.speedKmh)} km/h`);
        parts.push(presenceAgo(rider.ageMs));
        const tip = parts.join(" · ");

        let marker = presence.markers.get(rider.userId);
        if (!marker) {
            marker = L.marker([rider.lat, rider.lng], { icon, zIndexOffset: 500 })
                .bindTooltip(tip, { direction: "top", offset: [0, -16] })
                .addTo(planner.map);
            presence.markers.set(rider.userId, marker);
        } else {
            marker.setLatLng([rider.lat, rider.lng]).setIcon(icon).setTooltipContent(tip);
        }
    });
    presence.markers.forEach((marker, userId) => {
        if (!seen.has(userId)) {
            marker.remove();
            presence.markers.delete(userId);
        }
    });
}

function ensureMapVisible() {
    initMap();
    if (planner.map) {
        window.setTimeout(() => planner.map.invalidateSize(), 60);
    }
}

function locateCurrentPosition() {
    if (!navigator.geolocation) {
        setStatus("Geolocation wird von diesem Browser nicht unterstützt.", "error");
        return;
    }

    setStatus("Standort wird ermittelt...");
    navigator.geolocation.getCurrentPosition(
        async (position) => {
            const { latitude, longitude } = position.coords;
            const start = planner.stops[0];
            setStopPosition(start, latitude, longitude, "Mein Standort");
            planner.map?.setView([latitude, longitude], 13);
            setStatus("Standort als Start gesetzt.", "ok");
        },
        (error) => setStatus(`Standort konnte nicht ermittelt werden: ${error.message}`, "error"),
        { enableHighAccuracy: true, timeout: 10000 }
    );
}

function wireMapControls() {
    if (!byId("stops-list")) return;

    byId("map-panel-toggle")?.addEventListener("click", (event) => {
        const collapsed = byId("map-panel").classList.toggle("collapsed");
        event.currentTarget.setAttribute("aria-expanded", String(!collapsed));
    });
    byId("stop-add")?.addEventListener("click", addViaStop);
    byId("route-save")?.addEventListener("click", saveRoute);
    byId("gpx-import")?.addEventListener("click", importGpxIntoPlanner);
    byId("gpx-export")?.addEventListener("click", exportPlannerGpx);
    byId("roundtrip-go")?.addEventListener("click", generateRoundTrip);
    ["poi-fuel", "poi-rest", "poi-open"].forEach((id) => byId(id)?.addEventListener("change", () => {
        // erst laden, wenn noch nichts da ist; sonst nur die Marker filtern
        if (!planner.result) loadAreaPois();
        else if (planner.poiResult) renderPois();
        else loadPois();
    }));

    restoreRoutingOptions();
    ["avoid-motorway", "avoid-toll", "curvy", "seasonal"].forEach((id) => byId(id)?.addEventListener("change", () => {
        saveRoutingOptions();
        scheduleRouting(false);
    }));

    byId("roundtrip-mode")?.addEventListener("change", (event) => {
        const byKm = event.currentTarget.value === "km";
        byId("roundtrip-hours").hidden = byKm;
        byId("roundtrip-km").hidden = !byKm;
    });

    const depart = byId("depart-at");
    if (depart) {
        depart.value = toLocalInputValue(defaultDeparture());
        let departDay = new Date(departureTime()).toDateString();
        depart.addEventListener("change", () => {
            renderTripCard();
            scheduleWeather();
            // Anderer Fahrtag: saisonale Sperren können anders sein -> neu rechnen
            const day = new Date(departureTime()).toDateString();
            if (day !== departDay && planner.result && (byId("seasonal")?.checked ?? true)) scheduleRouting(false);
            departDay = day;
        });
    }

    byId("trip-toggle")?.addEventListener("click", (event) => {
        const collapsed = byId("trip-card").classList.toggle("collapsed");
        event.currentTarget.setAttribute("aria-expanded", String(!collapsed));
    });
    // Auf dem Handy startet "Unterwegs" eingeklappt, damit die Karte Platz hat
    if (window.matchMedia(MOBILE_QUERY).matches && byId("trip-card")) {
        byId("trip-card").classList.add("collapsed");
        byId("trip-toggle")?.setAttribute("aria-expanded", "false");
    }
    byId("trip-live")?.addEventListener("click", toggleLiveLocation);
    byId("offline-tiles-clear")?.addEventListener("click", clearOfflineTiles);
    renderOfflineTiles();
    wireElevationPanel();
    wireDrive();
    byId("map-locate")?.addEventListener("click", () => {
        initMap();
        locateCurrentPosition();
    });
    byId("map-reset")?.addEventListener("click", () => {
        initMap();
        resetMapPlanner();
    });
}

// ===================== Allgemein =====================

function initScrollEffects() {
    document.documentElement.classList.add("js-enabled");

    const reducedMotion = window.matchMedia?.("(prefers-reduced-motion: reduce)")?.matches ?? false;
    const revealElements = document.querySelectorAll(".reveal");

    if (!reducedMotion && "IntersectionObserver" in window) {
        const observer = new IntersectionObserver((entries) => {
            entries.forEach((entry) => {
                if (entry.isIntersecting) {
                    entry.target.classList.add("is-visible");
                    observer.unobserve(entry.target);
                }
            });
        }, { threshold: 0.18 });

        revealElements.forEach((element) => observer.observe(element));
    } else {
        revealElements.forEach((element) => element.classList.add("is-visible"));
    }

    document.querySelectorAll("[data-scroll-to]").forEach((trigger) => {
        trigger.addEventListener("click", () => {
            const targetId = trigger.dataset.scrollTo;
            const target = targetId ? byId(targetId) : null;
            if (!target) {
                return;
            }

            const viewTarget = trigger.dataset.viewTarget;
            if (viewTarget) {
                showView(viewTarget);
            }

            window.setTimeout(() => {
                target.scrollIntoView({ behavior: reducedMotion ? "auto" : "smooth", block: "start" });
            }, viewTarget ? 40 : 0);
        });
    });

    const hero = document.querySelector(".hero");
    if (hero && !reducedMotion) {
        let ticking = false;
        const updateParallax = () => {
            const offset = Math.min(window.scrollY * 0.12, 140);
            hero.style.setProperty("--hero-offset", `${offset}px`);
            ticking = false;
        };

        window.addEventListener("scroll", () => {
            if (!ticking) {
                ticking = true;
                window.requestAnimationFrame(updateParallax);
            }
        }, { passive: true });
    }
}

// ---------- PWA: installierbar + offline ----------

const pwa = { installPrompt: null, tileCountTimer: null };
const API_CACHE_NAME = "motograph-api";   // gleiche Namen wie in sw.js
const TILE_CACHE_NAME = "motograph-tiles";

function registerServiceWorker() {
    window.addEventListener("online", renderConnectivity);
    window.addEventListener("offline", renderConnectivity);
    renderConnectivity();

    if (!("serviceWorker" in navigator)) return;
    // Erst nach dem Laden, damit die Seite selbst nicht ausgebremst wird
    window.addEventListener("load", () => {
        navigator.serviceWorker.register("/app/sw.js", { scope: "/app/" }).catch(() => {
            // ohne HTTPS (außer localhost) gibt es keinen Service Worker - App läuft trotzdem
        });
    });

    // Chrome/Edge/Android: eigener "App installieren"-Knopf statt nur im Browsermenue
    window.addEventListener("beforeinstallprompt", (event) => {
        event.preventDefault();
        pwa.installPrompt = event;
        renderInstallButton();
    });
    window.addEventListener("appinstalled", () => {
        pwa.installPrompt = null;
        renderInstallButton();
    });
}

function renderInstallButton() {
    const actions = document.querySelector(".top-actions");
    if (!actions) return;
    let button = byId("pwa-install");
    document.querySelector(".topbar")?.classList.toggle("can-install", Boolean(pwa.installPrompt));
    if (!pwa.installPrompt) {
        button?.remove();
        return;
    }
    if (!button) {
        button = document.createElement("button");
        button.type = "button";
        button.id = "pwa-install";
        button.className = "nav-btn pwa-install";
        button.textContent = "📲 App installieren";
        button.title = "Motograph wie eine App auf dem Startbildschirm ablegen";
        button.addEventListener("click", async () => {
            const prompt = pwa.installPrompt;
            if (!prompt) return;
            pwa.installPrompt = null;
            prompt.prompt();
            await prompt.userChoice.catch(() => null);
            renderInstallButton();
        });
        actions.prepend(button);
    }
}

function renderConnectivity() {
    const offline = navigator.onLine === false;
    document.body.classList.toggle("is-offline", offline);
    let banner = byId("offline-banner");
    if (offline && !banner) {
        banner = document.createElement("div");
        banner.id = "offline-banner";
        banner.className = "offline-banner";
        banner.setAttribute("role", "status");
        banner.textContent = "📡 Offline – du siehst gespeicherte Daten. Routing, Wetter und Live-Karte brauchen Netz.";
        document.body.prepend(banner);
    } else if (!offline) {
        banner?.remove();
    }
}

/** Wie viele angesehene Kartenkacheln liegen offline bereit? (nur Kartenseite) */
async function renderOfflineTiles() {
    const info = byId("offline-tiles");
    if (!info || !("caches" in window)) return;
    try {
        const cache = await caches.open(TILE_CACHE_NAME);
        const count = (await cache.keys()).length;
        info.hidden = false;
        byId("offline-tiles-count").textContent = count
            ? `📶 ${count.toLocaleString("de-DE")} Kartenkacheln offline gespeichert`
            : "📶 Noch keine Kartenkacheln offline gespeichert";
        byId("offline-tiles-clear").hidden = count === 0;
    } catch {
        info.hidden = true;
    }
}

function scheduleOfflineTiles() {
    window.clearTimeout(pwa.tileCountTimer);
    pwa.tileCountTimer = window.setTimeout(renderOfflineTiles, 2500);
}

async function clearOfflineTiles() {
    if (!window.confirm("Offline gespeicherte Kartenkacheln löschen?")) return;
    await caches.delete(TILE_CACHE_NAME).catch(() => {});
    renderOfflineTiles();
    setStatus("Offline-Kacheln gelöscht.", "ok");
}

/** Beim Abmelden persönliche Daten aus dem Offline-Speicher entfernen */
async function clearUserCaches() {
    // Push-Abo gehoert zum Konto: nach dem Abmelden keine Erinnerungen/Chat-Texte mehr auf diesem Geraet
    try {
        const registration = await navigator.serviceWorker?.getRegistration("/app/");
        const subscription = await registration?.pushManager?.getSubscription();
        if (subscription) {
            await fetchJson("/api/push/unsubscribe", { method: "POST", body: JSON.stringify({ endpoint: subscription.endpoint }) }).catch(() => {});
            await subscription.unsubscribe();
        }
    } catch {
        // kein Push - nichts zu tun
    }
    try {
        await caches.delete(API_CACHE_NAME);
        navigator.serviceWorker?.controller?.postMessage({ type: "clear-user-data" });
    } catch {
        // kein Cache-Zugriff (z.B. privates Fenster) - nichts zu löschen
    }
}

function csrfCookie() {
    const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
    return match ? decodeURIComponent(match[1]) : "";
}

/** Datei-Upload (multipart): ohne Content-Type, den setzt der Browser samt Boundary selbst */
async function fetchForm(url, formData) {
    const response = await fetch(url, {
        method: "POST",
        headers: { "X-XSRF-TOKEN": csrfCookie() },
        body: formData
    });
    if (response.status === 401) {
        window.location.reload();
        throw new Error("Nicht angemeldet");
    }
    const text = await response.text();
    if (!response.ok) {
        const message = parseJson(text, null)?.message;
        throw new Error(message || `HTTP ${response.status}`);
    }
    return text ? parseJson(text, null) : null;
}

async function fetchJson(url, options = {}) {
    const response = await fetch(url, {
        headers: { "Content-Type": "application/json", "X-XSRF-TOKEN": csrfCookie() },
        ...options
    });

    // Sitzung abgelaufen: neu laden, Spring leitet dann zum Keycloak-Login weiter
    if (response.status === 401) {
        window.location.reload();
        throw new Error("Nicht angemeldet");
    }

    if (!response.ok) {
        const text = await response.text();
        // Fehlertext vom Server (ApiErrorAdvice) bevorzugen
        const message = parseJson(text, null)?.message;
        throw new Error(message || `HTTP ${response.status}: ${text || "Unbekannter Fehler"}`);
    }

    return response.status === 204 ? null : response.json();
}

async function loadCurrentUser() {
    const actions = document.querySelector(".top-actions");
    if (!actions) {
        return;
    }

    const me = await fetchJson("/api/me");

    const badge = document.createElement("span");
    badge.className = "badge";
    badge.textContent = me.username;
    badge.dataset.initial = (me.username || "?").charAt(0);
    badge.title = me.email || "";

    const profileLink = document.createElement("a");
    profileLink.className = "nav-btn account-only";
    profileLink.href = "/app/profile.html";
    profileLink.textContent = "🏍 Mein Profil";

    const clubsLink = document.createElement("a");
    clubsLink.className = "nav-btn account-only";
    clubsLink.href = "/app/clubs.html";
    clubsLink.textContent = "👥 Clubs";

    const usersLink = document.createElement("a");
    usersLink.className = "nav-btn account-only";
    usersLink.href = "/app/users.html";
    usersLink.textContent = "Fahrer verwalten";

    // Logout per POST-Formular, damit Spring anschliessend zum Keycloak-Logout weiterleiten kann
    const form = document.createElement("form");
    form.method = "post";
    form.action = "/logout";
    const token = document.createElement("input");
    token.type = "hidden";
    token.name = "_csrf";
    token.value = me.csrfToken;
    const button = document.createElement("button");
    button.type = "submit";
    button.className = "nav-btn";
    button.textContent = "Abmelden";
    form.append(token, button);
    form.addEventListener("submit", async (event) => {
        event.preventDefault();
        await clearUserCaches();
        form.submit();
    });

    // Klick auf den eigenen Namen öffnet das Profil
    const badgeLink = document.createElement("a");
    badgeLink.href = "/app/profile.html";
    badgeLink.className = "badge-link";
    badgeLink.title = "Mein Profil";
    badgeLink.appendChild(badge);

    actions.replaceChildren(badgeLink, profileLink, clubsLink, usersLink, form);
    state.me = me;
    renderAccountToggle(me);
    renderInstallButton();
}

async function loadUsers() {
    state.users = await fetchJson("/api/users");
    renderUsers();
    renderUserSelect();
}

async function loadRoutes() {
    state.routes = await fetchJson("/api/routes");
    if (byId("routes-grid")) {
        const overview = await fetchJson("/api/routes/overview");
        state.favorites = new Set(overview.filter((r) => r.favorite).map((r) => r.id));
        state.ratings = new Map(overview.map((r) => [r.id, r]));
        updateRangeBounds();
    }
    renderRoutes();
}

// Feste Farbe pro Name, damit jeder Fahrer immer gleich aussieht
function avatarHue(name) {
    let hash = 0;
    for (const char of name) hash = (hash * 31 + char.charCodeAt(0)) % 360;
    return hash;
}

function renderUsers() {
    const grid = byId("users-grid");
    if (!grid) {
        return;
    }

    grid.innerHTML = "";
    const count = byId("users-count");
    if (count) count.textContent = `${state.users.length} Fahrer`;

    if (state.users.length === 0) {
        grid.innerHTML = emptyStateHtml({
            icon: "users",
            title: "Noch keine Fahrer",
            text: "Lege oben den ersten Fahrer an. Danach kannst du Touren zuordnen und siehst, wer wie viele Kilometer gesammelt hat."
        });
        return;
    }

    state.users.forEach((user) => {
        const name = user.username || `Fahrer #${user.id}`;
        const routes = state.routes.filter((route) => route.user?.id === user.id);
        const km = routes.reduce((sum, route) => sum + (Number(route.distanceKm) || 0), 0);
        const initials = name.split(/[\s._-]+/).filter(Boolean).slice(0, 2).map((part) => part[0].toUpperCase()).join("");

        const card = document.createElement("article");
        card.className = "user-card";
        card.innerHTML = `
            <span class="user-card__avatar" style="--hue:${avatarHue(name)}"></span>
            <div class="user-card__text">
                <h3></h3>
                <p class="user-card__mail"></p>
            </div>
            <dl class="user-card__stats">
                <div><dt>Touren</dt><dd>${routes.length}</dd></div>
                <div><dt>Kilometer</dt><dd>${toFixedNumber(km, 0)}</dd></div>
            </dl>
            <button type="button" class="route-card__icon route-card__delete" data-delete-user="${user.id}" title="Fahrer löschen">✕</button>
        `;
        card.querySelector(".user-card__avatar").textContent = initials || "?";
        const profileLink = document.createElement("a");
        profileLink.href = `/app/profile.html?user=${user.id}`;
        profileLink.textContent = name;
        profileLink.title = "Profil ansehen";
        card.querySelector("h3").appendChild(profileLink);
        card.querySelector(".user-card__mail").textContent = user.email || "";
        grid.appendChild(card);
    });
}

function renderUserSelect() {
    const select = byId("route-user");
    if (!select) {
        return;
    }

    select.innerHTML = "<option value=''>Ohne Zuordnung</option>";
    state.users.forEach((user) => {
        const option = document.createElement("option");
        option.value = String(user.id);
        option.textContent = `${user.username} (#${user.id})`;
        select.appendChild(option);
    });
}

// ---------- Routen-Kacheln ----------

function parseJson(text, fallback) {
    try {
        return text ? JSON.parse(text) : fallback;
    } catch {
        return fallback;
    }
}

function routeWaypoints(route) {
    const waypoints = parseJson(route.waypointsJson, []);
    return Array.isArray(waypoints) ? waypoints : [];
}

function routeMatchesFilter(route) {
    const { text, minKm, maxKm, onlyFavorites } = state.routeFilter;
    const km = Number(route.distanceKm) || 0;
    if (km < minKm || km > maxKm) return false;
    if (onlyFavorites && !state.favorites.has(route.id)) return false;
    if (!text) return true;

    const haystack = [route.name, ...routeWaypoints(route).map((w) => w.label)].join(" ").toLowerCase();
    return haystack.includes(text);
}

function drawCardMap(container, route) {
    if (typeof window.L === "undefined") return;
    const geometry = parseJson(route.geometryJson, []);
    if (!Array.isArray(geometry) || geometry.length < 2) return;

    const latlngs = geometry.map(([lng, lat]) => [lat, lng]);
    container.innerHTML = "";
    const map = L.map(container, {
        zoomControl: false,
        attributionControl: false,
        dragging: false,
        scrollWheelZoom: false,
        doubleClickZoom: false,
        boxZoom: false,
        keyboard: false,
        touchZoom: false
    });
    L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", { maxZoom: 19, crossOrigin: true }).addTo(map);

    const line = L.polyline(latlngs, { color: "#f97316", weight: 4, opacity: 0.95 }).addTo(map);
    const flag = (cls, symbol) => L.divIcon({
        className: "",
        html: `<div class="card-flag ${cls}">${symbol}</div>`,
        iconSize: [22, 22],
        iconAnchor: [11, 11]
    });
    L.marker(latlngs[0], { icon: flag("start", "") , interactive: false }).addTo(map);
    L.marker(latlngs[latlngs.length - 1], { icon: flag("end", "⚑"), interactive: false }).addTo(map);

    map.fitBounds(line.getBounds(), { padding: [18, 18] });
    state.cardMaps.push(map);
}

function renderRoutes() {
    const grid = byId("routes-grid");
    if (!grid) {
        return;
    }

    state.cardMaps.forEach((map) => map.remove());
    state.cardMaps = [];
    grid.innerHTML = "";

    const visible = state.routes.filter(routeMatchesFilter);
    const count = byId("routes-count");
    if (count) {
        count.textContent = visible.length === state.routes.length
            ? `${state.routes.length} ${state.routes.length === 1 ? "Tour" : "Touren"} gespeichert`
            : `${visible.length} von ${state.routes.length} Touren`;
    }

    if (visible.length === 0) {
        grid.innerHTML = state.routes.length === 0
            ? emptyStateHtml({
                icon: "route",
                title: "Noch keine Touren",
                text: "Plane deine erste Tour auf der Karte, importiere eine GPX-Datei oder übernimm eine Tour aus der Galerie.",
                actions: [{ label: "Tour planen", href: "/app/map.html" }, { label: "Galerie öffnen", href: "/app/gallery.html" }]
            })
            : emptyStateHtml({
                icon: "filter",
                title: "Keine Treffer",
                text: "Keine Tour passt zu deiner Suche oder den Filtern. Setze die Filter zurück oder suche nach etwas anderem.",
                actions: [{ label: "Filter zurücksetzen", id: "routes-reset-filters" }]
            });
        byId("routes-reset-filters")?.addEventListener("click", resetRouteFilters);
        return;
    }

    visible.forEach((route) => appendRouteCard(grid, route, { editable: true }));
}

function appendRouteCard(grid, route, { editable }) {
    const favorite = state.favorites.has(route.id);
    const stops = routeWaypoints(route).map((w) => w.label).filter(Boolean);
    const facts = [`${toFixedNumber(Number(route.distanceKm))} km`];
    if (typeof route.durationMin === "number") facts.push(formatDuration(route.durationMin));
    if (route.elevationGain) facts.push(`${toFixedNumber(Number(route.elevationGain), 0)} hm`);
    const curve = curvinessLabel(route.curviness);
    if (curve) facts.push(`〰 ${curve.text}`);

    const info = state.ratings.get(route.id);
    const shareButton = editable && info?.mine ? `
        <button type="button" class="route-card__icon route-card__share ${info.shared ? "active" : ""}"
                data-share-route="${route.id}" title="${info.shared ? "Geteilt – Link anzeigen" : "Route teilen (Link / QR-Code)"}">🔗</button>` : "";

    const card = document.createElement("article");
    card.className = "route-card";
    card.innerHTML = `
        <div class="route-card__map">
            <div class="route-card__placeholder" aria-hidden="true">🏍</div>
        </div>
        ${editable ? `
        <button type="button" class="route-card__icon route-card__fav ${favorite ? "active" : ""}"
                data-favorite-route="${route.id}" title="${favorite ? "Aus Favoriten entfernen" : "Als Favorit merken"}">${favorite ? "★" : "☆"}</button>
        ${shareButton}
        ${info?.published ? '<span class="route-card__badge" title="In der öffentlichen Galerie">🌍 Galerie</span>' : ""}
        <a class="route-card__icon route-card__gpx" href="/api/routes/${route.id}/gpx" download
           title="Als GPX herunterladen (Navi, TomTom MyDrive, Garmin)" aria-label="Als GPX herunterladen">⬇</a>
        <button type="button" class="route-card__icon route-card__delete"
                data-delete-route="${route.id}" title="Route löschen">✕</button>` : ""}
        <a class="route-card__body" href="/app/map.html?route=${route.id}">
            <p class="route-card__facts"></p>
            <h3 class="route-card__title"></h3>
            <p class="route-card__sub"></p>
        </a>
        ${editable ? ratingMarkup(route.id) : ""}
    `;
    card.querySelector(".route-card__facts").textContent = facts.join("  |  ");
    card.querySelector(".route-card__title").textContent = route.name || `Route #${route.id}`;
    card.querySelector(".route-card__sub").textContent = stops.length
        ? stops.join(" – ")
        : (route.user?.username ? `Fahrer: ${route.user.username}` : "Manuell angelegt");

    grid.appendChild(card);
    const mapBox = card.querySelector(".route-card__map");
    mapBox.addEventListener("click", () => { window.location.href = `/app/map.html?route=${route.id}`; });
    drawCardMap(mapBox, route);
}

// ---------- Route teilen ----------

const shareState = { routeId: null, url: null };

async function openShareDialog(routeId) {
    const dialog = byId("share-dialog");
    if (!dialog) return;

    try {
        const link = await fetchJson(`/api/routes/${routeId}/share`, { method: "POST" });
        shareState.routeId = routeId;
        shareState.url = link.url;

        const route = state.routes.find((r) => r.id === routeId);
        byId("share-route-name").textContent = route?.name || `Route #${routeId}`;
        byId("share-url").value = link.url;
        // SVG kommt vom eigenen Server (ZXing), enthaelt nur Rechtecke
        byId("share-qr").innerHTML = link.qrSvg;
        byId("share-native").hidden = !navigator.share;
        byId("share-copy").textContent = "Kopieren";
        byId("share-publish").checked = Boolean(link.published);

        const info = state.ratings.get(routeId);
        if (info && !info.shared) {
            info.shared = true;
            renderRoutes();
        }
        dialog.showModal();
    } catch (error) {
        setStatus(`Teilen fehlgeschlagen: ${error.message}`, "error");
    }
}

function wireShareDialog() {
    const dialog = byId("share-dialog");
    if (!dialog) return;

    byId("share-copy").addEventListener("click", async () => {
        const input = byId("share-url");
        try {
            await navigator.clipboard.writeText(input.value);
        } catch {
            // ohne HTTPS gibt es keine Clipboard-API -> klassisch markieren und kopieren
            input.select();
            document.execCommand?.("copy");
        }
        byId("share-copy").textContent = "✓ Kopiert";
    });

    byId("share-native").addEventListener("click", () => {
        navigator.share?.({ title: byId("share-route-name").textContent, text: "Schau dir diese Motorradtour an:", url: shareState.url })
            .catch(() => {});
    });

    byId("share-revoke").addEventListener("click", async () => {
        if (!shareState.routeId || !window.confirm("Freigabe beenden? Der bisherige Link funktioniert dann nicht mehr.")) return;
        try {
            await fetchJson(`/api/routes/${shareState.routeId}/share`, { method: "DELETE" });
            const info = state.ratings.get(shareState.routeId);
            if (info) {
                info.shared = false;
                info.published = false;
            }
            dialog.close();
            renderRoutes();
            setStatus("Freigabe beendet, der Link ist ungültig.", "ok");
        } catch (error) {
            setStatus(`Freigabe konnte nicht beendet werden: ${error.message}`, "error");
        }
    });

    byId("share-publish").addEventListener("change", async (event) => {
        const checkbox = event.currentTarget;
        const published = checkbox.checked;
        if (!shareState.routeId) return;
        checkbox.disabled = true;
        try {
            const link = await fetchJson(`/api/routes/${shareState.routeId}/publish`, {
                method: "PUT",
                body: JSON.stringify({ published })
            });
            checkbox.checked = Boolean(link.published);
            const info = state.ratings.get(shareState.routeId);
            if (info) info.published = Boolean(link.published);
            renderRoutes();
            setStatus(published ? "Route ist jetzt in der Galerie zu finden." : "Route aus der Galerie genommen (Link bleibt gültig).", "ok");
        } catch (error) {
            checkbox.checked = !published;
            setStatus(`Galerie-Einstellung fehlgeschlagen: ${error.message}`, "error");
        } finally {
            checkbox.disabled = false;
        }
    });

    // Klick neben den Dialog schliesst ihn
    dialog.addEventListener("click", (event) => {
        if (event.target === dialog) dialog.close();
    });
}

function ratingMarkup(routeId) {
    const info = state.ratings.get(routeId);
    const mine = info?.myRating || 0;
    // absteigend im HTML, per row-reverse aufsteigend angezeigt (siehe .stars in styles.css)
    const stars = [5, 4, 3, 2, 1].map((n) => `
        <button type="button" class="star ${n <= mine ? "on" : ""}" data-rate-route="${routeId}" data-stars="${n}"
                title="${n} ${n === 1 ? "Stern" : "Sterne"}" aria-label="Mit ${n} ${n === 1 ? "Stern" : "Sternen"} bewerten">★</button>`).join("");
    const summary = info?.ratingCount
        ? `Ø ${toFixedNumber(info.averageRating)} (${info.ratingCount})`
        : "Noch nicht bewertet";
    return `<div class="route-card__rating"><div class="stars">${stars}</div><span>${summary}</span></div>`;
}

function updateRangeBounds() {
    const minInput = byId("routes-min");
    const maxInput = byId("routes-max");
    if (!minInput || !maxInput) return;

    const longest = Math.max(0, ...state.routes.map((r) => Number(r.distanceKm) || 0));
    const top = Math.max(50, Math.ceil(longest / 50) * 50);
    const wasAtTop = Number(maxInput.value) >= Number(maxInput.max);
    minInput.max = maxInput.max = String(top);
    if (wasAtTop) maxInput.value = String(top);
    syncRangeFilter();
}

function syncRangeFilter() {
    const minInput = byId("routes-min");
    const maxInput = byId("routes-max");
    let min = Number(minInput.value);
    let max = Number(maxInput.value);
    if (min > max) [min, max] = [max, min];

    const top = Number(maxInput.max);
    state.routeFilter.minKm = min;
    state.routeFilter.maxKm = max >= top ? Infinity : max;

    byId("routes-min-label").textContent = `${min} km`;
    byId("routes-max-label").textContent = max >= top ? `${top}+ km` : `${max} km`;
    const fill = byId("routes-range-fill");
    fill.style.left = `${(min / top) * 100}%`;
    fill.style.right = `${100 - (max / top) * 100}%`;
}

function resetRouteFilters() {
    const search = byId("routes-search");
    if (search) search.value = "";
    const minInput = byId("routes-min");
    const maxInput = byId("routes-max");
    if (minInput && maxInput) {
        minInput.value = minInput.min;
        maxInput.value = maxInput.max;
        syncRangeFilter();
    }
    document.querySelectorAll("[data-routes-filter]").forEach((chip) => {
        chip.classList.toggle("active", chip.dataset.routesFilter === "all");
    });
    state.routeFilter = { text: "", minKm: 0, maxKm: Infinity, onlyFavorites: false };
    renderRoutes();
}

function wireRouteFilters() {
    const search = byId("routes-search");
    if (!search) return;

    byId("routes-gpx-import")?.addEventListener("click", importGpxAsRoute);

    search.addEventListener("input", () => {
        state.routeFilter.text = search.value.trim().toLowerCase();
        renderRoutes();
    });

    ["routes-min", "routes-max"].forEach((id) => {
        byId(id).addEventListener("input", () => {
            syncRangeFilter();
            renderRoutes();
        });
    });

    document.querySelectorAll("[data-routes-filter]").forEach((chip) => {
        chip.addEventListener("click", () => {
            document.querySelectorAll("[data-routes-filter]").forEach((c) => c.classList.toggle("active", c === chip));
            state.routeFilter.onlyFavorites = chip.dataset.routesFilter === "favorites";
            renderRoutes();
        });
    });
}

function renderDashboard() {
    if (!byId("stat-users")) {
        return;
    }

    const totalDistance = state.routes.reduce((sum, route) => sum + (Number(route.distanceKm) || 0), 0);
    const totalElevation = state.routes.reduce((sum, route) => sum + (Number(route.elevationGain) || 0), 0);

    home.gaugeValues = {
        routes: { value: state.routes.length, min: 10, format: (v) => String(Math.round(v)) },
        distance: { value: totalDistance, min: 500, format: (v) => `${toFixedNumber(v)} km` },
        elevation: { value: totalElevation, min: 5000, format: (v) => `${toFixedNumber(v, 0)} hm` },
        users: { value: state.users.length, min: 5, format: (v) => String(Math.round(v)) }
    };
    if (home.cockpitVisible) runGauges();

    renderLatestRoutes();
}

// ===================== Startseite =====================

const home = {
    gaugeValues: null,
    cockpitVisible: false,
    reducedMotion: window.matchMedia?.("(prefers-reduced-motion: reduce)")?.matches ?? false
};

// Nächste "runde" Skalenobergrenze (1/2/5 * 10^n), damit der Tacho nie ganz am Anschlag steht
function niceMax(value, minimum) {
    const target = Math.max(minimum, value * 1.25);
    const magnitude = 10 ** Math.floor(Math.log10(target));
    const step = [1, 2, 5, 10].find((s) => s * magnitude >= target);
    return step * magnitude;
}

function buildGaugeTicks() {
    document.querySelectorAll(".gauge__ticks").forEach((group) => {
        let markup = "";
        for (let i = 0; i <= 20; i++) {
            const angle = (150 + i * 12) * Math.PI / 180;
            const major = i % 4 === 0;
            const inner = major ? 62 : 67;
            markup += `<line class="${major ? "major" : ""}" x1="${100 + inner * Math.cos(angle)}" y1="${100 + inner * Math.sin(angle)}"
                x2="${100 + 72 * Math.cos(angle)}" y2="${100 + 72 * Math.sin(angle)}"/>`;
        }
        group.innerHTML = markup;
    });
}

function setGauge(gauge, ratio) {
    const clamped = Math.max(0, Math.min(1, ratio));
    gauge.querySelector(".gauge__needle").style.transform = `rotate(${-120 + clamped * 240}deg)`;
    gauge.querySelector(".gauge__value").style.strokeDashoffset = String(100 - clamped * 100);
    gauge.classList.toggle("redline", clamped > 0.85);
}

function countUp(node, to, format, duration) {
    if (home.reducedMotion) {
        node.textContent = format(to);
        return;
    }
    const start = performance.now();
    const step = (now) => {
        const t = Math.min(1, (now - start) / duration);
        const eased = 1 - (1 - t) ** 3;
        node.textContent = format(to * eased);
        if (t < 1) requestAnimationFrame(step);
    };
    requestAnimationFrame(step);
}

// Wie beim Zuendung-An: Nadel schwingt einmal voll aus und faellt dann auf den echten Wert
function runGauges() {
    if (!home.gaugeValues) return;

    document.querySelectorAll(".gauge").forEach((gauge, index) => {
        const config = home.gaugeValues[gauge.dataset.gauge];
        if (!config) return;
        const ratio = config.value / niceMax(config.value, config.min);
        const readout = gauge.querySelector(".gauge__readout strong");

        if (home.reducedMotion) {
            setGauge(gauge, ratio);
            readout.textContent = config.format(config.value);
            return;
        }

        window.setTimeout(() => {
            gauge.classList.add("sweep");
            setGauge(gauge, 1);
            window.setTimeout(() => {
                gauge.classList.remove("sweep");
                setGauge(gauge, ratio);
                countUp(readout, config.value, config.format, 1100);
            }, 650);
        }, index * 140);
    });
}

function renderLatestRoutes() {
    const grid = byId("home-routes");
    if (!grid) return;

    state.cardMaps.forEach((map) => map.remove());
    state.cardMaps = [];
    grid.innerHTML = "";

    const latest = [...state.routes].sort((a, b) => b.id - a.id).slice(0, 3);
    if (latest.length === 0) {
        grid.innerHTML = emptyStateHtml({
            icon: "map",
            title: "Deine erste Tour wartet",
            text: "Setz Start und Ziel auf der Karte, lass Motograph eine Rundtour bauen oder lade eine GPX-Datei.",
            actions: [{ label: "Tour planen", href: "/app/map.html" }, { label: "Galerie entdecken", href: "/app/gallery.html" }]
        });
        return;
    }
    latest.forEach((route) => appendRouteCard(grid, route, { editable: false }));
}

function initRoadStory() {
    const path = byId("road-path");
    const trail = byId("road-trail");
    const bike = byId("road-bike");
    const section = byId("so-gehts");
    if (!path || !trail || !bike || !section) return;

    const length = path.getTotalLength();
    trail.style.strokeDasharray = String(length);
    const steps = [...section.querySelectorAll("[data-step]")];
    const thresholds = [0.1, 0.48, 0.86];

    const place = (progress) => {
        const at = Math.max(1, progress * length);
        const point = path.getPointAtLength(at);
        const behind = path.getPointAtLength(at - 1);
        const angle = Math.atan2(point.y - behind.y, point.x - behind.x) * 180 / Math.PI;
        bike.setAttribute("transform", `translate(${point.x} ${point.y}) rotate(${angle})`);
        trail.style.strokeDashoffset = String(length * (1 - progress));
        steps.forEach((step, i) => step.classList.toggle("active", progress >= thresholds[i]));
    };

    if (home.reducedMotion) {
        place(1);
        return;
    }

    let ticking = false;
    const update = () => {
        ticking = false;
        const rect = section.getBoundingClientRect();
        const viewport = window.innerHeight;
        // 0 wenn die Sektion unten reinkommt, 1 wenn sie etwas über der Mitte steht
        const progress = (viewport * 0.9 - rect.top) / (rect.height * 0.9);
        place(Math.max(0.02, Math.min(1, progress)));
    };

    window.addEventListener("scroll", () => {
        if (!ticking) {
            ticking = true;
            requestAnimationFrame(update);
        }
    }, { passive: true });
    window.addEventListener("resize", update);
    update();
}

function initHome() {
    if (currentPage !== "dashboard") return;

    buildGaugeTicks();
    initRoadStory();

    const cockpit = byId("cockpit");
    if (!cockpit || home.reducedMotion || !("IntersectionObserver" in window)) {
        home.cockpitVisible = true;
        return;
    }

    const observer = new IntersectionObserver((entries) => {
        if (entries.some((entry) => entry.isIntersecting)) {
            observer.disconnect();
            home.cockpitVisible = true;
            runGauges();
        }
    }, { threshold: 0.35 });
    observer.observe(cockpit);
}

async function refreshDashboard() {
    await Promise.all([loadUsers(), loadRoutes()]);
    renderDashboard();
}

async function refreshCurrentPageData() {
    if (currentPage === "dashboard") {
        await refreshDashboard();
        return;
    }

    if (currentPage === "users") {
        await loadRoutes();
        await loadUsers();
        return;
    }

    if (currentPage === "routes") {
        await Promise.all([loadUsers(), loadRoutes()]);
    }
}

function showView(target) {
    views.forEach((view) => {
        const element = byId(`view-${view}`);
        if (element) {
            element.classList.toggle("hidden", view !== target);
        }
    });

    document.querySelectorAll("[data-view]").forEach((button) => {
        button.classList.toggle("active", button.dataset.view === target);
    });

    if (target === "map") {
        ensureMapVisible();
    }
}

/** Neuer Reiter "Clubs" nach "Ausfahrten" (so muss nicht jede Seite einzeln angepasst werden) */
function ensureClubsTab() {
    const tabs = document.querySelector(".topbar-tabs");
    if (!tabs || tabs.querySelector('[data-page="clubs"]')) return;
    const rides = tabs.querySelector('[data-page="rides"]');
    const link = document.createElement("a");
    link.className = "topbar-tab";
    link.href = "/app/clubs.html";
    link.dataset.page = "clubs";
    link.textContent = "Clubs";
    if (rides) rides.after(link);
    else tabs.appendChild(link);
}

function wireNavigation() {
    ensureClubsTab();
    const activePage = NAV_PAGE_ALIAS[currentPage] || currentPage;
    document.querySelectorAll(".topbar-tab").forEach((link) => {
        const linkPage = link.dataset.page || "";
        const isActive = linkPage === activePage;
        link.classList.toggle("active", isActive);
        if (isActive) {
            link.setAttribute("aria-current", "page");
        } else {
            link.removeAttribute("aria-current");
        }
    });
    renderBottomNav();
}

// ---------- Handy: Tab-Leiste unten, Konto-Menue, Bottom-Sheet ----------

const MOBILE_QUERY = "(max-width: 760px)";

const NAV_ICONS = {
    dashboard: '<path d="M4 15a8 8 0 1 1 16 0"/><path d="M12 15l4-5"/><circle cx="12" cy="15" r="1.4"/><path d="M4 19h16"/>',
    map: '<path d="M9 4 3 6v14l6-2 6 2 6-2V4l-6 2-6-2z"/><path d="M9 4v14M15 6v14"/>',
    routes: '<circle cx="6" cy="18" r="2.2"/><circle cx="18" cy="6" r="2.2"/><path d="M8 18h7.5a3.5 3.5 0 0 0 0-7h-7a3.5 3.5 0 0 1 0-7H16"/>',
    rides: '<path d="M4 21V4"/><path d="M4 4h12l-2 4 2 4H4"/>',
    gallery: '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"/>',
    users: '<circle cx="9" cy="8" r="3.4"/><path d="M3 20a6 6 0 0 1 12 0"/><path d="M16 4.5a3.2 3.2 0 0 1 0 6.2M18 14.5a5.5 5.5 0 0 1 3 5.5"/>'
};

// Live-Karte und Rückblick gehoeren zu den Ausfahrten, das Profil zu den Fahrern
const NAV_PAGE_ALIAS = { live: "rides", trip: "rides", profile: "users" };
// Mobil passen 5 Tabs in die Leiste, "Fahrer" und "Clubs" stehen dort im Konto-Menue
const BOTTOM_NAV_SKIP = new Set(["users", "clubs"]);

function renderBottomNav() {
    const tabs = [...document.querySelectorAll(".topbar-tabs .topbar-tab")];
    if (!tabs.length || document.querySelector(".bottom-nav")) return;

    const activePage = NAV_PAGE_ALIAS[currentPage] || currentPage;
    const nav = document.createElement("nav");
    nav.className = "bottom-nav";
    nav.setAttribute("aria-label", "Hauptnavigation");
    tabs.forEach((tab) => {
        const page = tab.dataset.page || "";
        if (BOTTOM_NAV_SKIP.has(page)) return;
        const item = document.createElement("a");
        item.className = "bottom-nav__item";
        item.href = tab.getAttribute("href");
        item.innerHTML = `<span class="bottom-nav__icon" aria-hidden="true"><svg viewBox="0 0 24 24">${NAV_ICONS[page] || ""}</svg></span>`;
        const label = document.createElement("span");
        label.textContent = tab.textContent.trim();
        item.appendChild(label);
        if (page === activePage) {
            item.classList.add("active");
            item.setAttribute("aria-current", "page");
        }
        nav.appendChild(item);
    });
    document.body.appendChild(nav);
}

function renderAccountToggle(me) {
    const topbar = document.querySelector(".topbar");
    const actions = topbar?.querySelector(".top-actions");
    if (!actions) return;

    let toggle = topbar.querySelector(".account-toggle");
    if (!toggle) {
        toggle = document.createElement("button");
        toggle.type = "button";
        toggle.className = "account-toggle";
        toggle.setAttribute("aria-haspopup", "true");
        toggle.setAttribute("aria-expanded", "false");
        topbar.insertBefore(toggle, actions);

        const setOpen = (open) => {
            topbar.classList.toggle("account-open", open);
            toggle.setAttribute("aria-expanded", String(open));
        };
        toggle.addEventListener("click", (event) => {
            event.stopPropagation();
            setOpen(!topbar.classList.contains("account-open"));
        });
        document.addEventListener("click", (event) => {
            if (!topbar.classList.contains("account-open")) return;
            if (event.target instanceof Node && actions.contains(event.target)) return;
            setOpen(false);
        });
        document.addEventListener("keydown", (event) => {
            if (event.key === "Escape") setOpen(false);
        });
    }
    const name = me?.username || "?";
    toggle.textContent = name.charAt(0);
    toggle.title = `Konto: ${name}`;
    toggle.setAttribute("aria-label", `Konto-Menü (${name})`);
}

// Kopfzeile des Karten-Panels ist mobil der Griff zum Auf-/Zuklappen
function wireMapSheet() {
    const head = document.querySelector(".map-panel__head");
    const toggle = byId("map-panel-toggle");
    if (!head || !toggle) return;
    head.addEventListener("click", (event) => {
        if (!window.matchMedia(MOBILE_QUERY).matches) return;
        if (event.target instanceof Element && event.target.closest("button, a, input, select")) return;
        toggle.click();
    });
}

function wireUserForm() {
    const form = byId("user-form");
    if (!form) {
        return;
    }

    form.addEventListener("submit", async (event) => {
        event.preventDefault();

        const payload = {
            username: byId("user-username").value.trim(),
            email: byId("user-email").value.trim(),
            password: byId("user-password").value.trim()
        };

        try {
            await fetchJson("/api/users", {
                method: "POST",
                body: JSON.stringify(payload)
            });
            form.reset();
            await refreshCurrentPageData();
            setStatus("Benutzer erfolgreich gespeichert.", "ok");
        } catch (error) {
            setStatus(`Fehler beim Speichern des Benutzers: ${error.message}`, "error");
        }
    });

    const grid = byId("users-grid");
    if (!grid) {
        return;
    }

    grid.addEventListener("click", async (event) => {
        const target = event.target instanceof Element ? event.target.closest("button") : null;
        const userId = target?.dataset.deleteUser;
        if (!userId || !window.confirm("Diesen Fahrer wirklich löschen? Die Touren bleiben erhalten, nur ohne Fahrer.")) {
            return;
        }

        try {
            await fetchJson(`/api/users/${userId}`, { method: "DELETE" });
            await refreshCurrentPageData();
            setStatus(`Benutzer #${userId} gelöscht.`, "ok");
        } catch (error) {
            setStatus(`Fehler beim Löschen: ${error.message}`, "error");
        }
    });
}

function wireRouteForm() {
    const form = byId("route-form");
    if (!form) {
        return;
    }

    form.addEventListener("submit", async (event) => {
        event.preventDefault();

        const selectedUserId = byId("route-user").value;
        const payload = {
            name: byId("route-name").value.trim(),
            distanceKm: Number(byId("route-distance").value),
            elevationGain: Number(byId("route-elevation").value),
            user: selectedUserId ? { id: Number(selectedUserId) } : null
        };

        try {
            await fetchJson("/api/routes", {
                method: "POST",
                body: JSON.stringify(payload)
            });
            form.reset();
            await refreshCurrentPageData();
            setStatus("Route erfolgreich gespeichert.", "ok");
        } catch (error) {
            setStatus(`Fehler beim Speichern der Route: ${error.message}`, "error");
        }
    });

    const grid = byId("routes-grid");
    if (!grid) {
        return;
    }

    grid.addEventListener("click", async (event) => {
        const target = event.target instanceof Element ? event.target.closest("button") : null;
        if (!target) {
            return;
        }

        const rateId = target.dataset.rateRoute;
        if (rateId) {
            const stars = Number(target.dataset.stars);
            try {
                const overview = await fetchJson(`/api/routes/${rateId}/rating`, {
                    method: "POST",
                    body: JSON.stringify({ stars })
                });
                state.ratings.set(overview.id, overview);
                target.closest(".route-card__rating").outerHTML = ratingMarkup(overview.id);
                setStatus(`Mit ${stars} ${stars === 1 ? "Stern" : "Sternen"} bewertet.`, "ok");
            } catch (error) {
                setStatus(`Bewertung fehlgeschlagen: ${error.message}`, "error");
            }
            return;
        }

        const shareId = target.dataset.shareRoute;
        if (shareId) {
            await openShareDialog(Number(shareId));
            return;
        }

        const favoriteId = target.dataset.favoriteRoute;
        if (favoriteId) {
            const id = Number(favoriteId);
            const isFavorite = state.favorites.has(id);
            try {
                await fetchJson(`/api/routes/${id}/favorite`, { method: isFavorite ? "DELETE" : "POST" });
                if (isFavorite) state.favorites.delete(id); else state.favorites.add(id);
                renderRoutes();
                setStatus(isFavorite ? "Aus Favoriten entfernt." : "Als Favorit gemerkt.", "ok");
            } catch (error) {
                setStatus(`Favorit konnte nicht gespeichert werden: ${error.message}`, "error");
            }
            return;
        }

        const routeId = target.dataset.deleteRoute;
        if (!routeId || !window.confirm("Diese Route wirklich löschen?")) {
            return;
        }

        try {
            await fetchJson(`/api/routes/${routeId}`, { method: "DELETE" });
            await refreshCurrentPageData();
            setStatus(`Route #${routeId} gelöscht.`, "ok");
        } catch (error) {
            setStatus(`Fehler beim Löschen: ${error.message}`, "error");
        }
    });
}

async function boot() {
    registerServiceWorker();
    initScrollEffects();
    initHome();
    wireNavigation();
    wireMapSheet();
    wireMapControls();
    wireUserForm();
    wireRouteForm();
    wireRouteFilters();
    wireShareDialog();

    try {
        await loadCurrentUser();

        if (currentPage === "dashboard") {
            await refreshDashboard();
        } else if (currentPage === "users") {
            await loadRoutes();
            await loadUsers();
        } else if (currentPage === "routes") {
            await Promise.all([loadUsers(), loadRoutes()]);
        } else if (currentPage === "map") {
            initMap();
        }

        setStatus("", "");
    } catch (error) {
        setStatus(`Initialer Ladevorgang fehlgeschlagen: ${error.message}`, "error");
    }
}

boot();