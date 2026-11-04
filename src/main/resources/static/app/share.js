// ===================== Geteilte Route (share.html, ohne Anmeldung) =====================
// Bewusst ohne app.js: das wuerde /api/me aufrufen und ohne Login staendig neu laden.

(function () {
    const $ = (id) => document.getElementById(id);

    function formatDuration(minutes) {
        if (typeof minutes !== "number" || Number.isNaN(minutes)) return "-";
        const total = Math.round(minutes);
        const h = Math.floor(total / 60);
        return h > 0 ? `${h} h ${total % 60} min` : `${total} min`;
    }

    // gleiche Grenzen wie curvinessLabel in app.js
    function curvinessText(value) {
        if (typeof value !== "number" || !(value > 0)) return "-";
        if (value < 40) return "kaum Kurven";
        if (value < 80) return "leicht kurvig";
        if (value < 150) return "kurvig";
        return "sehr kurvig";
    }

    function parse(text, fallback) {
        try {
            return text ? JSON.parse(text) : fallback;
        } catch {
            return fallback;
        }
    }

    function showError(message) {
        $("share-name").textContent = "Tour nicht verfügbar";
        $("share-status").textContent = message;
        $("share-status").className = "status error";
        $("share-open").hidden = true;
        $("share-google").hidden = true;
    }

    /** Google Maps erlaubt ueber die URL nur wenige Zwischenziele -> gleichmaessig auswaehlen */
    function googleMapsUrl(waypoints) {
        const coord = (w) => `${w.lat},${w.lng}`;
        const vias = waypoints.slice(1, -1);
        const step = Math.max(1, Math.ceil(vias.length / 8));
        const picked = vias.filter((_, i) => i % step === 0).slice(0, 8);
        const params = new URLSearchParams({
            api: "1",
            origin: coord(waypoints[0]),
            destination: coord(waypoints[waypoints.length - 1]),
            travelmode: "driving"
        });
        if (picked.length) params.set("waypoints", picked.map(coord).join("|"));
        return `https://www.google.com/maps/dir/?${params}`;
    }

    async function init() {
        const token = new URLSearchParams(window.location.search).get("t");
        const map = L.map("share-map", { zoomControl: false }).setView([47.4, 11.3], 8);
        L.control.zoom({ position: "topright" }).addTo(map);
        L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
            maxZoom: 19,
            crossOrigin: true,
            attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noreferrer">OpenStreetMap</a> contributors'
        }).addTo(map);

        if (!token) {
            showError("Der Link ist unvollständig.");
            return;
        }

        let route;
        try {
            const response = await fetch(`/api/share/${encodeURIComponent(token)}`, { headers: { Accept: "application/json" } });
            if (response.status === 404) {
                showError("Diese Tour wird nicht mehr geteilt oder der Link ist falsch.");
                return;
            }
            if (!response.ok) throw new Error(`HTTP ${response.status}`);
            route = await response.json();
        } catch (error) {
            showError(`Tour konnte nicht geladen werden (${error.message}).`);
            return;
        }

        document.title = `Motograph – ${route.name}`;
        $("share-name").textContent = route.name || "Motorradtour";
        $("share-by").textContent = route.sharedBy ? `Geteilt von ${route.sharedBy}` : "Geteilte Tour";
        $("share-distance").textContent = `${Number(route.distanceKm).toFixed(1)} km`;
        $("share-duration").textContent = formatDuration(route.durationMin);
        $("share-elevation").textContent = route.elevationGain ? `${Math.round(route.elevationGain)} hm` : "-";
        $("share-curviness").textContent = curvinessText(route.curviness);
        $("share-open").href = `/app/map.html?share=${encodeURIComponent(token)}`;

        const waypoints = parse(route.waypointsJson, []).filter((w) => typeof w.lat === "number");
        const list = $("share-stops");
        waypoints.forEach((w, index) => {
            const role = index === 0 ? "start" : index === waypoints.length - 1 ? "end" : "via";
            const item = document.createElement("li");
            item.className = `trip-stop ${role}`;
            item.innerHTML = '<span class="stop-badge"></span><div><strong></strong></div>';
            item.querySelector(".stop-badge").textContent = String.fromCharCode(65 + index);
            item.querySelector("strong").textContent = (w.label || "Punkt").split(",").slice(0, 2).join(",");
            item.addEventListener("click", () => map.setView([w.lat, w.lng], 13));
            list.appendChild(item);

            L.marker([w.lat, w.lng], {
                icon: L.divIcon({
                    className: "",
                    html: `<div class="stop-marker ${role}">${String.fromCharCode(65 + index)}</div>`,
                    iconSize: [30, 30],
                    iconAnchor: [15, 15]
                })
            }).addTo(map);
        });

        if (waypoints.length >= 2) $("share-google").href = googleMapsUrl(waypoints);
        else $("share-google").hidden = true;

        const geometry = parse(route.geometryJson, []);
        if (geometry.length >= 2) {
            const line = L.polyline(geometry.map(([lng, lat]) => [lat, lng]), { color: "#0ea5e9", weight: 5, opacity: 0.92 }).addTo(map);
            map.fitBounds(line.getBounds(), { padding: [40, 40] });
        } else if (waypoints.length) {
            map.fitBounds(L.latLngBounds(waypoints.map((w) => [w.lat, w.lng])), { padding: [40, 40] });
        }
    }

    init();
})();
