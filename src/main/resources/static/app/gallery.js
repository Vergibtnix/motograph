// ===================== Routen-Galerie (gallery.html, auch ohne Anmeldung) =====================
// Bewusst ohne app.js (wie share.js): das wuerde ohne Login staendig neu laden.
// Angemeldete Fahrer können hier zusaetzlich bewerten.

(function () {
    const $ = (id) => document.getElementById(id);

    const gallery = {
        items: [],
        minCurviness: "",
        near: null,          // { lat, lng, label }
        loggedIn: false,
        csrf: "",
        maps: [],
        seq: 0,
        timer: null
    };

    // ---------- Hilfen (gleiche Grenzen/Formate wie app.js) ----------

    function formatDuration(minutes) {
        if (typeof minutes !== "number" || Number.isNaN(minutes)) return null;
        const total = Math.round(minutes);
        const h = Math.floor(total / 60);
        return h > 0 ? `${h} h ${total % 60} min` : `${total} min`;
    }

    function curvinessText(value) {
        if (typeof value !== "number" || !(value > 0)) return null;
        if (value < 40) return "kaum Kurven";
        if (value < 80) return "leicht kurvig";
        if (value < 150) return "kurvig";
        return "sehr kurvig";
    }

    function setStatus(text, type = "") {
        const status = $("gallery-status");
        status.textContent = text;
        status.className = `status ${type}`.trim();
    }

    function el(tag, className, text) {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (text != null) node.textContent = text;
        return node;
    }

    function csrfCookie() {
        const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
        return match ? decodeURIComponent(match[1]) : "";
    }

    // ---------- Anmeldung (optional) ----------

    async function detectLogin() {
        try {
            const response = await fetch("/api/me", { headers: { Accept: "application/json" }, redirect: "manual" });
            if (!response.ok) return;
            const me = await response.json();
            gallery.loggedIn = true;
            // Angemeldet: volle Navigation statt Anmelden/Registrieren
            const tabs = document.querySelector(".topbar-tabs");
            if (tabs) tabs.hidden = false;
            const badge = el("span", "badge", me.username);
            badge.dataset.initial = (me.username || "?").charAt(0);
            const link = $("gallery-app-link");
            link.textContent = "Meine Routen";
            link.href = "/app/routes.html";
            link.classList.add("primary");
            $("gallery-register")?.remove();
            link.before(badge);
        } catch {
            // nicht angemeldet: Galerie nur lesend
        }
    }

    // ---------- Suche ----------

    function query() {
        const params = new URLSearchParams();
        const q = $("gallery-q").value.trim();
        if (q) params.set("q", q);
        const [min, max] = $("gallery-length").value.split("-");
        if (min) params.set("minKm", min);
        if (max) params.set("maxKm", max);
        if (gallery.minCurviness) params.set("minCurviness", gallery.minCurviness);
        if (gallery.near) {
            params.set("lat", gallery.near.lat.toFixed(5));
            params.set("lng", gallery.near.lng.toFixed(5));
            params.set("radiusKm", $("gallery-radius").value);
        }
        const sort = $("gallery-sort").value;
        if (sort !== "nearest" || gallery.near) params.set("sort", sort);
        return params;
    }

    function scheduleLoad() {
        window.clearTimeout(gallery.timer);
        gallery.timer = window.setTimeout(load, 250);
    }

    async function load() {
        const seq = ++gallery.seq;
        const params = query();
        // Filter in der Adresse merken, damit man Suchen teilen kann
        const url = new URL(window.location.href);
        url.search = params.toString();
        if (gallery.near) url.searchParams.set("place", gallery.near.label);
        window.history.replaceState(null, "", url);

        try {
            const response = await fetch(`/api/gallery?${params}`, { headers: { Accept: "application/json" } });
            if (!response.ok) throw new Error(`HTTP ${response.status}`);
            const items = await response.json();
            if (seq !== gallery.seq) return;
            gallery.items = items;
            render();
            setStatus("");
        } catch (error) {
            if (seq === gallery.seq) setStatus(`Galerie konnte nicht geladen werden (${error.message}).`, "error");
        }
    }

    async function searchPlace() {
        const text = $("gallery-place").value.trim();
        if (!text) {
            gallery.near = null;
            load();
            return;
        }
        setStatus("Ort wird gesucht…");
        try {
            const response = await fetch(
                `https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&accept-language=de&q=${encodeURIComponent(text)}`,
                { headers: { Accept: "application/json" } });
            const [hit] = await response.json();
            if (!hit) {
                setStatus(`„${text}“ nicht gefunden.`, "error");
                return;
            }
            const label = (hit.display_name || text).split(",").slice(0, 2).join(",").trim();
            gallery.near = { lat: Number(hit.lat), lng: Number(hit.lon), label };
            $("gallery-place").value = label;
            if ($("gallery-sort").value === "rating") $("gallery-sort").value = "nearest";
            load();
        } catch (error) {
            setStatus(`Ortssuche fehlgeschlagen (${error.message}).`, "error");
        }
    }

    function locate() {
        if (!navigator.geolocation) {
            setStatus("Dieser Browser kann den Standort nicht ermitteln.", "error");
            return;
        }
        setStatus("Standort wird ermittelt…");
        navigator.geolocation.getCurrentPosition((position) => {
            gallery.near = { lat: position.coords.latitude, lng: position.coords.longitude, label: "Mein Standort" };
            $("gallery-place").value = "Mein Standort";
            $("gallery-sort").value = "nearest";
            load();
        }, () => setStatus("Standort nicht verfügbar (auf dem Handy braucht es HTTPS).", "error"),
        { enableHighAccuracy: false, timeout: 15000, maximumAge: 600000 });
    }

    // ---------- Anzeige ----------

    function render() {
        gallery.maps.forEach((map) => map.remove());
        gallery.maps = [];
        const grid = $("gallery-grid");
        grid.innerHTML = "";

        const count = gallery.items.length;
        const where = gallery.near ? ` im Umkreis von ${$("gallery-radius").value} km um ${gallery.near.label}` : "";
        $("gallery-count").textContent = `${count} ${count === 1 ? "Tour" : "Touren"}${where}`;

        if (!count) {
            grid.innerHTML = '<p class="routes-empty">Keine Tour passt zu deinen Filtern. Teile deine eigene: Routen → 🔗 → „In der Galerie zeigen“.</p>';
            return;
        }
        gallery.items.forEach((item) => grid.appendChild(card(item)));
        gallery.items.forEach((item) => {
            const box = grid.querySelector(`[data-gallery-map="${item.id}"]`);
            if (box) drawMap(box, item.preview);
        });
    }

    function card(item) {
        const shareUrl = `/app/share.html?t=${encodeURIComponent(item.token)}`;
        const article = el("article", "route-card gallery-card");

        const mapBox = el("div", "route-card__map");
        mapBox.dataset.galleryMap = String(item.id);
        mapBox.innerHTML = '<div class="route-card__placeholder" aria-hidden="true">🏍</div>';
        mapBox.addEventListener("click", () => { window.location.href = shareUrl; });

        const gpx = el("a", "route-card__icon route-card__gpx", "⬇");
        gpx.href = `/api/share/${encodeURIComponent(item.token)}/gpx`;
        gpx.setAttribute("download", "");
        gpx.title = "Als GPX herunterladen";
        gpx.setAttribute("aria-label", "Als GPX herunterladen");

        const body = el("a", "route-card__body");
        body.href = shareUrl;
        const facts = [`${Number(item.distanceKm).toFixed(1)} km`];
        const duration = formatDuration(item.durationMin);
        if (duration) facts.push(duration);
        if (item.elevationGain) facts.push(`${Math.round(item.elevationGain)} hm`);
        const curve = curvinessText(item.curviness);
        if (curve) facts.push(`〰 ${curve}`);
        if (item.distanceToKm != null) facts.push(`📍 ${item.distanceToKm.toFixed(0)} km entfernt`);
        body.append(
            el("p", "route-card__facts", facts.join("  |  ")),
            el("h3", "route-card__title", item.name || "Motorradtour"),
            el("p", "route-card__sub", [
                item.start && item.end && item.start !== item.end ? `${item.start} – ${item.end}` : item.start,
                item.sharedBy ? `von ${item.sharedBy}` : null
            ].filter(Boolean).join(" · "))
        );

        article.append(mapBox, gpx, body, rating(item));
        return article;
    }

    function rating(item) {
        const box = el("div", "route-card__rating");
        const summary = item.ratingCount ? `Ø ${item.averageRating.toFixed(1)} (${item.ratingCount})` : "Noch nicht bewertet";
        if (gallery.loggedIn) {
            const stars = el("div", "stars");
            // absteigend im HTML, per row-reverse aufsteigend angezeigt (wie in app.js)
            [5, 4, 3, 2, 1].forEach((n) => {
                const star = el("button", `star ${item.averageRating != null && n <= Math.round(item.averageRating) ? "on" : ""}`, "★");
                star.type = "button";
                star.title = `${n} ${n === 1 ? "Stern" : "Sterne"}`;
                star.setAttribute("aria-label", `Mit ${n} ${n === 1 ? "Stern" : "Sternen"} bewerten`);
                star.addEventListener("click", () => rate(item, n));
                stars.appendChild(star);
            });
            box.appendChild(stars);
        } else {
            box.appendChild(el("span", "gallery-stars", item.ratingCount ? "★".repeat(Math.round(item.averageRating)).padEnd(5, "☆") : "☆☆☆☆☆"));
        }
        box.appendChild(el("span", null, summary));
        return box;
    }

    async function rate(item, stars) {
        try {
            const response = await fetch(`/api/routes/${item.id}/rating`, {
                method: "POST",
                headers: { "Content-Type": "application/json", "X-XSRF-TOKEN": csrfCookie() },
                body: JSON.stringify({ stars })
            });
            if (!response.ok) throw new Error(`HTTP ${response.status}`);
            const overview = await response.json();
            item.averageRating = overview.averageRating;
            item.ratingCount = overview.ratingCount;
            render();
            setStatus(`„${item.name}“ mit ${stars} ${stars === 1 ? "Stern" : "Sternen"} bewertet.`, "ok");
        } catch (error) {
            setStatus(`Bewertung fehlgeschlagen (${error.message}).`, "error");
        }
    }

    function drawMap(container, preview) {
        if (typeof window.L === "undefined" || !Array.isArray(preview) || preview.length < 2) return;
        const latlngs = preview.map(([lng, lat]) => [lat, lng]);
        container.innerHTML = "";
        const map = L.map(container, {
            zoomControl: false, attributionControl: false, dragging: false, scrollWheelZoom: false,
            doubleClickZoom: false, boxZoom: false, keyboard: false, touchZoom: false
        });
        L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", { maxZoom: 19, crossOrigin: true }).addTo(map);
        const line = L.polyline(latlngs, { color: "#f97316", weight: 4, opacity: 0.95 }).addTo(map);
        const flag = (cls, symbol) => L.divIcon({ className: "", html: `<div class="card-flag ${cls}">${symbol}</div>`, iconSize: [22, 22], iconAnchor: [11, 11] });
        L.marker(latlngs[0], { icon: flag("start", ""), interactive: false }).addTo(map);
        L.marker(latlngs[latlngs.length - 1], { icon: flag("end", "⚑"), interactive: false }).addTo(map);
        map.fitBounds(line.getBounds(), { padding: [18, 18] });
        gallery.maps.push(map);
    }

    // ---------- Start ----------

    function restoreFromUrl() {
        const params = new URLSearchParams(window.location.search);
        if (params.get("q")) $("gallery-q").value = params.get("q");
        const min = params.get("minKm") || "";
        const max = params.get("maxKm") || "";
        const length = `${min}-${max}`;
        if ([...$("gallery-length").options].some((o) => o.value === length)) $("gallery-length").value = length;
        if (params.get("sort")) $("gallery-sort").value = params.get("sort").toLowerCase();
        if (params.get("radiusKm")) $("gallery-radius").value = params.get("radiusKm");
        gallery.minCurviness = params.get("minCurviness") || "";
        document.querySelectorAll("[data-curvy]").forEach((chip) => chip.classList.toggle("active", chip.dataset.curvy === gallery.minCurviness));
        const lat = Number(params.get("lat"));
        const lng = Number(params.get("lng"));
        if (params.has("lat") && Number.isFinite(lat) && Number.isFinite(lng)) {
            gallery.near = { lat, lng, label: params.get("place") || "Gewählter Ort" };
            $("gallery-place").value = gallery.near.label;
        }
    }

    function init() {
        restoreFromUrl();

        $("gallery-filters").addEventListener("submit", (event) => event.preventDefault());
        $("gallery-q").addEventListener("input", scheduleLoad);
        $("gallery-length").addEventListener("change", load);
        $("gallery-sort").addEventListener("change", load);
        $("gallery-radius").addEventListener("change", () => { if (gallery.near) load(); });
        $("gallery-place").addEventListener("keydown", (event) => {
            if (event.key === "Enter") {
                event.preventDefault();
                searchPlace();
            }
        });
        $("gallery-place").addEventListener("search", () => {
            // "x" im Suchfeld: Umkreis wieder aus
            if (!$("gallery-place").value.trim() && gallery.near) {
                gallery.near = null;
                load();
            }
        });
        $("gallery-locate").addEventListener("click", locate);
        document.querySelectorAll("[data-curvy]").forEach((chip) => {
            chip.addEventListener("click", () => {
                gallery.minCurviness = chip.dataset.curvy;
                document.querySelectorAll("[data-curvy]").forEach((c) => c.classList.toggle("active", c === chip));
                load();
            });
        });

        // Erst wissen, ob angemeldet (Sterne anklickbar), dann laden
        detectLogin().finally(load);
    }

    init();
})();
