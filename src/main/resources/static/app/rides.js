// ===================== Ausfahrten (rides.html) =====================
// Nutzt Hilfsfunktionen aus app.js: byId, fetchJson, setStatus, searchPlaces, shortLabel,
// drawCardMap, parseJson, toFixedNumber, formatDuration, curvinessLabel, weatherInfo, avatarHue, state

const rides = {
    list: [],
    past: false,
    routes: [],
    editingId: null,
    meeting: null, // { label, lat, lng } aus der Adresssuche
    weather: new Map(), // rideId -> Wetter am Treffpunkt zur Startzeit
    openChats: new Set(), // rideIds mit aufgeklapptem Chat
    comments: new Map(),  // rideId -> Kommentare
    drafts: new Map(),    // rideId -> angefangener Text (bleibt beim Neuzeichnen erhalten)
    chatTimer: null,
    focusRide: null,      // aus ?ride=ID: diese Ausfahrt hervorheben
    users: null,          // alle Fahrer (für Einladungen), erst bei Bedarf geladen
    openInvite: null,     // rideId mit aufgeklapptem Einladen-Bereich
    inviteSelection: new Set(),
    inviteFilter: "",
    clubs: [],            // meine Clubs (Club-Ausfahrten, ganzen Club einladen)
    prefill: null         // aus ?new=1&route=ID&club=ID: Formular gleich öffnen
};

const CHAT_POLL_MS = 20000;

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

async function loadClubOptions() {
    try {
        rides.clubs = await fetchJson("/api/clubs");
    } catch {
        rides.clubs = [];
    }
    const select = byId("ride-club");
    if (!select) return;
    select.innerHTML = '<option value="">Offen für alle Fahrer</option>';
    rides.clubs.forEach((club) => {
        const option = el("option", null, `👥 Nur für ${club.name} (${club.memberCount} Mitglieder)`);
        option.value = String(club.id);
        select.appendChild(option);
    });
    byId("ride-club-row").hidden = !rides.clubs.length;
}

function renderClubHint() {
    const hint = byId("ride-club-hint");
    if (hint) hint.hidden = !byId("ride-club")?.value;
}

/** ?new=1&route=ID&club=ID (aus Karte, Club-Seite oder Onboarding): Formular gleich vorbereitet öffnen */
function openPrefilledForm() {
    const prefill = rides.prefill;
    if (!prefill) return;
    rides.prefill = null;
    openRideForm();
    if (prefill.route && rides.routes.some((r) => r.id === prefill.route)) {
        byId("ride-route").value = String(prefill.route);
        const route = rides.routes.find((r) => r.id === prefill.route);
        if (!byId("ride-title").value && route?.name) byId("ride-title").value = route.name;
        renderMeetingHit();
    }
    if (prefill.club && rides.clubs.some((c) => c.id === prefill.club)) {
        byId("ride-club").value = String(prefill.club);
    }
    renderClubHint();
    setStatus("Schritt 2 von 5: Termin und Treffpunkt festlegen – danach lädst du deine Leute ein.", "");
}

/** Wetter am Treffpunkt zur Startzeit, für alle kommenden Ausfahrten in einer Anfrage */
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
        list.innerHTML = rides.past
            ? emptyStateHtml({
                icon: "flag",
                title: "Noch keine vergangenen Ausfahrten",
                text: "Sobald eure erste gemeinsame Tour vorbei ist, findest du sie hier wieder."
            })
            : emptyStateHtml({
                icon: "flag",
                title: "Noch nichts geplant",
                text: "Leg die erste Ausfahrt an: Termin, Treffpunkt und optional eine Route. Deine Gruppe sagt dann zu, vielleicht oder ab.",
                actions: [{ label: "+ Neue Ausfahrt", id: "rides-empty-new" }]
            });
        byId("rides-empty-new")?.addEventListener("click", () => byId("ride-new")?.click());
        return;
    }

    rides.list.forEach((ride) => list.appendChild(rideCard(ride)));
    // Karten erst zeichnen, wenn die Kacheln im DOM sind (Leaflet braucht die Größe)
    rides.list.forEach((ride) => {
        const box = list.querySelector(`[data-ride-map="${ride.id}"]`);
        if (box && ride.route) drawCardMap(box, ride.route);
    });
    focusRideOnce();
}

/** ?ride=ID (z.B. aus einer Push-Meldung): Ausfahrt anspringen, bei #comments den Chat öffnen */
function focusRideOnce() {
    const id = rides.focusRide;
    if (!id) return;
    const card = document.querySelector(`[data-ride-card="${id}"]`);
    if (!card) return;
    rides.focusRide = null;
    card.classList.add("focus");
    card.scrollIntoView({ behavior: "smooth", block: "center" });
    if (window.location.hash === "#comments" && !rides.openChats.has(id)) toggleChat(id);
}

function rideCard(ride) {
    const date = new Date(ride.startsAt);
    const invitedMe = ride.invitedMe && !rides.past;
    const card = el("article", `ride-card${ride.mine ? " mine" : ""}${rides.past ? " past" : ""}${invitedMe ? " invited-me" : ""}`);
    card.dataset.rideCard = String(ride.id);

    const dateBox = el("div", "ride-card__date");
    dateBox.append(
        el("span", "ride-card__weekday", date.toLocaleDateString("de-DE", { weekday: "short" })),
        el("strong", null, String(date.getDate())),
        el("span", null, date.toLocaleDateString("de-DE", { month: "short" })),
        el("em", null, date.toLocaleTimeString("de-DE", { hour: "2-digit", minute: "2-digit" }))
    );

    const main = el("div", "ride-card__main");
    main.appendChild(el("h3", "ride-card__title", ride.title));
    if (ride.clubName) {
        const club = el("a", "club-badge", `👥 ${ride.clubName}`);
        club.href = `/app/clubs.html?club=${ride.clubId}`;
        club.title = "Club-Ausfahrt – nur Mitglieder sehen sie";
        main.appendChild(club);
    }
    // Wo steht die Tour im Fahrplan? (nur für die eigene Planung)
    if (ride.mine && !rides.past) {
        const flow = rideFlowState(ride);
        const wrap = el("div", "ride-card__flow");
        wrap.innerHTML = tourFlowHtml({ ...flow, compact: true });
        main.appendChild(wrap);
    }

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
    const invited = ride.invited || [];
    people.appendChild(el("span", "ride-card__count",
        `${ride.yesCount} dabei${ride.maybeCount ? `, ${ride.maybeCount} vielleicht` : ""}${invited.length ? `, ${invited.length} eingeladen` : ""}`));
    going.forEach((p) => {
        const chip = el("span", `person-chip ${p.status === "MAYBE" ? "maybe" : ""}`, p.username);
        chip.style.setProperty("--hue", avatarHue(p.username || "?"));
        chip.title = p.status === "MAYBE" ? "vielleicht" : "dabei";
        people.appendChild(chip);
    });
    invited.forEach((p) => {
        const chip = el("span", "person-chip invited", `✉ ${p.username}`);
        chip.title = "eingeladen, hat noch nicht geantwortet";
        people.appendChild(chip);
    });
    main.appendChild(people);

    if (invitedMe) {
        main.appendChild(el("p", "ride-card__invite-note",
            `✉ ${ride.organizer.username} hat dich eingeladen – bist du dabei?`));
    }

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
    // Rückblick: ab dem Start (Fahrten, Fotos und Statistik der Gruppe)
    const takesPart = ride.mine || ride.myStatus === "YES" || ride.myStatus === "MAYBE";
    if (takesPart && ride.startsAt <= Date.now() + 3600000) {
        const recap = el("a", `nav-btn ride-card__recap${rides.past ? " primary" : ""}`, "📸 Rückblick");
        recap.href = `/app/trip.html?ride=${ride.id}`;
        recap.title = "Gefahrene Strecken, Fotos und Statistik der Gruppe";
        actions.appendChild(recap);
    }

    const chatOpen = rides.openChats.has(ride.id);
    const chat = el("button", `ride-card__chat${chatOpen ? " active" : ""}`,
        ride.commentCount ? `💬 Chat (${ride.commentCount})` : "💬 Chat");
    chat.type = "button";
    chat.dataset.chatRide = String(ride.id);
    chat.setAttribute("aria-expanded", String(chatOpen));
    actions.appendChild(chat);

    if (!rides.past) {
        const calendar = el("a", "nav-btn ride-card__calendar", "📅 Kalender");
        calendar.href = `/api/rides/${ride.id}/calendar.ics`;
        calendar.setAttribute("download", `ausfahrt-${ride.id}.ics`);
        calendar.title = "Termin in Google-, Apple- oder Outlook-Kalender übernehmen (.ics)";
        actions.appendChild(calendar);
    }

    if (ride.mine && !rides.past) {
        const open = rides.openInvite === ride.id;
        const invite = el("button", `ride-card__invite${open ? " active" : ""}`, "✉ Einladen");
        invite.type = "button";
        invite.dataset.inviteRide = String(ride.id);
        invite.setAttribute("aria-expanded", String(open));
        invite.title = "Fahrer zu dieser Ausfahrt einladen – sie bekommen eine Benachrichtigung";
        actions.appendChild(invite);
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
    if (rides.openInvite === ride.id && ride.mine && !rides.past) main.appendChild(invitePanel(ride));
    if (chatOpen) main.appendChild(chatPanel(ride));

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

// ---------- Einladungen (Organisator) ----------

function invitePanel(ride) {
    const panel = el("section", "ride-invite");
    panel.dataset.invitePanel = String(ride.id);
    panel.setAttribute("aria-label", `Fahrer zu ${ride.title} einladen`);

    const head = el("div", "ride-invite__head");
    head.appendChild(el("strong", null, "Wen möchtest du einladen?"));
    panel.appendChild(head);

    // Ganze Clubs mit einem Klick einladen
    if (rides.clubs.length) {
        const clubs = el("div", "ride-invite__clubs");
        rides.clubs.forEach((club) => {
            const button = el("button", "chip", `👥 Ganzen Club einladen: ${club.name} (${club.memberCount})`);
            button.type = "button";
            button.dataset.inviteClub = String(club.id);
            button.dataset.ride = String(ride.id);
            clubs.appendChild(button);
        });
        panel.appendChild(clubs);
    } else {
        const tip = el("p", "map-hint");
        tip.innerHTML = 'Tipp: Mit einem <a href="/app/clubs.html?new=1">Club</a> lädst du deine feste Gruppe künftig mit einem Klick ein.';
        panel.appendChild(tip);
    }

    if (!rides.users) {
        panel.appendChild(el("p", "map-hint", "Fahrer werden geladen…"));
        return panel;
    }

    const status = new Map(ride.participants.map((p) => [p.userId, p.status]));
    const invited = new Set((ride.invited || []).map((p) => p.id));
    const others = rides.users
        .filter((u) => u.id !== ride.organizer.id)
        .sort((a, b) => (a.username || "").localeCompare(b.username || ""));

    if (!others.length) {
        panel.appendChild(el("p", "map-hint", "Außer dir hat sich noch niemand registriert."));
        return panel;
    }

    const search = el("input", "ride-invite__search");
    search.type = "search";
    search.placeholder = "Fahrer suchen …";
    search.value = rides.inviteFilter;
    search.setAttribute("aria-label", "Fahrer suchen");
    search.dataset.inviteSearch = String(ride.id);
    panel.appendChild(search);

    const filter = rides.inviteFilter.trim().toLowerCase();
    const list = el("ul", "ride-invite__list");
    const selectable = [];
    others.filter((u) => !filter || (u.username || "").toLowerCase().includes(filter)).forEach((user) => {
        const item = el("li");
        const label = el("label");
        const answer = status.get(user.id);
        const name = el("span", null, user.username);

        if (answer === "YES" || answer === "MAYBE") {
            label.classList.add("disabled");
            label.append(name, el("small", null, answer === "YES" ? "✓ dabei" : "vielleicht"));
        } else if (invited.has(user.id)) {
            label.classList.add("disabled");
            const undo = el("button", "action-danger", "Zurückziehen");
            undo.type = "button";
            undo.dataset.uninvite = String(user.id);
            undo.dataset.ride = String(ride.id);
            label.append(name, el("small", null, "✉ eingeladen"), undo);
        } else {
            const box = el("input");
            box.type = "checkbox";
            box.value = String(user.id);
            box.checked = rides.inviteSelection.has(user.id);
            box.dataset.inviteUser = String(user.id);
            selectable.push(user.id);
            label.append(box, name);
            if (answer === "NO") label.appendChild(el("small", null, "hatte abgesagt"));
        }
        item.appendChild(label);
        list.appendChild(item);
    });
    if (!list.children.length) list.appendChild(el("li", "map-hint", "Niemand gefunden."));
    panel.appendChild(list);

    const actions = el("div", "ride-invite__actions");
    const count = rides.inviteSelection.size;
    const send = el("button", "primary", count ? `✉ ${count} Fahrer einladen` : "✉ Einladen");
    send.type = "button";
    send.disabled = !count;
    send.dataset.inviteSend = String(ride.id);
    actions.appendChild(send);
    if (selectable.length > 1) {
        const all = el("button", null, "Alle auswählen");
        all.type = "button";
        all.dataset.inviteAll = selectable.join(",");
        all.dataset.ride = String(ride.id);
        actions.appendChild(all);
    }
    const cancel = el("button", null, "Schließen");
    cancel.type = "button";
    cancel.dataset.inviteRide = String(ride.id);
    actions.appendChild(cancel);
    panel.appendChild(actions);
    panel.appendChild(el("p", "map-hint", "Eingeladene sehen die Ausfahrt hervorgehoben und bekommen eine Push-Meldung (wenn sie Erinnerungen aktiviert haben)."));
    return panel;
}

/** Nur den Einladen-Bereich einer Karte neu zeichnen (Fokus in der Suche behalten) */
function rerenderInvite(rideId) {
    const card = document.querySelector(`[data-ride-card="${rideId}"]`);
    const ride = rides.list.find((r) => r.id === rideId);
    if (!card || !ride) return;
    const old = card.querySelector(".ride-invite");
    const hadSearchFocus = document.activeElement?.matches?.("[data-invite-search]");
    const fresh = invitePanel(ride);
    if (old) old.replaceWith(fresh);
    else card.querySelector(".ride-card__actions").after(fresh);
    if (hadSearchFocus) {
        const search = fresh.querySelector("[data-invite-search]");
        search?.focus();
        search?.setSelectionRange(search.value.length, search.value.length);
    }
}

async function toggleInvite(rideId) {
    const opening = rides.openInvite !== rideId;
    rides.openInvite = opening ? rideId : null;
    rides.inviteSelection = new Set();
    rides.inviteFilter = "";
    renderRides();
    if (!opening) return;
    document.querySelector(`[data-invite-panel="${rideId}"]`)?.scrollIntoView({ behavior: "smooth", block: "nearest" });
    if (!rides.users) {
        try {
            const users = await fetchJson("/api/users");
            rides.users = users.map((u) => ({ id: u.id, username: u.username }));
        } catch (error) {
            setStatus(`Fahrer konnten nicht geladen werden: ${error.message}`, "error");
            rides.users = null;
            return;
        }
        rerenderInvite(rideId);
    }
}

function replaceRide(updated) {
    rides.list = rides.list.map((r) => (r.id === updated.id ? updated : r));
}

async function sendInvites(rideId) {
    const userIds = [...rides.inviteSelection];
    if (!userIds.length) return;
    try {
        const updated = await fetchJson(`/api/rides/${rideId}/invitations`, {
            method: "POST",
            body: JSON.stringify({ userIds })
        });
        replaceRide(updated);
        rides.inviteSelection = new Set();
        renderRides();
        setStatus(`${userIds.length === 1 ? "Einladung" : `${userIds.length} Einladungen`} verschickt.`, "ok");
    } catch (error) {
        setStatus(`Einladen fehlgeschlagen: ${error.message}`, "error");
    }
}

async function inviteClub(rideId, clubId) {
    try {
        const updated = await fetchJson(`/api/rides/${rideId}/invitations/club/${clubId}`, { method: "POST" });
        replaceRide(updated);
        renderRides();
        const club = rides.clubs.find((c) => c.id === clubId);
        setStatus(`Alle Mitglieder von ${club?.name || "deinem Club"} sind eingeladen.`, "ok");
    } catch (error) {
        setStatus(`Einladen fehlgeschlagen: ${error.message}`, "error");
    }
}

async function withdrawInvite(rideId, userId) {
    try {
        const updated = await fetchJson(`/api/rides/${rideId}/invitations/${userId}`, { method: "DELETE" });
        replaceRide(updated);
        rerenderInvite(rideId);
        setStatus("Einladung zurückgezogen.", "ok");
    } catch (error) {
        setStatus(`Zurückziehen fehlgeschlagen: ${error.message}`, "error");
    }
}

function onInviteInput(event) {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) return;
    if (target.dataset.inviteUser) {
        const id = Number(target.dataset.inviteUser);
        if (target.checked) rides.inviteSelection.add(id);
        else rides.inviteSelection.delete(id);
        rerenderInvite(Number(target.closest("[data-invite-panel]").dataset.invitePanel));
    } else if (target.dataset.inviteSearch) {
        rides.inviteFilter = target.value;
        rerenderInvite(Number(target.dataset.inviteSearch));
    }
}

// ---------- Chat / Kommentare ----------

function formatChatTime(ms) {
    const date = new Date(ms);
    const today = new Date();
    const sameDay = date.toDateString() === today.toDateString();
    return sameDay
        ? date.toLocaleTimeString("de-DE", { hour: "2-digit", minute: "2-digit" })
        : date.toLocaleString("de-DE", { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" });
}

function chatPanel(ride) {
    const panel = el("section", "ride-chat");
    panel.setAttribute("aria-label", `Chat zu ${ride.title}`);
    const list = el("ol", "ride-chat__list");
    const comments = rides.comments.get(ride.id);

    if (!comments) {
        list.appendChild(el("li", "ride-chat__empty", "Wird geladen…"));
    } else if (!comments.length) {
        list.appendChild(el("li", "ride-chat__empty", "Noch keine Nachrichten. Frag nach Tempo, Tankstopps oder wer wen abholt."));
    } else {
        comments.forEach((c) => {
            const item = el("li", `ride-chat__msg${c.mine ? " mine" : ""}`);
            const head = el("div", "ride-chat__head");
            const name = el("strong", null, c.mine ? "Du" : c.username);
            name.style.setProperty("--hue", avatarHue(c.username || "?"));
            head.append(name, el("time", null, formatChatTime(c.createdAt)));
            if (c.mayDelete) {
                const remove = el("button", "ride-chat__delete", "✕");
                remove.type = "button";
                remove.title = "Nachricht löschen";
                remove.setAttribute("aria-label", "Nachricht löschen");
                remove.dataset.deleteComment = String(c.id);
                remove.dataset.ride = String(ride.id);
                head.appendChild(remove);
            }
            item.append(head, el("p", null, c.text));
            list.appendChild(item);
        });
    }

    const form = el("form", "ride-chat__form");
    form.dataset.chatForm = String(ride.id);
    const input = el("textarea");
    input.rows = 2;
    input.maxLength = 1000;
    input.placeholder = "Nachricht an alle, die mitfahren …";
    input.value = rides.drafts.get(ride.id) || "";
    input.setAttribute("aria-label", "Nachricht");
    input.addEventListener("input", () => rides.drafts.set(ride.id, input.value));
    input.addEventListener("keydown", (event) => {
        // Enter sendet, Shift+Enter macht eine neue Zeile
        if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
            event.preventDefault();
            form.requestSubmit();
        }
    });
    const send = el("button", "primary", "Senden");
    send.type = "submit";
    form.append(input, send);
    form.addEventListener("submit", (event) => {
        event.preventDefault();
        sendComment(ride.id, input);
    });

    panel.append(list, form);
    // neueste Nachricht sichtbar
    window.requestAnimationFrame(() => { list.scrollTop = list.scrollHeight; });
    return panel;
}

async function loadComments(rideId) {
    try {
        const comments = await fetchJson(`/api/rides/${rideId}/comments`);
        const before = rides.comments.get(rideId);
        rides.comments.set(rideId, comments);
        const ride = rides.list.find((r) => r.id === rideId);
        if (ride) ride.commentCount = comments.length;
        // Nur neu zeichnen, wenn sich etwas geändert hat (sonst springt die Seite beim Tippen)
        if (!before || JSON.stringify(before) !== JSON.stringify(comments)) rerenderChat(rideId);
    } catch (error) {
        setStatus(`Chat konnte nicht geladen werden: ${error.message}`, "error");
    }
}

/** Nur den Chat einer Karte austauschen, Fokus im Textfeld behalten */
function rerenderChat(rideId) {
    const card = document.querySelector(`[data-ride-card="${rideId}"]`);
    const ride = rides.list.find((r) => r.id === rideId);
    if (!card || !ride) return;
    const old = card.querySelector(".ride-chat");
    const hadFocus = old?.contains(document.activeElement);
    const fresh = chatPanel(ride);
    if (old) old.replaceWith(fresh);
    else card.querySelector(".ride-card__main").appendChild(fresh);
    const button = card.querySelector("[data-chat-ride]");
    if (button) button.textContent = ride.commentCount ? `💬 Chat (${ride.commentCount})` : "💬 Chat";
    if (hadFocus) fresh.querySelector("textarea")?.focus();
}

function toggleChat(rideId) {
    if (rides.openChats.has(rideId)) {
        rides.openChats.delete(rideId);
    } else {
        rides.openChats.add(rideId);
        loadComments(rideId);
    }
    const card = document.querySelector(`[data-ride-card="${rideId}"]`);
    const button = card?.querySelector("[data-chat-ride]");
    if (button) {
        const open = rides.openChats.has(rideId);
        button.classList.toggle("active", open);
        button.setAttribute("aria-expanded", String(open));
    }
    if (rides.openChats.has(rideId)) rerenderChat(rideId);
    else card?.querySelector(".ride-chat")?.remove();
    scheduleChatPolling();
}

/** Offene Chats regelmäßig nachladen, solange die Seite sichtbar ist */
function scheduleChatPolling() {
    window.clearInterval(rides.chatTimer);
    rides.chatTimer = null;
    if (!rides.openChats.size) return;
    rides.chatTimer = window.setInterval(() => {
        if (document.visibilityState !== "visible") return;
        rides.openChats.forEach((id) => loadComments(id));
    }, CHAT_POLL_MS);
}

async function sendComment(rideId, input) {
    const text = input.value.trim();
    if (!text) return;
    input.disabled = true;
    try {
        await fetchJson(`/api/rides/${rideId}/comments`, { method: "POST", body: JSON.stringify({ text }) });
        rides.drafts.delete(rideId);
        input.value = "";
        await loadComments(rideId);
        document.querySelector(`[data-ride-card="${rideId}"] .ride-chat textarea`)?.focus();
    } catch (error) {
        setStatus(`Nachricht nicht gesendet: ${error.message}`, "error");
    } finally {
        input.disabled = false;
    }
}

async function deleteComment(rideId, commentId) {
    if (!window.confirm("Nachricht löschen?")) return;
    try {
        await fetchJson(`/api/rides/${rideId}/comments/${commentId}`, { method: "DELETE" });
        await loadComments(rideId);
    } catch (error) {
        setStatus(`Löschen fehlgeschlagen: ${error.message}`, "error");
    }
}

// ---------- Push-Erinnerungen ----------

function pushSupported() {
    return "serviceWorker" in navigator && "PushManager" in window && "Notification" in window;
}

/** Wie der Browser den VAPID-Schlüssel braucht: Base64url -> Bytes */
function base64UrlToBytes(text) {
    const base64 = text.replace(/-/g, "+").replace(/_/g, "/").padEnd(Math.ceil(text.length / 4) * 4, "=");
    return Uint8Array.from(atob(base64), (c) => c.charCodeAt(0));
}

async function currentPushSubscription() {
    const registration = await navigator.serviceWorker.getRegistration("/app/");
    return registration ? registration.pushManager.getSubscription() : null;
}

async function renderPushButton() {
    const button = byId("rides-push");
    if (!button) return;
    if (!pushSupported()) {
        // iOS: Web Push gibt es nur in der installierten App (zum Home-Bildschirm hinzufügen)
        const ios = /iPad|iPhone|iPod/.test(navigator.userAgent);
        button.hidden = false;
        button.disabled = true;
        button.textContent = "🔕 Erinnerungen";
        button.title = ios
            ? "Auf iPhone/iPad: Motograph erst über „Teilen → Zum Home-Bildschirm“ installieren, dann hier aktivieren."
            : "Dieser Browser unterstützt keine Push-Benachrichtigungen (oder die Seite läuft ohne HTTPS).";
        return;
    }
    button.hidden = false;
    button.disabled = false;
    const subscription = await currentPushSubscription().catch(() => null);
    const on = Boolean(subscription) && Notification.permission === "granted";
    button.classList.toggle("active", on);
    button.setAttribute("aria-pressed", String(on));
    button.textContent = on ? "🔔 Erinnerungen an" : "🔕 Erinnerungen aktivieren";
    button.title = on
        ? "Du bekommst eine Meldung am Vortag und eine Stunde vor jeder Ausfahrt, bei der du dabei bist, sowie bei neuen Chat-Nachrichten. Klicken zum Ausschalten."
        : Notification.permission === "denied"
            ? "Benachrichtigungen sind im Browser blockiert – in den Seiteneinstellungen erlauben."
            : "Meldung am Vortag und eine Stunde vor jeder Ausfahrt, bei der du dabei bist, sowie bei neuen Chat-Nachrichten.";
}

async function togglePush() {
    const button = byId("rides-push");
    button.disabled = true;
    try {
        const existing = await currentPushSubscription();
        if (existing && Notification.permission === "granted") {
            await fetchJson("/api/push/unsubscribe", { method: "POST", body: JSON.stringify({ endpoint: existing.endpoint }) }).catch(() => {});
            await existing.unsubscribe();
            setStatus("Erinnerungen auf diesem Gerät ausgeschaltet.", "ok");
            return;
        }

        const permission = await Notification.requestPermission();
        if (permission !== "granted") {
            setStatus("Ohne Erlaubnis für Benachrichtigungen geht es nicht – in den Seiteneinstellungen des Browsers änderbar.", "error");
            return;
        }
        const { publicKey } = await fetchJson("/api/push");
        const registration = await navigator.serviceWorker.ready;
        let subscription = existing;
        if (!subscription) {
            subscription = await registration.pushManager.subscribe({
                userVisibleOnly: true,
                applicationServerKey: base64UrlToBytes(publicKey)
            });
        }
        await fetchJson("/api/push/subscribe", { method: "POST", body: JSON.stringify(subscription.toJSON()) });
        await fetchJson("/api/push/test", { method: "POST" });
        setStatus("Erinnerungen an – zur Probe kommt gleich eine Benachrichtigung.", "ok");
    } catch (error) {
        setStatus(`Erinnerungen konnten nicht eingeschaltet werden: ${error.message}`, "error");
    } finally {
        renderPushButton();
    }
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
    if (byId("ride-club")) byId("ride-club").value = ride?.clubId ? String(ride.clubId) : "";
    renderClubHint();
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
        routeId,
        clubId: byId("ride-club")?.value ? Number(byId("ride-club").value) : null
    };

    const editing = rides.editingId;
    try {
        const saved = await fetchJson(editing ? `/api/rides/${editing}` : "/api/rides", {
            method: editing ? "PUT" : "POST",
            body: JSON.stringify(payload)
        });
        closeRideForm();
        if (rides.past && startsAt > Date.now()) setRidesFilter(false);
        else await loadRides();
        if (editing) {
            setStatus("Ausfahrt gespeichert.", "ok");
        } else if (saved.clubId) {
            setStatus(`Ausfahrt angelegt – alle Mitglieder von ${saved.clubName} sind eingeladen.`, "ok");
        } else {
            // Fahrplan Schritt 3: gleich den Einladen-Bereich öffnen
            setStatus("Ausfahrt angelegt – du bist automatisch dabei. Schritt 3: Lade jetzt deine Leute ein.", "ok");
            if (!rides.past) toggleInvite(saved.id);
        }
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

    if (target.dataset.chatRide) {
        toggleChat(Number(target.dataset.chatRide));
        return;
    }

    if (target.dataset.inviteRide) {
        toggleInvite(Number(target.dataset.inviteRide));
        return;
    }
    if (target.dataset.inviteSend) {
        sendInvites(Number(target.dataset.inviteSend));
        return;
    }
    if (target.dataset.inviteClub) {
        inviteClub(Number(target.dataset.ride), Number(target.dataset.inviteClub));
        return;
    }
    if (target.dataset.inviteAll) {
        target.dataset.inviteAll.split(",").forEach((id) => rides.inviteSelection.add(Number(id)));
        rerenderInvite(Number(target.dataset.ride));
        return;
    }
    if (target.dataset.uninvite) {
        withdrawInvite(Number(target.dataset.ride), Number(target.dataset.uninvite));
        return;
    }

    if (target.dataset.deleteComment) {
        deleteComment(Number(target.dataset.ride), Number(target.dataset.deleteComment));
        return;
    }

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
    byId("rides-list").addEventListener("input", onInviteInput);
    byId("rides-push")?.addEventListener("click", togglePush);
    renderPushButton();

    byId("ride-club")?.addEventListener("change", renderClubHint);

    const params = new URLSearchParams(window.location.search);
    const focus = Number(params.get("ride"));
    if (focus) rides.focusRide = focus;
    if (params.has("new")) {
        rides.prefill = { route: Number(params.get("route")) || null, club: Number(params.get("club")) || null };
    }

    Promise.all([loadRouteOptions(), loadClubOptions()]).then(openPrefilledForm);
    loadRides();
}

initRides();
