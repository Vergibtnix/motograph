const state = {
    users: [],
    routes: []
};

const views = ["dashboard", "map", "users", "routes", "gpx"];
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
    defaultZoom: 8
};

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

    const saveButton = byId("route-save");
    if (saveButton) saveButton.disabled = !result;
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

        // Drag & Drop nur ueber den Griff, damit Text im Feld markierbar bleibt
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

async function geocode(query) {
    const response = await fetch(
        `https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&accept-language=de&q=${encodeURIComponent(query)}`,
        { headers: { Accept: "application/json" } }
    );
    if (!response.ok) throw new Error(`HTTP ${response.status}`);

    const results = await response.json();
    if (!Array.isArray(results) || results.length === 0) throw new Error("Kein Treffer gefunden");

    const match = results[0];
    return { lat: Number(match.lat), lng: Number(match.lon), label: shortLabel(match.display_name || query) };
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
}

function drawLine(geometry, fit = true) {
    clearLine();
    if (!planner.map || !Array.isArray(geometry) || geometry.length === 0) return;

    planner.line = L.polyline(geometry.map(([lng, lat]) => [lat, lng]), {
        color: "#0ea5e9",
        weight: 5,
        opacity: 0.92
    }).addTo(planner.map);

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
        return;
    }

    try {
        setStatus("Route wird berechnet...");
        const result = await fetchJson("/api/routing/calculate", {
            method: "POST",
            body: JSON.stringify({ points: points.map((p) => ({ lat: p.lat, lng: p.lng })) })
        });
        if (seq !== planner.requestSeq) return; // veraltete Antwort
        planner.result = result;
        drawLine(result.geometry, fit);
        updateSummary();
        setStatus("Route berechnet.", "ok");
    } catch (error) {
        if (seq !== planner.requestSeq) return;
        planner.result = null;
        clearLine();
        updateSummary();
        setStatus(`Routenberechnung fehlgeschlagen: ${error.message}`, "error");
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
                elevationGain: 0,
                durationMin: planner.result.durationMin,
                waypointsJson: JSON.stringify(stops),
                geometryJson: JSON.stringify(planner.result.geometry)
            })
        });
        setStatus(`Route "${saved.name}" gespeichert.`, "ok");
    } catch (error) {
        setStatus(`Speichern fehlgeschlagen: ${error.message}`, "error");
    }
}

async function loadRouteFromQuery() {
    const id = new URLSearchParams(window.location.search).get("route");
    if (!id) return;

    try {
        const route = await fetchJson(`/api/routes/${id}`);
        const waypoints = JSON.parse(route.waypointsJson || "[]");

        planner.stops = waypoints.map((w) => ({ ...newStop(w.label), lat: w.lat, lng: w.lng }));
        while (planner.stops.length < 2) planner.stops.push(newStop());

        byId("route-save-name").value = route.name || "";
        renderStops();
        refreshMarkers();

        if (route.geometryJson) {
            planner.result = {
                distanceKm: route.distanceKm,
                durationMin: route.durationMin,
                geometry: JSON.parse(route.geometryJson)
            };
            drawLine(planner.result.geometry, true);
        } else {
            scheduleRouting();
        }
        updateSummary();
        setStatus(`Route "${route.name}" geladen.`, "ok");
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
    byId("route-save-name").value = "";
    planner.map?.setView(planner.defaultCenter, planner.defaultZoom);
    setStatus("Route entfernt.", "ok");
}

function initMap() {
    if (planner.map || typeof window.L === "undefined") return;

    const container = byId("tour-map");
    if (!container) return;

    const map = L.map(container, { zoomControl: false }).setView(planner.defaultCenter, planner.defaultZoom);
    L.control.zoom({ position: "bottomright" }).addTo(map);
    L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
        maxZoom: 19,
        attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noreferrer">OpenStreetMap</a> contributors'
    }).addTo(map);

    map.on("click", (event) => placeOnMap(event.latlng.lat, event.latlng.lng));
    planner.map = map;

    planner.stops = [newStop(), newStop()];
    renderStops();
    updateSummary();
    window.setTimeout(() => map.invalidateSize(), 50);

    loadRouteFromQuery();
}

function ensureMapVisible() {
    initMap();
    if (planner.map) {
        window.setTimeout(() => planner.map.invalidateSize(), 60);
    }
}

function locateCurrentPosition() {
    if (!navigator.geolocation) {
        setStatus("Geolocation wird von diesem Browser nicht unterstuetzt.", "error");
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

    byId("stop-add")?.addEventListener("click", addViaStop);
    byId("route-save")?.addEventListener("click", saveRoute);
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

async function fetchJson(url, options = {}) {
    const response = await fetch(url, {
        headers: { "Content-Type": "application/json" },
        ...options
    });

    if (!response.ok) {
        const text = await response.text();
        throw new Error(`HTTP ${response.status}: ${text || "Unbekannter Fehler"}`);
    }

    return response.status === 204 ? null : response.json();
}

async function loadUsers() {
    state.users = await fetchJson("/api/users");
    renderUsers();
    renderUserSelect();
}

async function loadRoutes() {
    state.routes = await fetchJson("/api/routes");
    renderRoutes();
}

function renderUsers() {
    const tbody = byId("users-table");
    if (!tbody) {
        return;
    }

    tbody.innerHTML = "";

    state.users.forEach((user) => {
        const tr = document.createElement("tr");
        tr.innerHTML = `
            <td>${user.id}</td>
            <td>${user.username || ""}</td>
            <td>${user.email || ""}</td>
            <td><button class="action-danger" data-delete-user="${user.id}">Loeschen</button></td>
        `;
        tbody.appendChild(tr);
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

function renderRoutes() {
    const tbody = byId("routes-table");
    if (!tbody) {
        return;
    }

    tbody.innerHTML = "";

    state.routes.forEach((route) => {
        const tr = document.createElement("tr");
        tr.innerHTML = `
            <td>${route.id}</td>
            <td>${route.name || ""}</td>
            <td>${toFixedNumber(route.distanceKm)}</td>
            <td>${toFixedNumber(route.elevationGain, 0)}</td>
            <td>${route.user?.username || "-"}</td>
            <td><button class="action-danger" data-delete-route="${route.id}">Loeschen</button></td>
        `;
        tbody.appendChild(tr);
    });
}

function renderDashboard() {
    if (!byId("stat-users")) {
        return;
    }

    const totalDistance = state.routes.reduce((sum, route) => sum + (Number(route.distanceKm) || 0), 0);
    const totalElevation = state.routes.reduce((sum, route) => sum + (Number(route.elevationGain) || 0), 0);

    byId("stat-users").textContent = String(state.users.length);
    byId("stat-routes").textContent = String(state.routes.length);
    byId("stat-distance").textContent = `${toFixedNumber(totalDistance)} km`;
    byId("stat-elevation").textContent = `${toFixedNumber(totalElevation, 0)} hm`;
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

function wireNavigation() {
    document.querySelectorAll(".topbar-tab").forEach((link) => {
        const linkPage = link.dataset.page || "";
        const isActive = linkPage === currentPage;
        link.classList.toggle("active", isActive);
        if (isActive) {
            link.setAttribute("aria-current", "page");
        } else {
            link.removeAttribute("aria-current");
        }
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

    const table = byId("users-table");
    if (!table) {
        return;
    }

    table.addEventListener("click", async (event) => {
        const target = event.target;
        if (!(target instanceof HTMLButtonElement)) {
            return;
        }

        const userId = target.dataset.deleteUser;
        if (!userId) {
            return;
        }

        try {
            await fetchJson(`/api/users/${userId}`, { method: "DELETE" });
            await refreshCurrentPageData();
            setStatus(`Benutzer #${userId} geloescht.`, "ok");
        } catch (error) {
            setStatus(`Fehler beim Loeschen: ${error.message}`, "error");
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

    const table = byId("routes-table");
    if (!table) {
        return;
    }

    table.addEventListener("click", async (event) => {
        const target = event.target;
        if (!(target instanceof HTMLButtonElement)) {
            return;
        }

        const routeId = target.dataset.deleteRoute;
        if (!routeId) {
            return;
        }

        try {
            await fetchJson(`/api/routes/${routeId}`, { method: "DELETE" });
            await refreshCurrentPageData();
            setStatus(`Route #${routeId} geloescht.`, "ok");
        } catch (error) {
            setStatus(`Fehler beim Loeschen: ${error.message}`, "error");
        }
    });
}

function wireGpxActions() {
    const uploadForm = byId("gpx-upload-form");
    const trackForm = byId("track-form");

    if (!uploadForm && !trackForm) {
        return;
    }

    uploadForm?.addEventListener("submit", async (event) => {
        event.preventDefault();

        const fileInput = byId("gpx-file");
        if (!(fileInput instanceof HTMLInputElement) || !fileInput.files || fileInput.files.length === 0) {
            setStatus("Bitte eine GPX-Datei auswaehlen.", "error");
            return;
        }

        const formData = new FormData();
        formData.append("file", fileInput.files[0]);

        try {
            const response = await fetch("/api/gpx/upload", {
                method: "POST",
                body: formData
            });

            const text = await response.text();
            if (!response.ok) {
                setStatus(`Fehler beim GPX-Upload: HTTP ${response.status}: ${text}`, "error");
                return;
            }

            byId("gpx-output").textContent = text;
            setStatus("GPX-Upload erfolgreich.", "ok");
        } catch (error) {
            setStatus(`Fehler beim GPX-Upload: ${error.message}`, "error");
        }
    });

    trackForm?.addEventListener("submit", async (event) => {
        event.preventDefault();

        const id = byId("track-id").value;
        try {
            const track = await fetchJson(`/api/gpx/track/${id}`);
            byId("gpx-output").textContent = JSON.stringify(track, null, 2);
            setStatus(`Track #${id} geladen.`, "ok");
        } catch (error) {
            setStatus(`Track konnte nicht geladen werden: ${error.message}`, "error");
        }
    });
}

async function boot() {
    initScrollEffects();
    wireNavigation();
    wireMapControls();
    wireUserForm();
    wireRouteForm();
    wireGpxActions();

    try {
        if (currentPage === "dashboard") {
            await refreshDashboard();
        } else if (currentPage === "users") {
            await loadUsers();
        } else if (currentPage === "routes") {
            await Promise.all([loadUsers(), loadRoutes()]);
        } else if (currentPage === "map") {
            initMap();
        }

        setStatus("Frontend bereit.", "ok");
    } catch (error) {
        setStatus(`Initialer Ladevorgang fehlgeschlagen: ${error.message}`, "error");
    }
}

boot();