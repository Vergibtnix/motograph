const state = {
    users: [],
    routes: [],
    map: {
        instance: null,
        currentLocation: null,
        destination: null,
        waypoints: [],
        currentMarker: null,
        destinationMarker: null,
        waypointMarkers: [],
        routeLine: null,
        defaultCenter: [47.4, 11.3],
        defaultZoom: 8
    }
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

function haversineDistanceKm(a, b) {
    const toRadians = (value) => (value * Math.PI) / 180;
    const radius = 6371;
    const lat1 = toRadians(a.lat);
    const lat2 = toRadians(b.lat);
    const deltaLat = toRadians(b.lat - a.lat);
    const deltaLng = toRadians(b.lng - a.lng);
    const sinLat = Math.sin(deltaLat / 2);
    const sinLng = Math.sin(deltaLng / 2);
    const h = sinLat * sinLat + Math.cos(lat1) * Math.cos(lat2) * sinLng * sinLng;
    return 2 * radius * Math.asin(Math.min(1, Math.sqrt(h)));
}

function getMapPoints() {
    const points = [];
    if (state.map.currentLocation) points.push(state.map.currentLocation);
    points.push(...state.map.waypoints);
    if (state.map.destination) points.push(state.map.destination);
    return points;
}

function calculateRouteDistanceKm(points) {
    return points.reduce((sum, point, index) => {
        if (index === 0) return sum;
        return sum + haversineDistanceKm(points[index - 1], point);
    }, 0);
}

function updateMapSummary() {
    const points = getMapPoints();
    const distance = calculateRouteDistanceKm(points);

    const pointsNode = byId("map-points");
    const distanceNode = byId("map-distance");
    if (pointsNode) {
        pointsNode.textContent = String(points.length);
    }
    if (distanceNode) {
        distanceNode.textContent = `${toFixedNumber(distance)} km`;
    }
}

function clearMapLayers() {
    const map = state.map.instance;
    if (!map) {
        return;
    }

    [state.map.currentMarker, state.map.destinationMarker, ...state.map.waypointMarkers].forEach((marker) => {
        if (marker) {
            marker.remove();
        }
    });

    state.map.currentMarker = null;
    state.map.destinationMarker = null;
    state.map.waypointMarkers = [];

    if (state.map.routeLine) {
        state.map.routeLine.remove();
        state.map.routeLine = null;
    }
}

function redrawRoute() {
    const map = state.map.instance;
    if (!map) {
        return;
    }

    if (state.map.routeLine) {
        state.map.routeLine.remove();
        state.map.routeLine = null;
    }

    const points = getMapPoints();
    if (points.length >= 2) {
        state.map.routeLine = L.polyline(points.map((point) => [point.lat, point.lng]), {
            color: "#0ea5e9",
            weight: 4,
            opacity: 0.92
        }).addTo(map);
        map.fitBounds(state.map.routeLine.getBounds(), { padding: [30, 30] });
    } else if (points.length === 1) {
        map.setView([points[0].lat, points[0].lng], Math.max(map.getZoom(), 11));
    }

    updateMapSummary();
}

function setCurrentLocation(lat, lng, label = "Aktueller Standort") {
    if (!state.map.instance) {
        return;
    }

    state.map.currentLocation = { lat, lng };
    if (state.map.currentMarker) {
        state.map.currentMarker.remove();
    }

    state.map.currentMarker = L.marker([lat, lng], { title: label }).addTo(state.map.instance).bindPopup(label);
    redrawRoute();
}

function setDestination(lat, lng, label = "Ziel") {
    if (!state.map.instance) {
        return;
    }

    state.map.destination = { lat, lng };
    if (state.map.destinationMarker) {
        state.map.destinationMarker.remove();
    }

    state.map.destinationMarker = L.marker([lat, lng], { title: label }).addTo(state.map.instance).bindPopup(label);
    redrawRoute();
}

function addWaypoint(lat, lng) {
    if (!state.map.instance) {
        return;
    }

    const waypoint = { lat, lng };
    state.map.waypoints.push(waypoint);
    const marker = L.marker([lat, lng], { title: `Zwischenziel ${state.map.waypoints.length}` })
        .addTo(state.map.instance)
        .bindPopup(`Zwischenziel ${state.map.waypoints.length}`);
    state.map.waypointMarkers.push(marker);
    redrawRoute();
}

function resetMapPlanner() {
    if (!state.map.instance) {
        return;
    }

    clearMapLayers();
    state.map.currentLocation = null;
    state.map.destination = null;
    state.map.waypoints = [];
    state.map.instance.setView(state.map.defaultCenter, state.map.defaultZoom);
    updateMapSummary();
    setStatus("Karte zurückgesetzt.", "ok");
}

function initMap() {
    if (state.map.instance || typeof window.L === "undefined") {
        return;
    }

    const mapContainer = byId("tour-map");
    if (!mapContainer) {
        return;
    }

    const map = L.map(mapContainer, { zoomControl: false }).setView(state.map.defaultCenter, state.map.defaultZoom);
    L.control.zoom({ position: "bottomright" }).addTo(map);
    L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
        maxZoom: 19,
        attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noreferrer">OpenStreetMap</a> contributors'
    }).addTo(map);

    map.on("click", (event) => addWaypoint(event.latlng.lat, event.latlng.lng));
    state.map.instance = map;
    updateMapSummary();

    window.setTimeout(() => map.invalidateSize(), 50);
}

function ensureMapVisible() {
    initMap();
    if (state.map.instance) {
        window.setTimeout(() => state.map.instance.invalidateSize(), 60);
    }
}

async function locateCurrentPosition() {
    if (!navigator.geolocation) {
        setStatus("Geolocation wird von diesem Browser nicht unterstützt.", "error");
        return;
    }

    setStatus("Standort wird ermittelt...", "");
    navigator.geolocation.getCurrentPosition(
        (position) => {
            const { latitude, longitude } = position.coords;
            setCurrentLocation(latitude, longitude, "Dein Standort");
            state.map.instance?.setView([latitude, longitude], 13);
            setStatus("Standort gesetzt.", "ok");
        },
        (error) => {
            setStatus(`Standort konnte nicht ermittelt werden: ${error.message}`, "error");
        },
        { enableHighAccuracy: true, timeout: 10000 }
    );
}

async function searchOnMap(query) {
    const normalized = query.trim();
    if (!normalized) {
        setStatus("Bitte einen Ort oder eine Adresse eingeben.", "error");
        return;
    }

    setStatus(`Suche nach ${normalized}...`, "");
    const response = await fetch(`https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&q=${encodeURIComponent(normalized)}`, {
        headers: { Accept: "application/json" }
    });

    if (!response.ok) {
        throw new Error(`HTTP ${response.status}`);
    }

    const results = await response.json();
    if (!Array.isArray(results) || results.length === 0) {
        throw new Error("Kein Treffer gefunden");
    }

    const match = results[0];
    const lat = Number(match.lat);
    const lng = Number(match.lon);
    setDestination(lat, lng, match.display_name || normalized);
    state.map.instance?.setView([lat, lng], 13);
    setStatus(`Ziel gesetzt: ${match.display_name || normalized}`, "ok");
}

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

function wireMapControls() {
    const searchForm = byId("map-search-form");
    if (!searchForm && !byId("map-locate") && !byId("map-reset")) {
        return;
    }

    searchForm?.addEventListener("submit", async (event) => {
        event.preventDefault();
        try {
            initMap();
            await searchOnMap(byId("map-search-input").value);
        } catch (error) {
            setStatus(`Suche fehlgeschlagen: ${error.message}`, "error");
        }
    });

    byId("map-locate")?.addEventListener("click", async () => {
        initMap();
        await locateCurrentPosition();
    });

    byId("map-reset")?.addEventListener("click", () => {
        initMap();
        resetMapPlanner();
    });

    byId("tour-map")?.addEventListener("click", () => {
        updateMapSummary();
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
