// ===================== Ausfahrten (rides.html) =====================
// Nutzt Hilfsfunktionen aus app.js: byId, fetchJson, setStatus, searchPlaces, shortLabel,
// drawCardMap, parseJson, toFixedNumber, formatDuration, curvinessLabel, weatherInfo, avatarHue, state

const rides = {
    list: [],
    past: false,
    routes: [],
    editingId: null,
    meeting: null, // { label, lat, lng } aus der Adresssuche
    weather: new Map() // rideId -> Wetter am Treffpunkt zur Startzeit
};

const RSVP_TEXT = { YES: "Bin dabei", MAYBE: "Vielleicht", NO: "Kann nicht" };

function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text != null) node.textContent = text;
    return node;
}

function rideStart(ride) {
    if (ride.meetingLat != null) return { lat: ride.meetingLat, lng: ride.meetingLng };
    const first = parseJson(ride.route?.waypointsJson, [])[0];
    return first && typeof first.lat === "number" ? { lat: first.lat, lng: first.lng } : null;
}

// ---------- Laden ----------

async function loadRides() {
    try {
        rides.list = await fetchJson(`/api/rides?past=${rides.past}`);
        renderRides();
        loadRideWeather();
    } catch (error) {
        setStatus(`Ausfahrten konnten nicht geladen werden: ${error.message}`, "error");
    }
}

async function loadRouteOptions() {
    try {
        rides.routes = await fetchJson("/api/routes");
    } catch {
        rides.routes = [];
    }
    const select = byId("ride-route");
    select.innerHTML = '<option value="">Ohne Route</option>';
    [...rides.routes].sort((a, b) => (a.name || "").localeCompare(b.name || "")).forEach((route) => {
        const option = el("option", null, `${route.name || `Route #${route.id}`} (${toFixedNumber(Number(route.distanceKm), 0)} km)`);
        option.value = String(route.id);
        select.appendChild(option);
    });
}

/** Wetter am Treffpunkt zur Startzeit, fuer alle kommenden Ausfahrten in einer Anfrage */
async function loadRideWeather() {
    const horizon = Date.now() + 15 * 86400000;
    const candidates = rides.list
        .filter((ride) => ride.startsAt > Date.now() - 3600000 && ride.startsAt < horizon)
        .map((ride) => ({ ride, start: rideStart(ride) }))
        .filter((c) => c.start)
        .slice(0, 30);
    if (!candidates.length) return;

    try {
        const forecast = await fetchJson("/api/weather", {
            method: "POST",
            body: JSON.stringify({
                points: candidates.map((c) => ({ lat: c.start.lat, lng: c.start.lng, time: Math.round(c.ride.startsAt / 1000) }))
            })
        });
        candidates.forEach((c, i) => rides.weather.set(c.ride.id, forecast[i]));
        renderRides();
    } catch {
        // Wetter ist nur ein Extra
    }
}

// ---------- Anzeige ----------

function renderRides() {
    const list = byId("rides-list");
    state.cardMaps.forEach((map) => map.remove());
    state.cardMaps = [];
    list.innerHTML = "";

    const count = rides.list.length;
    byId("rides-count").textContent = rides.past
        ? `${count} vergangene ${count === 1 ? "Ausfahrt" : "Ausfahrten"}`
        : `${count} ${count === 1 ? "Ausfahrt" : "Ausfahrten"} geplant`;

    if (!count) {
        list.innerHTML = `<p class="routes-empty">${rides.past
            ? "Noch keine vergangenen Ausfahrten."
            : "Noch nichts geplant. Leg mit „+ Neue Ausfahrt“ die erste an."}</p>`;
        return;
    }

    rides.list.forEach((ride) => list.appendChild(rideCard(ride)));
    // Karten erst zeichnen, wenn die Kacheln im DOM sind (Leaflet braucht die Groesse)
    rides.list.forEach((ride) => {
        const box = list.querySelector(`[data-ride-map="${ride.id}"]`);
        if (box && ride.route) drawCardMap(box, ride.route);
    });
}

function rideCard(ride) {
    const date = new Date(ride.startsAt);
    const card = el("article", `ride-card${ride.mine ? " mine" : ""}${rides.past ? " past" : ""}`);

    const dateBox = el("div", "ride-card__date");
    dateBox.append(
        el("span", "ride-card__weekday", date.toLocaleDateString("de-DE", { weekday: "short" })),
        el("strong", null, String(date.getDate())),
        el("span", null, date.toLocaleDateString("de-DE", { month: "short" })),
        el("em", null, date.toLocaleTimeString("de-DE", { hour: "2-digit", minute: "2-digit" }))
    );

    const main = el("div", "ride-card__main");
    main.appendChild(el("h3", "ride-card__title", ride.title));

    const meta = el("ul", "ride-card__meta");
    const start = rideStart(ride);
    if (ride.meetingPoint || start) {
        const item = el("li", null, "📍 ");
        const label = ride.meetingPoint || "Start der Route";
        if (start) {
            const link = el("a", null, label);
            link.href = `https://www.openstreetmap.org/?mlat=${start.lat}&mlon=${start.lng}#map=15/${start.lat}/${start.lng}`;
            link.target = "_blank";
            link.rel = "noreferrer";
            item.appendChild(link);
        } else {
            item.append(label);
        }
        meta.appendChild(item);
    }
    if (ride.route) {
        const item = el("li", null, "🏍 ");
        const link = el("a", null, ride.route.name || `Route #${ride.route.id}`);
        link.href = `/app/map.html?route=${ride.route.id}`;
        item.appendChild(link);
        const facts = [`${toFixedNumber(ride.route.distanceKm, 0)} km`];
        if (typeof ride.route.durationMin === "number") facts.push(formatDuration(ride.route.durationMin));
        const curve = curvinessLabel(ride.route.curviness);
        if (curve) facts.push(curve.text);
        item.append(` · ${facts.join(" · ")}`);
        meta.appendChild(item);
    }
    meta.appendChild(el("li", null, `👤 ${ride.mine ? "von dir" : `von ${ride.organizer.username}`}`));
    const weather = rides.weather.get(ride.id);
    if (weather?.available) {
        const info = weatherInfo(weather.weatherCode);
        const rain = weather.precipitationProbability != null ? `, ${weather.precipitationProbability} % Regen` : "";
        const item = el("li", "ride-card__weather", `${info.icon} ${Math.round(weather.temperature)} °C${rain} zum Start`);
        item.title = info.text;
        meta.appendChild(item);
    }
    main.appendChild(meta);

    if (ride.description) main.appendChild(el("p", "ride-card__desc", ride.description));

    // Wer kommt?
    const people = el("div", "ride-card__people");
    const going = ride.participants.filter((p) => p.status !== "NO");
    people.appendChild(el("span", "ride-card__count",
        `${ride.yesCount} dabei${ride.maybeCount ? `, ${ride.maybeCount} vielleicht` : ""}`));
    going.forEach((p) => {
        const chip = el("span", `person-chip ${p.status === "MAYBE" ? "maybe" : ""}`, p.username);
        chip.style.setProperty("--hue", avatarHue(p.username || "?"));
        chip.title = p.status === "MAYBE" ? "vielleicht" : "dabei";
        people.appendChild(chip);
    });
    main.appendChild(people);

    // Aktionen
    const actions = el("div", "ride-card__actions");
    if (!rides.past) {
        const rsvp = el("div", "rsvp");
        rsvp.setAttribute("role", "group");
        rsvp.setAttribute("aria-label", "Zusage");
        ["YES", "MAYBE", "NO"].forEach((status) => {
            const button = el("button", `rsvp__btn ${status.toLowerCase()}${ride.myStatus === status ? " active" : ""}`, RSVP_TEXT[status]);
            button.type = "button";
            button.dataset.rsvp = status;
            button.dataset.ride = String(ride.id);
            button.setAttribute("aria-pressed", String(ride.myStatus === status));
            rsvp.appendChild(button);
        });
        actions.appendChild(rsvp);
    }

    const mayGoLive = ride.mine || ride.myStatus === "YES" || ride.myStatus === "MAYBE";
    if (mayGoLive && !rides.past) {
        const live = el("a", "nav-btn live-btn", ride.liveCount ? `📡 Live-Karte (${ride.liveCount} online)` : "📡 Live-Karte");
        live.href = `/app/live.html?ride=${ride.id}`;
        if (ride.liveCount) live.classList.add("on");
        actions.appendChild(live);
    }
    if (ride.mine) {
        const edit = el("button", "ride-card__edit", "Bearbeiten");
        edit.type = "button";
        edit.dataset.editRide = String(ride.id);
        const remove = el("button", "action-danger", "Löschen");
        remove.type = "button";
        remove.dataset.deleteRide = String(ride.id);
        actions.append(edit, remove);
    }
    main.appendChild(actions);

    card.append(dateBox, main);
    if (ride.route) {
        const mapBox = el("div", "ride-card__map");
        mapBox.dataset.rideMap = String(ride.id);
        mapBox.title = "Route auf der Karte öffnen";
        mapBox.addEventListener("click", () => { window.location.href = `/app/map.html?route=${ride.route.id}`; });
        card.appendChild(mapBox);
    }
    return card;
}

// ---------- Formular ----------

function defaultRideDate() {
    const d = new Date();
    d.setDate(d.getDate() + 1);
    d.setHours(10, 0, 0, 0);
    return d.getTime();
}

function openRideForm(ride = null) {
    rides.editingId = ride?.id ?? null;
    rides.meeting = ride && ride.meetingLat != null
        ? { label: ride.meetingPoint || "", lat: ride.meetingLat, lng: ride.meetingLng }
        : null;

    byId("ride-form-title").textContent = ride ? "Ausfahrt bearbeiten" : "Neue Ausfahrt";
    byId("ride-submit").textContent = ride ? "Änderungen speichern" : "Ausfahrt anlegen";
    byId("ride-title").value = ride?.title || "";
    byId("ride-date").value = toLocalInputValue(ride?.startsAt ?? defaultRideDate());
    byId("ride-route").value = ride?.route ? String(ride.route.id) : "";
    byId("ride-meeting").value = ride?.meetingPoint || "";
    byId("ride-description").value = ride?.description || "";
    renderMeetingHit();

    const form = byId("ride-form");
    form.hidden = false;
    form.scrollIntoView({ behavior: "smooth", block: "start" });
    byId("ride-title").focus({ preventScroll: true });
}

function closeRideForm() {
    byId("ride-form").hidden = true;
    rides.editingId = null;
    rides.meeting = null;
}

function renderMeetingHit() {
    const hit = byId("ride-meeting-hit");
    if (rides.meeting) {
        hit.textContent = `✓ Treffpunkt: ${rides.meeting.label} (${rides.meeting.lat.toFixed(4)}, ${rides.meeting.lng.toFixed(4)})`;
    } else {
        const route = rides.routes.find((r) => String(r.id) === byId("ride-route").value);
        const first = route ? parseJson(route.waypointsJson, [])[0] : null;
        hit.textContent = first ? `Ohne Eingabe: Start der Route (${shortLabel(first.label || "Start")})` : "";
    }
}

async function searchMeetingPoint() {
    const query = byId("ride-meeting").value.trim();
    if (!query) {
        rides.meeting = null;
        renderMeetingHit();
        return;
    }
    try {
        const [hit] = await searchPlaces(query, 1);
        if (!hit) {
            byId("ride-meeting-hit").textContent = "Kein Ort gefunden – der Text wird trotzdem als Treffpunkt gespeichert.";
            rides.meeting = null;
            return;
        }
        rides.meeting = { label: hit.label, lat: hit.lat, lng: hit.lng };
        byId("ride-meeting").value = hit.label;
        renderMeetingHit();
    } catch (error) {
        byId("ride-meeting-hit").textContent = `Suche fehlgeschlagen: ${error.message}`;
    }
}

async function submitRide(event) {
    event.preventDefault();
    const startsAt = new Date(byId("ride-date").value).getTime();
    if (Number.isNaN(startsAt)) {
        setStatus("Bitte Datum und Uhrzeit angeben.", "error");
        return;
    }

    const typed = byId("ride-meeting").value.trim();
    const routeId = byId("ride-route").value ? Number(byId("ride-route").value) : null;
    let meeting = rides.meeting && rides.meeting.label === typed ? rides.meeting : null;
    // Kein Treffpunkt angegeben -> Start der Route
    if (!typed && routeId) {
        const first = parseJson(rides.routes.find((r) => r.id === routeId)?.waypointsJson, [])[0];
        if (first && typeof first.lat === "number") meeting = { label: shortLabel(first.label || "Start"), lat: first.lat, lng: first.lng };
    }

    const payload = {
        title: byId("ride-title").value.trim(),
        description: byId("ride-description").value.trim(),
        startsAt,
        meetingPoint: meeting?.label || typed || null,
        meetingLat: meeting?.lat ?? null,
        meetingLng: meeting?.lng ?? null,
        routeId
    };

    const editing = rides.editingId;
    try {
        await fetchJson(editing ? `/api/rides/${editing}` : "/api/rides", {
            method: editing ? "PUT" : "POST",
            body: JSON.stringify(payload)
        });
        closeRideForm();
        setStatus(editing ? "Ausfahrt gespeichert." : "Ausfahrt angelegt – du bist automatisch dabei.", "ok");
        if (rides.past && startsAt > Date.now()) setRidesFilter(false);
        else await loadRides();
    } catch (error) {
        setStatus(`Speichern fehlgeschlagen: ${error.message}`, "error");
    }
}

// ---------- Aktionen ----------

function setRidesFilter(past) {
    rides.past = past;
    document.querySelectorAll("[data-rides-filter]").forEach((chip) => {
        chip.classList.toggle("active", (chip.dataset.ridesFilter === "past") === past);
    });
    loadRides();
}

async function onRidesClick(event) {
    const target = event.target instanceof Element ? event.target.closest("button") : null;
    if (!target) return;

    if (target.dataset.rsvp) {
        const id = Number(target.dataset.ride);
        try {
            const updated = await fetchJson(`/api/rides/${id}/rsvp`, {
                method: "PUT",
                body: JSON.stringify({ status: target.dataset.rsvp })
            });
            rides.list = rides.list.map((r) => (r.id === id ? updated : r));
            renderRides();
            setStatus(`Antwort gespeichert: ${RSVP_TEXT[target.dataset.rsvp]}.`, "ok");
        } catch (error) {
            setStatus(`Antwort konnte nicht gespeichert werden: ${error.message}`, "error");
        }
        return;
    }

    if (target.dataset.editRide) {
        openRideForm(rides.list.find((r) => r.id === Number(target.dataset.editRide)));
        return;
    }

    if (target.dataset.deleteRide) {
        if (!window.confirm("Ausfahrt wirklich löschen? Alle Zusagen gehen verloren.")) return;
        try {
            await fetchJson(`/api/rides/${target.dataset.deleteRide}`, { method: "DELETE" });
            setStatus("Ausfahrt gelöscht.", "ok");
            await loadRides();
        } catch (error) {
            setStatus(`Löschen fehlgeschlagen: ${error.message}`, "error");
        }
    }
}

function initRides() {
    if (currentPage !== "rides") return;

    byId("ride-new").addEventListener("click", () => openRideForm());
    byId("ride-cancel").addEventListener("click", closeRideForm);
    byId("ride-form").addEventListener("submit", submitRide);
    byId("ride-route").addEventListener("change", renderMeetingHit);
    byId("ride-meeting-search").addEventListener("click", searchMeetingPoint);
    byId("ride-meeting").addEventListener("keydown", (event) => {
        if (event.key === "Enter") {
            event.preventDefault();
            searchMeetingPoint();
        }
    });
    byId("ride-meeting").addEventListener("input", () => {
        if (rides.meeting && rides.meeting.label !== byId("ride-meeting").value.trim()) {
            rides.meeting = null;
            renderMeetingHit();
        }
    });
    document.querySelectorAll("[data-rides-filter]").forEach((chip) => {
        chip.addEventListener("click", () => setRidesFilter(chip.dataset.ridesFilter === "past"));
    });
    byId("rides-list").addEventListener("click", onRidesClick);

    loadRouteOptions();
    loadRides();
}

initRides();
