// ===================== Gruppen-Livekarte (live.html) =====================
// Nutzt aus app.js: byId, fetchJson, setStatus, haversineKm, toFixedNumber, avatarHue, parseJson, currentPage
// Server: WebSocket /ws/live?ride={id} (LiveRideSocketHandler)

const group = {
    rideId: null,
    ride: null,
    meId: null,
    map: null,
    markers: new Map(), // userId -> Leaflet-Marker
    socket: null,
    retries: 0,
    closedByUs: false,
    watchId: null,
    lastSent: { at: 0, lat: null, lng: null },
    follow: false,
    fitted: false,
    snapshot: null,
    dropped: new Set(), // wer schon als abgehaengt gemeldet wurde
    sim: null,
    wakeLock: null,
    geometry: []
};

const GROUP_SEND_MS = 3000;     // hoechstens alle 3 s senden ...
const GROUP_SEND_MOVE_KM = 0.025; // ... ausser man ist > 25 m weiter

const RIDER_STATUS = {
    lead: { text: "vorne", order: 0 },
    ok: { text: "dabei", order: 1 },
    dropped: { text: "abgehängt", order: 2 },
    off: { text: "abseits der Route", order: 3 },
    stale: { text: "Signal weg", order: 4 },
    waiting: { text: "wartet auf GPS", order: 5 },
    offline: { text: "offline", order: 6 }
};

function initials(name) {
    return (name || "?").split(/[\s._-]+/).filter(Boolean).slice(0, 2).map((p) => p[0].toUpperCase()).join("") || "?";
}

function ago(ms) {
    const seconds = Math.max(0, Math.round(ms / 1000));
    if (seconds < 60) return `vor ${seconds} s`;
    const minutes = Math.round(seconds / 60);
    return minutes < 60 ? `vor ${minutes} min` : `vor ${Math.round(minutes / 60)} h`;
}

// ---------- Verbindung ----------

function setConnection(state, text) {
    const conn = byId("live-conn");
    conn.dataset.state = state;
    byId("live-conn-text").textContent = text;
}

function connectGroup() {
    const protocol = window.location.protocol === "https:" ? "wss" : "ws";
    const socket = new WebSocket(`${protocol}://${window.location.host}/ws/live?ride=${group.rideId}`);
    group.socket = socket;
    setConnection("connecting", "Verbinde…");

    socket.addEventListener("open", () => {
        group.retries = 0;
        setConnection("open", "Live verbunden");
        // Letzte bekannte Position gleich wieder melden
        if (group.lastSent.lat != null) sendRaw(group.lastSent.lat, group.lastSent.lng, null, null, null);
    });

    socket.addEventListener("message", (event) => {
        let data;
        try {
            data = JSON.parse(event.data);
        } catch {
            return;
        }
        if (data.type === "riders") renderGroup(data);
    });

    socket.addEventListener("close", (event) => {
        if (group.socket !== socket || group.closedByUs) return;
        if (event.reason === "Ausfahrt geloescht") {
            setConnection("closed", "Die Ausfahrt wurde gelöscht.");
            return;
        }
        // Funkloch: mit wachsender Pause neu verbinden (max. 30 s)
        const delay = Math.min(30, 2 ** group.retries) * 1000;
        group.retries++;
        setConnection("closed", `Getrennt – neuer Versuch in ${Math.round(delay / 1000)} s`);
        window.setTimeout(() => {
            if (!group.closedByUs) connectGroup();
        }, delay);
    });
}

function sendRaw(lat, lng, speed, heading, accuracy) {
    if (group.socket?.readyState !== WebSocket.OPEN) return;
    group.socket.send(JSON.stringify({ type: "pos", lat, lng, speed, heading, accuracy }));
}

function sendPosition(coords) {
    const { latitude: lat, longitude: lng, speed, heading, accuracy } = coords;
    const now = Date.now();
    const last = group.lastSent;
    const moved = last.lat == null ? Infinity : haversineKm(last.lat, last.lng, lat, lng);
    if (now - last.at < GROUP_SEND_MS && moved < GROUP_SEND_MOVE_KM) return;

    group.lastSent = { at: now, lat, lng };
    sendRaw(lat, lng,
        typeof speed === "number" && speed >= 0 ? speed * 3.6 : null,
        typeof heading === "number" && !Number.isNaN(heading) ? heading : null,
        typeof accuracy === "number" ? accuracy : null);

    if (group.follow) group.map.panTo([lat, lng]);
}

// ---------- Eigenen Standort teilen ----------

async function keepScreenOn() {
    try {
        group.wakeLock = await navigator.wakeLock?.request("screen");
    } catch {
        // nicht schlimm
    }
}

function toggleSharing() {
    if (group.watchId != null || group.sim) {
        stopSharing();
        return;
    }
    if (new URLSearchParams(window.location.search).has("sim")) {
        startSimulation();
    } else if (!navigator.geolocation) {
        setStatus("Dieser Browser kann den Standort nicht ermitteln.", "error");
        return;
    } else {
        group.watchId = navigator.geolocation.watchPosition(
            (position) => sendPosition(position.coords),
            (error) => {
                stopSharing();
                setStatus(error.code === error.PERMISSION_DENIED
                    ? "Standortfreigabe verweigert. Auf dem Handy braucht es HTTPS (oder localhost)."
                    : "Standort nicht verfügbar.", "error");
            },
            { enableHighAccuracy: true, maximumAge: 5000, timeout: 20000 }
        );
    }
    keepScreenOn();
    renderShareButton();
    setStatus("Dein Standort wird mit der Gruppe geteilt.", "ok");
}

function stopSharing() {
    if (group.watchId != null) navigator.geolocation.clearWatch(group.watchId);
    group.watchId = null;
    if (group.sim) window.clearInterval(group.sim.timer);
    group.sim = null;
    group.wakeLock?.release?.().catch(() => {});
    group.wakeLock = null;
    renderShareButton();
    setStatus("Standort wird nicht mehr geteilt.", "ok");
}

function renderShareButton() {
    const sharing = group.watchId != null || group.sim;
    const button = byId("live-share");
    button.textContent = sharing ? "⏹ Teilen beenden" : "📍 Meinen Standort teilen";
    button.classList.toggle("active", Boolean(sharing));
}

/** live.html?ride=1&sim: faehrt die Route mit ~70 km/h ab (zum Testen am PC) */
function startSimulation() {
    if (group.geometry.length < 2) {
        setStatus("Simulation braucht eine Route an der Ausfahrt.", "error");
        return;
    }
    const kmPerTick = 70 / 3600 * 2; // alle 2 s
    const cumulative = cumulativeKm(group.geometry);
    let km = 0;
    group.sim = {
        timer: window.setInterval(() => {
            km = Math.min(km + kmPerTick, cumulative.at(-1));
            let i = cumulative.findIndex((value) => value >= km);
            if (i <= 0) i = 1;
            const t = (km - cumulative[i - 1]) / ((cumulative[i] - cumulative[i - 1]) || 1);
            const [lng1, lat1] = group.geometry[i - 1];
            const [lng2, lat2] = group.geometry[i];
            group.lastSent.at = 0; // Simulation nicht drosseln
            sendPosition({ latitude: lat1 + (lat2 - lat1) * t, longitude: lng1 + (lng2 - lng1) * t, speed: 70 / 3.6, heading: null, accuracy: 5 });
            if (km >= cumulative.at(-1)) stopSharing();
        }, 2000)
    };
}

// ---------- Anzeige ----------

function riderIcon(rider) {
    const me = rider.userId === group.meId;
    return L.divIcon({
        className: "",
        html: `<div class="rider-marker status-${rider.status}${me ? " me" : ""}" style="--hue:${avatarHue(rider.username || "?")}">${initials(rider.username)}</div>`,
        iconSize: [34, 34],
        iconAnchor: [17, 17]
    });
}

function riderDetail(rider, snapshot) {
    const parts = [];
    if (rider.status === "dropped" && rider.gapKm != null) {
        parts.push(snapshot.hasRoute ? `${toFixedNumber(rider.gapKm)} km hinter der Spitze` : `${toFixedNumber(rider.gapKm)} km von der Gruppe weg`);
    } else if (rider.gapKm > 0.1 && snapshot.hasRoute) {
        parts.push(`${toFixedNumber(rider.gapKm)} km zurück`);
    }
    if (snapshot.hasRoute && rider.km != null && rider.status !== "off") {
        parts.push(`km ${toFixedNumber(rider.km, 0)} von ${toFixedNumber(snapshot.routeKm, 0)}`);
    }
    if (rider.speedKmh != null && ["lead", "ok", "dropped", "off"].includes(rider.status)) {
        parts.push(`${Math.round(rider.speedKmh)} km/h`);
    }
    if (rider.updatedAt && rider.lat != null) parts.push(ago(snapshot.serverTime - rider.updatedAt));
    return parts.join(" · ");
}

function renderGroup(snapshot) {
    group.snapshot = snapshot;
    const riders = [...snapshot.riders].sort((a, b) =>
        (RIDER_STATUS[a.status]?.order ?? 9) - (RIDER_STATUS[b.status]?.order ?? 9) || (b.km ?? 0) - (a.km ?? 0));

    // Marker
    const seen = new Set();
    riders.filter((r) => r.lat != null).forEach((rider) => {
        seen.add(rider.userId);
        const tip = `${rider.username}${rider.userId === group.meId ? " (du)" : ""} – ${RIDER_STATUS[rider.status]?.text || rider.status}`;
        let marker = group.markers.get(rider.userId);
        if (!marker) {
            marker = L.marker([rider.lat, rider.lng], { icon: riderIcon(rider), zIndexOffset: rider.userId === group.meId ? 1000 : 0 })
                .bindTooltip(tip, { direction: "top", offset: [0, -16] })
                .addTo(group.map);
            group.markers.set(rider.userId, marker);
        } else {
            marker.setLatLng([rider.lat, rider.lng]).setIcon(riderIcon(rider)).setTooltipContent(tip);
        }
    });
    group.markers.forEach((marker, userId) => {
        if (!seen.has(userId)) {
            marker.remove();
            group.markers.delete(userId);
        }
    });

    // Liste
    const list = byId("live-riders");
    list.innerHTML = "";
    if (!riders.length) {
        const empty = document.createElement("li");
        empty.className = "trip-empty";
        empty.textContent = "Noch niemand online.";
        list.appendChild(empty);
    }
    riders.forEach((rider) => {
        const item = document.createElement("li");
        item.className = `live-rider status-${rider.status}`;
        item.innerHTML = `<span class="live-rider__avatar"></span><div><strong></strong><span class="live-rider__detail"></span></div><span class="live-rider__badge"></span>`;
        item.querySelector(".live-rider__avatar").textContent = initials(rider.username);
        item.querySelector(".live-rider__avatar").style.setProperty("--hue", avatarHue(rider.username || "?"));
        item.querySelector("strong").textContent = rider.userId === group.meId ? `${rider.username} (du)` : rider.username;
        item.querySelector(".live-rider__detail").textContent = riderDetail(rider, snapshot);
        item.querySelector(".live-rider__badge").textContent = RIDER_STATUS[rider.status]?.text || rider.status;
        if (rider.lat != null) {
            item.title = "Auf der Karte zeigen";
            item.addEventListener("click", () => group.map.setView([rider.lat, rider.lng], Math.max(group.map.getZoom(), 14)));
        }
        list.appendChild(item);
    });

    alertDropped(riders, snapshot);

    if (!group.fitted && riders.some((r) => r.lat != null)) {
        group.fitted = true;
        fitGroup();
    }
}

/** Neu abgehaengte Fahrer einmal deutlich melden (Banner + Vibration) */
function alertDropped(riders, snapshot) {
    const nowDropped = riders.filter((r) => r.status === "dropped" && r.userId !== group.meId);
    const fresh = nowDropped.filter((r) => !group.dropped.has(r.userId));
    group.dropped = new Set(nowDropped.map((r) => r.userId));

    const meDropped = riders.find((r) => r.userId === group.meId && r.status === "dropped");
    const alert = byId("live-alert");
    const lines = nowDropped.map((r) => `⚠ ${r.username} ist abgehängt${r.gapKm != null
        ? ` (${toFixedNumber(r.gapKm)} km ${snapshot.hasRoute ? "zurück" : "entfernt"})` : ""}`);
    if (meDropped) lines.unshift("⚠ Du bist abgehängt – die Gruppe ist vor dir.");

    alert.hidden = lines.length === 0;
    alert.textContent = lines.join("  ·  ");
    if (fresh.length || (meDropped && !group.meWasDropped)) navigator.vibrate?.([200, 100, 200]);
    group.meWasDropped = Boolean(meDropped);
}

function fitGroup() {
    const points = [...group.markers.values()].map((m) => m.getLatLng());
    if (points.length === 1) {
        group.map.setView(points[0], Math.max(group.map.getZoom(), 13));
    } else if (points.length > 1) {
        group.map.fitBounds(L.latLngBounds(points), { padding: [60, 60], maxZoom: 15 });
    } else if (group.geometry.length) {
        group.map.fitBounds(L.latLngBounds(group.geometry.map(([lng, lat]) => [lat, lng])), { padding: [40, 40] });
    }
}

// ---------- Start ----------

function initGroupMap() {
    const map = L.map("live-map", { zoomControl: false }).setView([47.4, 11.3], 8);
    L.control.zoom({ position: "topright" }).addTo(map);
    L.control.scale({ position: "bottomright", imperial: false }).addTo(map);
    L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
        maxZoom: 19,
        crossOrigin: true,
        attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noreferrer">OpenStreetMap</a> contributors'
    }).addTo(map);
    // Wer selbst schiebt, will nicht mehr automatisch mitgezogen werden
    map.on("dragstart", () => setFollow(false));
    group.map = map;
}

function setFollow(on) {
    group.follow = on;
    const button = byId("live-follow");
    button.setAttribute("aria-pressed", String(on));
    button.classList.toggle("active", on);
    if (on && group.lastSent.lat != null) group.map.panTo([group.lastSent.lat, group.lastSent.lng]);
}

function drawRide(ride) {
    byId("live-title").textContent = ride.title;
    const when = new Date(ride.startsAt).toLocaleString("de-DE", { weekday: "short", day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" });
    byId("live-meta").textContent = `${when}${ride.meetingPoint ? ` · Treffpunkt ${ride.meetingPoint}` : ""}`;
    document.title = `Motograph – Live: ${ride.title}`;

    if (ride.route) {
        group.geometry = parseJson(ride.route.geometryJson, []);
        const navigate = byId("live-navigate");
        navigate.href = `/app/map.html?route=${ride.route.id}`;
        navigate.hidden = false;
    }
    if (group.geometry.length) {
        L.polyline(group.geometry.map(([lng, lat]) => [lat, lng]), { color: "#0ea5e9", weight: 5, opacity: 0.8 }).addTo(group.map);
    }
    if (ride.meetingLat != null) {
        L.marker([ride.meetingLat, ride.meetingLng], {
            icon: L.divIcon({ className: "", html: '<div class="stop-marker start">⚑</div>', iconSize: [30, 30], iconAnchor: [15, 15] })
        }).bindTooltip(`Treffpunkt${ride.meetingPoint ? `: ${ride.meetingPoint}` : ""}`).addTo(group.map);
    }
    fitGroup();
}

async function initLive() {
    if (currentPage !== "live") return;

    group.rideId = Number(new URLSearchParams(window.location.search).get("ride"));
    if (!group.rideId) {
        setConnection("closed", "Keine Ausfahrt angegeben.");
        return;
    }

    initGroupMap();
    byId("map-panel-toggle").addEventListener("click", (event) => {
        const collapsed = byId("map-panel").classList.toggle("collapsed");
        event.currentTarget.setAttribute("aria-expanded", String(!collapsed));
    });
    byId("live-share").addEventListener("click", toggleSharing);
    byId("live-fit").addEventListener("click", () => {
        setFollow(false);
        fitGroup();
    });
    byId("live-follow").addEventListener("click", () => setFollow(!group.follow));
    window.addEventListener("beforeunload", () => {
        group.closedByUs = true;
        group.socket?.close();
    });
    // Display-Sperre geht beim Wechsel in den Hintergrund verloren
    document.addEventListener("visibilitychange", () => {
        if (document.visibilityState === "visible" && (group.watchId != null || group.sim)) keepScreenOn();
    });

    try {
        const [me, ride] = await Promise.all([fetchJson("/api/me"), fetchJson(`/api/rides/${group.rideId}`)]);
        group.meId = me.id;
        group.ride = ride;
        drawRide(ride);

        if (!ride.mine && ride.myStatus !== "YES" && ride.myStatus !== "MAYBE") {
            setConnection("closed", "Erst zusagen, dann bist du auf der Live-Karte.");
            byId("live-share").disabled = true;
            return;
        }
        connectGroup();
    } catch (error) {
        setConnection("closed", "Ausfahrt nicht gefunden.");
        setStatus(error.message, "error");
    }
}

initLive();
