package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vergibtnix.motograph.util.GeoUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class RoutingService {

    public record GeoPoint(double lat, double lng) {}

    /**
     * Autobahnen bzw. Mautstrassen meiden.
     * curvy = kurvige Strecke bevorzugen (Valhalla kennt kein "kurvig"-Gewicht: Autobahnen werden gemieden
     * und aus den Alternativrouten die kurvigste genommen).
     */
    public record RoutingOptions(boolean avoidMotorways, boolean avoidTolls, boolean curvy,
                                 List<List<List<Double>>> excludePolygons) {
        public RoutingOptions(boolean avoidMotorways, boolean avoidTolls) {
            this(avoidMotorways, avoidTolls, false);
        }

        public RoutingOptions(boolean avoidMotorways, boolean avoidTolls, boolean curvy) {
            this(avoidMotorways, avoidTolls, curvy, List.of());
        }

        public RoutingOptions {
            excludePolygons = excludePolygons == null ? List.of() : List.copyOf(excludePolygons);
        }

        /** Gleiche Optionen, aber diese Bereiche (geschlossene Ringe [lng, lat]) meiden, z.B. gesperrte Paesse */
        public RoutingOptions excluding(List<List<List<Double>>> polygons) {
            return new RoutingOptions(avoidMotorways, avoidTolls, curvy, polygons);
        }

        boolean any() {
            return avoidMotorways || avoidTolls || curvy || !excludePolygons.isEmpty();
        }
    }

    /** Eine Alternative darf hoechstens so viel laenger dauern, um als "kurvige Route" genommen zu werden. */
    private static final double CURVY_MAX_EXTRA_TIME = 1.4;

    /**
     * geometry = GeoJSON-Koordinaten [lng, lat], elevationProfile = [[km, hoehe], ...].
     * Hoehenwerte sind 0 bzw. leer, wenn der Hoehendienst nicht erreichbar war.
     * hasMotorway/hasToll sind nur bekannt (nicht null), wenn ueber Valhalla geroutet wurde.
     * curviness = Grad Richtungsaenderung pro km (siehe GeoUtils.curviness).
     * closures = saisonale Sperren auf bzw. nahe der Strecke (siehe SeasonalClosureService), sonst leer.
     */
    public record RoutingResult(double distanceKm, double durationMin, List<List<Double>> geometry,
                                double elevationGain, double elevationLoss, List<List<Double>> elevationProfile,
                                Boolean hasMotorway, Boolean hasToll, List<Step> steps, double curviness,
                                List<SeasonalClosureService.ClosureNotice> closures) {

        public RoutingResult withClosures(List<SeasonalClosureService.ClosureNotice> notices) {
            return new RoutingResult(distanceKm, durationMin, geometry, elevationGain, elevationLoss, elevationProfile,
                    hasMotorway, hasToll, steps, curviness, List.copyOf(notices));
        }
    }

    /**
     * Ein Abbiegehinweis fuer die Navigation.
     * sign = depart, arrive, waypoint, straight, slight-left/right, left/right, sharp-left/right, uturn, roundabout
     * road = Strassenname/-nummer danach (kann leer sein), exit = Kreisverkehr-Ausfahrt (sonst null)
     * exitNumber = Nummer der Autobahn-/Schnellstrassen-Ausfahrt ("12", "3a"), sonst null
     * toward = Wegweiser-Text wie auf dem blauen/gruenen Schild ("A 9 · München, Nürnberg"), sonst null
     * lanes = Fahrspuren an der Kreuzung von links nach rechts (nur OSRM liefert sie), sonst null
     */
    public record Step(double lat, double lng, String sign, String instruction, String road, Integer exit,
                       String exitNumber, String toward, List<Lane> lanes) {}

    /** Eine Fahrspur: Pfeile darauf (left, slight left, straight, right, ...) und ob sie fuer das Manoever passt. */
    public record Lane(List<String> indications, boolean valid) {}

    private record Route(double distanceKm, double durationMin, List<List<Double>> line,
                         Boolean hasMotorway, Boolean hasToll, List<Step> steps) {}

    private final String osrmUrl;
    private final String valhallaUrl;
    private final ElevationService elevationService;

    // Standard-Factory (JDK HttpClient) versucht die unkomprimierte OSRM-Antwort zu entpacken
    // -> "ZipException: incorrect header check". HttpURLConnection macht das nicht.
    private final RestClient restClient = RestClient.builder()
            .requestFactory(timeouts(new SimpleClientHttpRequestFactory()))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();

    public RoutingService(@Value("${motograph.routing.osrm-url}") String osrmUrl,
                          @Value("${motograph.routing.valhalla-url}") String valhallaUrl,
                          ElevationService elevationService) {
        this.osrmUrl = osrmUrl.replaceAll("/+$", "") + "/route/v1/driving/";
        this.valhallaUrl = valhallaUrl.replaceAll("/+$", "") + "/route";
        this.elevationService = elevationService;
    }

    public RoutingResult calculate(List<GeoPoint> points, RoutingOptions options) {
        if (points == null || points.size() < 2) {
            throw new IllegalArgumentException("Mindestens Start und Ziel werden benötigt.");
        }

        // OSRM kann (zumindest der oeffentliche Server) nichts ausschliessen, Valhalla schon
        Route route = options.any() ? valhalla(points, options) : osrm(points);

        double curviness = GeoUtils.curviness(route.line());

        ElevationService.ElevationResult elevation = elevationService.profile(route.line());
        if (elevation == null) {
            return new RoutingResult(route.distanceKm(), route.durationMin(), route.line(), 0, 0, List.of(),
                    route.hasMotorway(), route.hasToll(), route.steps(), curviness, List.of());
        }
        return new RoutingResult(route.distanceKm(), route.durationMin(), route.line(),
                elevation.gain(), elevation.loss(), elevation.profile(),
                route.hasMotorway(), route.hasToll(), route.steps(), curviness, List.of());
    }

    private Route osrm(List<GeoPoint> points) {
        String coords = points.stream()
                .map(p -> p.lng() + "," + p.lat())
                .collect(Collectors.joining(";"));

        // Als reinen Text holen, damit kein JSON-Converter von Spring beteiligt ist
        JsonNode root = parse(restClient.get()
                .uri(osrmUrl + coords + "?overview=full&geometries=geojson&steps=true")
                .retrieve()
                .body(String.class));

        String code = root.path("code").asText();
        if (!"Ok".equals(code)) {
            throw new IllegalStateException("Keine Route gefunden (" + code + ").");
        }

        JsonNode routes = root.path("routes");
        if (!routes.isArray() || routes.size() == 0) {
            throw new IllegalStateException("Keine Route gefunden.");
        }

        JsonNode route = routes.get(0);
        List<List<Double>> line = new ArrayList<>();
        for (JsonNode c : route.path("geometry").path("coordinates")) {
            line.add(List.of(c.get(0).asDouble(), c.get(1).asDouble()));
        }
        return new Route(route.path("distance").asDouble() / 1000.0, route.path("duration").asDouble() / 60.0,
                line, null, null, osrmSteps(route.path("legs")));
    }

    private static List<Step> osrmSteps(JsonNode legs) {
        List<Step> steps = new ArrayList<>();
        int legCount = legs.size();
        for (int legIndex = 0; legIndex < legCount; legIndex++) {
            boolean lastLeg = legIndex == legCount - 1;
            for (JsonNode step : legs.get(legIndex).path("steps")) {
                JsonNode maneuver = step.path("maneuver");
                String type = maneuver.path("type").asText();
                String modifier = maneuver.path("modifier").asText("straight");
                String road = roadName(step.path("name").asText(""), step.path("ref").asText(""));
                Integer exit = maneuver.hasNonNull("exit") ? maneuver.get("exit").asInt() : null;
                // exits = ref des motorway_junction (Ausfahrtsnummer), destinations = Wegweiser ("A 9: München, Nürnberg")
                String exitNumber = blankToNull(firstPart(step.path("exits").asText("")));
                String toward = blankToNull(step.path("destinations").asText("").replaceFirst(":\\s*", " · "));
                List<Lane> lanes = osrmLanes(step.path("intersections"));

                // Unwichtiges bzw. schon im Kreisverkehr-Hinweis Enthaltenes weglassen
                if (type.equals("depart") && legIndex > 0) continue;
                if (type.equals("arrive") && !lastLeg) type = "waypoint";
                if (type.equals("notification") || type.equals("exit roundabout") || type.equals("exit rotary")) continue;
                if ((type.equals("new name") || type.equals("use lane")) && modifier.equals("straight")) continue;
                // Spuren nur zeigen, wenn nicht alle passen (sonst ist das Bild ohne Aussage)
                if (!hasRestrictedLanes(lanes)) lanes = null;

                String sign = switch (type) {
                    case "depart" -> "depart";
                    case "arrive" -> "arrive";
                    case "waypoint" -> "waypoint";
                    case "roundabout", "rotary", "roundabout turn" -> "roundabout";
                    case "on ramp", "off ramp", "fork" -> modifier.contains("left") ? "slight-left"
                            : modifier.contains("right") ? "slight-right" : "straight";
                    default -> signFromModifier(modifier);
                };
                String onto = road.isEmpty() ? "" : " auf " + road;
                String exitLabel = exitNumber == null ? "Ausfahrt" : "Ausfahrt " + exitNumber;
                String direction = toward == null ? onto : " Richtung " + towardPlaces(toward);
                String instruction = switch (type) {
                    case "depart" -> "Losfahren" + onto;
                    case "arrive" -> "Ziel erreicht";
                    case "waypoint" -> "Zwischenstopp erreicht";
                    case "roundabout", "rotary", "roundabout turn" -> exit != null
                            ? "Im Kreisverkehr die " + exit + ". Ausfahrt nehmen" + onto
                            : "In den Kreisverkehr einfahren" + onto;
                    case "merge" -> "Einfädeln" + onto;
                    case "on ramp" -> "Auffahrt" + side(modifier) + " nehmen" + direction;
                    case "off ramp" -> exitLabel + side(modifier) + " nehmen" + direction;
                    case "fork" -> "An der Gabelung" + side(modifier) + " halten" + direction;
                    default -> modifierText(modifier) + onto;
                };

                JsonNode location = maneuver.path("location");
                steps.add(new Step(location.get(1).asDouble(), location.get(0).asDouble(), sign, instruction, road, exit,
                        exitNumber, toward, lanes));
            }
        }
        return steps;
    }

    /**
     * Spuren am Manoeverpunkt. OSRM legt sie an die erste Kreuzung des Schritts; liegt dort keine,
     * die letzte Kreuzung davor mit Spurinfo (bei "off ramp" steht sie oft erst am Abzweig).
     */
    private static List<Lane> osrmLanes(JsonNode intersections) {
        if (!intersections.isArray()) return null;
        for (JsonNode intersection : intersections) {
            JsonNode lanes = intersection.path("lanes");
            if (!lanes.isArray() || lanes.isEmpty()) continue;
            List<Lane> result = new ArrayList<>();
            for (JsonNode lane : lanes) {
                List<String> indications = new ArrayList<>();
                for (JsonNode indication : lane.path("indications")) indications.add(indication.asText());
                result.add(new Lane(indications, lane.path("valid").asBoolean(false)));
            }
            return result.size() >= 2 ? result : null;
        }
        return null;
    }

    private static boolean hasRestrictedLanes(List<Lane> lanes) {
        return lanes != null && lanes.stream().anyMatch(lane -> !lane.valid());
    }

    /** "A 9 · München, Nürnberg" -> "München, Nürnberg" fuer die Ansage */
    private static String towardPlaces(String toward) {
        int dot = toward.indexOf(" · ");
        return dot >= 0 ? toward.substring(dot + 3) : toward;
    }

    /** OSRM trennt mehrere Werte mit ";" */
    private static String firstPart(String value) {
        int semicolon = value.indexOf(';');
        return (semicolon >= 0 ? value.substring(0, semicolon) : value).trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String roadName(String name, String ref) {
        if (!name.isBlank() && !ref.isBlank()) return name.trim() + " (" + ref.trim() + ")";
        return name.isBlank() ? ref.trim() : name.trim();
    }

    private static String side(String modifier) {
        if (modifier.contains("left")) return " links";
        if (modifier.contains("right")) return " rechts";
        return "";
    }

    private static String signFromModifier(String modifier) {
        return switch (modifier) {
            case "uturn" -> "uturn";
            case "sharp right" -> "sharp-right";
            case "right" -> "right";
            case "slight right" -> "slight-right";
            case "sharp left" -> "sharp-left";
            case "left" -> "left";
            case "slight left" -> "slight-left";
            default -> "straight";
        };
    }

    private static String modifierText(String modifier) {
        return switch (modifier) {
            case "uturn" -> "Wenden";
            case "sharp right" -> "Scharf rechts abbiegen";
            case "right" -> "Rechts abbiegen";
            case "slight right" -> "Leicht rechts halten";
            case "sharp left" -> "Scharf links abbiegen";
            case "left" -> "Links abbiegen";
            case "slight left" -> "Leicht links halten";
            default -> "Geradeaus weiterfahren";
        };
    }

    private Route valhalla(List<GeoPoint> points, RoutingOptions options) {
        // 0 = so weit wie moeglich meiden, 0.5 = neutral
        Map<String, Object> motorcycle = new LinkedHashMap<>();
        motorcycle.put("use_highways", options.avoidMotorways() || options.curvy() ? 0.0 : 0.5);
        motorcycle.put("use_tolls", options.avoidTolls() ? 0.0 : 0.5);

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("locations", points.stream().map(p -> Map.of("lat", p.lat(), "lon", p.lng())).toList());
        request.put("costing", "motorcycle");
        request.put("costing_options", Map.of("motorcycle", motorcycle));
        request.put("units", "kilometers");
        request.put("directions_type", "maneuvers");
        request.put("language", "de-DE");
        if (!options.excludePolygons().isEmpty()) {
            request.put("exclude_polygons", options.excludePolygons());
        }
        // Valhalla liefert Alternativen nur fuer Start + Ziel ohne Zwischenstopps
        boolean alternates = options.curvy() && points.size() == 2;
        if (alternates) {
            request.put("alternates", 2);
        }

        String json;
        try {
            json = mapper.writeValueAsString(request);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }

        String body;
        try {
            body = restClient.post()
                    .uri(valhallaUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("User-Agent", "Motograph/1.0 (lokale Tourenplanung)")
                    .body(json)
                    .retrieve()
                    .body(String.class);
        } catch (org.springframework.web.client.HttpClientErrorException e) {
            // Valhalla meldet z.B. "No path could be found for input" als 400
            String message = parse(e.getResponseBodyAsString()).path("error").asText(e.getMessage());
            throw new IllegalStateException("Keine Route gefunden (" + message + ").");
        }

        JsonNode root = parse(body);
        JsonNode trip = root.path("trip");
        if (trip.isMissingNode()) {
            throw new IllegalStateException("Keine Route gefunden.");
        }

        Route best = valhallaTrip(trip);
        if (alternates) {
            double bestScore = GeoUtils.curviness(best.line());
            double maxDuration = best.durationMin() * CURVY_MAX_EXTRA_TIME;
            for (JsonNode alternate : root.path("alternates")) {
                Route candidate = valhallaTrip(alternate.path("trip"));
                double score = GeoUtils.curviness(candidate.line());
                if (candidate.durationMin() <= maxDuration && score > bestScore) {
                    best = candidate;
                    bestScore = score;
                }
            }
        }
        return best;
    }

    private Route valhallaTrip(JsonNode trip) {
        // Jede Teilstrecke hat eine eigene Linie; der erste Punkt ist jeweils der letzte der vorigen
        List<List<Double>> line = new ArrayList<>();
        List<Step> steps = new ArrayList<>();
        JsonNode legs = trip.path("legs");
        for (int legIndex = 0; legIndex < legs.size(); legIndex++) {
            JsonNode leg = legs.get(legIndex);
            List<List<Double>> part = decodePolyline6(leg.path("shape").asText());
            line.addAll(line.isEmpty() ? part : part.subList(Math.min(1, part.size()), part.size()));
            steps.addAll(valhallaSteps(leg.path("maneuvers"), part, legIndex == 0, legIndex == legs.size() - 1));
        }

        JsonNode summary = trip.path("summary");
        return new Route(summary.path("length").asDouble(), summary.path("time").asDouble() / 60.0, line,
                summary.path("has_highway").asBoolean(), summary.path("has_toll").asBoolean(), steps);
    }

    /** Manoevertypen siehe https://valhalla.github.io/valhalla/api/turn-by-turn/api-reference/ */
    private static List<Step> valhallaSteps(JsonNode maneuvers, List<List<Double>> shape, boolean firstLeg, boolean lastLeg) {
        List<Step> steps = new ArrayList<>();
        for (JsonNode maneuver : maneuvers) {
            int type = maneuver.path("type").asInt();
            int shapeIndex = maneuver.path("begin_shape_index").asInt();
            if (shapeIndex < 0 || shapeIndex >= shape.size()) continue;
            // 0 = keiner, 1-3 = Start (nur auf der ersten Teilstrecke), 27 = Kreisverkehr verlassen (steckt in 26)
            if (type == 0 || type == 27 || (type >= 1 && type <= 3 && !firstLeg)) continue;

            boolean destination = type >= 4 && type <= 6;
            String sign = switch (type) {
                case 1, 2, 3 -> "depart";
                case 4, 5, 6 -> lastLeg ? "arrive" : "waypoint";
                case 9, 18, 20, 23, 37 -> "slight-right";
                case 10 -> "right";
                case 11 -> "sharp-right";
                case 12, 13 -> "uturn";
                case 14 -> "sharp-left";
                case 15 -> "left";
                case 16, 19, 21, 24, 38 -> "slight-left";
                case 26 -> "roundabout";
                default -> "straight";
            };

            List<String> names = new ArrayList<>();
            for (JsonNode name : maneuver.path("street_names")) names.add(name.asText());
            String road = String.join(" / ", names);
            String instruction = destination && !lastLeg ? "Zwischenstopp erreicht" : maneuver.path("instruction").asText("");
            Integer exit = maneuver.hasNonNull("roundabout_exit_count") ? maneuver.get("roundabout_exit_count").asInt() : null;

            // Wegweiser: Ausfahrtsnummer, Strassennummern (A 9) und Ziele (München)
            JsonNode signNode = maneuver.path("sign");
            String exitNumber = blankToNull(signTexts(signNode.path("exit_number_elements"), " "));
            String branch = signTexts(signNode.path("exit_branch_elements"), " / ");
            String places = signTexts(signNode.path("exit_toward_elements"), ", ");
            if (places.isEmpty()) places = signTexts(signNode.path("exit_name_elements"), ", ");
            String toward = blankToNull(branch.isEmpty() || places.isEmpty() ? branch + places : branch + " · " + places);

            List<Double> point = shape.get(shapeIndex);
            steps.add(new Step(point.get(1), point.get(0), sign, instruction, road, exit, exitNumber, toward, null));
        }
        return steps;
    }

    /** Valhalla-Schildelemente [{ "text": ... }] verbinden (hoechstens 3, mehr passt auf kein Schild) */
    private static String signTexts(JsonNode elements, String separator) {
        List<String> texts = new ArrayList<>();
        for (JsonNode element : elements) {
            String text = element.path("text").asText("").trim();
            if (!text.isEmpty() && !texts.contains(text) && texts.size() < 3) texts.add(text);
        }
        return String.join(separator, texts);
    }

    // Ohne Timeouts wartet HttpURLConnection bei einem haengenden Server unbegrenzt
    private static SimpleClientHttpRequestFactory timeouts(SimpleClientHttpRequestFactory factory) {
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(25000);
        return factory;
    }

    private JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalStateException("Leere Antwort vom Routing-Dienst.");
        }
        try {
            return mapper.readTree(body);
        } catch (Exception e) {
            throw new IllegalStateException("Antwort des Routing-Dienstes nicht lesbar: " + e.getMessage(), e);
        }
    }

    /** Google-Polyline mit 6 Nachkommastellen (Valhalla) -> [lng, lat]. */
    static List<List<Double>> decodePolyline6(String encoded) {
        List<List<Double>> points = new ArrayList<>();
        int index = 0;
        long lat = 0;
        long lng = 0;

        while (index < encoded.length()) {
            long[] value = new long[2];
            for (int i = 0; i < 2; i++) {
                int shift = 0;
                long result = 0;
                int b;
                do {
                    b = encoded.charAt(index++) - 63;
                    result |= (long) (b & 0x1f) << shift;
                    shift += 5;
                } while (b >= 0x20);
                value[i] = (result & 1) != 0 ? ~(result >> 1) : (result >> 1);
            }
            lat += value[0];
            lng += value[1];
            points.add(List.of(lng / 1e6, lat / 1e6));
        }
        return points;
    }
}
