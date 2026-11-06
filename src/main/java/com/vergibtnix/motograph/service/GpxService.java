package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.util.GeoUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * GPX lesen (Kurviger, Calimoto, Garmin, TomTom ...) und schreiben (Track + Wegpunkte, GPX 1.1).
 * Gelesen wird ohne Bibliothek per DOM, namespace-unabhaengig, damit GPX 1.0 und 1.1 gleichermassen gehen.
 */
@Service
public class GpxService {

    /** Grosse Garmin-Aufzeichnungen haben ~1 MB pro Stunde; mehr braucht keine Tour */
    public static final int MAX_BYTES = 15 * 1024 * 1024;
    /** Bis zu so vielen Routenpunkten (rtept/wpt) werden sie als Stopps uebernommen */
    static final int MAX_STOPS = 25;
    /** Ohne benannte Punkte: so viele Zwischenstopps entlang des Tracks, damit Neuberechnen die Form behaelt */
    static final int SAMPLED_VIAS = 8;
    /** Douglas-Peucker-Toleranz: 5 m reichen fuer Karte und Navigation */
    static final double SIMPLIFY_KM = 0.005;
    private static final int MAX_PROFILE_POINTS = 200;
    private static final double ELEVATION_NOISE_M = 4;

    /**
     * Ergebnis eines Imports, gleiche Felder wie eine gespeicherte Route (JSON-Strings), damit das Frontend
     * es wie eine geladene Route behandeln kann. geometryJson = null: nur Routenpunkte, Strecke muss berechnet werden.
     */
    public record GpxDraft(String name, double distanceKm, Double durationMin, double elevationGain, Double curviness,
                           String waypointsJson, String geometryJson, String elevationProfileJson,
                           int trackPoints, boolean elevationFromFile) {}

    /** lat, lng, ele (NaN = unbekannt) */
    record Point(double lat, double lng, double ele, String name) {}

    private final ElevationService elevationService;
    private final ObjectMapper mapper = new ObjectMapper();

    public GpxService(ElevationService elevationService) {
        this.elevationService = elevationService;
    }

    // ---------- Import ----------

    public GpxDraft importGpx(byte[] bytes, String fallbackName) {
        if (bytes == null || bytes.length == 0) {
            throw badRequest("Die Datei ist leer.");
        }
        if (bytes.length > MAX_BYTES) {
            throw badRequest("Die Datei ist zu gross (max. 15 MB).");
        }

        Document doc = parse(bytes);
        List<Point> track = new ArrayList<>();
        for (Element trkpt : elements(doc, "trkpt")) addPoint(track, trkpt);
        List<Point> routePoints = new ArrayList<>();
        for (Element rtept : elements(doc, "rtept")) addPoint(routePoints, rtept);
        List<Point> wayPoints = new ArrayList<>();
        for (Element wpt : elements(doc, "wpt")) addPoint(wayPoints, wpt);

        // Manche Planer (z.B. Kurviger "Route") schreiben die ganze Strecke als dichte rtept-Liste
        List<Point> line = !track.isEmpty() ? track
                : routePoints.size() > MAX_STOPS ? routePoints : List.of();
        if (line.size() < 2 && routePoints.size() < 2 && wayPoints.size() < 2) {
            throw badRequest("In der Datei wurde keine Strecke gefunden (weder Track noch Route mit mindestens 2 Punkten).");
        }

        String name = firstNonBlank(
                text(doc, "metadata", "name"), text(doc, "trk", "name"), text(doc, "rte", "name"),
                stripExtension(fallbackName), "Importierte Tour");

        if (line.size() < 2) {
            // Nur Routenpunkte: Motograph berechnet die Strecke selbst
            List<Point> stops = routePoints.size() >= 2 ? routePoints : wayPoints;
            return new GpxDraft(name, straightKm(stops), null, 0, null,
                    toJson(waypoints(stops.subList(0, Math.min(stops.size(), MAX_STOPS)))), null, null, 0, false);
        }

        List<Point> simplified = simplify(line, SIMPLIFY_KM);
        List<List<Double>> geometry = simplified.stream().map(p -> List.of(round(p.lng(), 6), round(p.lat(), 6))).toList();
        double[] km = GeoUtils.cumulativeKm(geometry);
        double distanceKm = km[km.length - 1];
        double curviness = GeoUtils.curviness(geometry);

        List<Point> stops = chooseStops(simplified, km, routePoints, wayPoints);

        // Hoehen aus der Datei, wenn (fast) alle Punkte eine haben, sonst wie beim Planen von Open-Meteo
        long withEle = simplified.stream().filter(p -> !Double.isNaN(p.ele())).count();
        double gain = 0;
        List<List<Double>> profile = List.of();
        boolean fromFile = withEle >= simplified.size() * 0.9;
        if (fromFile) {
            double[] heights = simplified.stream().mapToDouble(Point::ele).map(e -> Double.isNaN(e) ? 0 : e).toArray();
            fillGaps(heights, simplified);
            gain = Math.round(gainAndLoss(heights)[0]);
            profile = profile(km, heights);
        } else {
            ElevationService.ElevationResult elevation = elevationService.profile(geometry);
            if (elevation != null) {
                gain = elevation.gain();
                profile = elevation.profile();
            }
        }

        return new GpxDraft(name, round(distanceKm, 2), estimateMinutes(distanceKm, curviness), gain,
                round(curviness, 1), toJson(waypoints(stops)), toJson(geometry), toJson(profile),
                line.size(), fromFile);
    }

    /**
     * Stopps fuer den Planer: benannte Routen- bzw. Wegpunkte, wenn es wenige sind und sie zur Strecke passen,
     * sonst Start, gleichmaessig verteilte Zwischenpunkte und Ziel.
     */
    static List<Point> chooseStops(List<Point> line, double[] km, List<Point> routePoints, List<Point> wayPoints) {
        Point first = line.get(0);
        Point last = line.get(line.size() - 1);
        for (List<Point> candidates : List.of(routePoints, wayPoints)) {
            // Nur, wenn sie wirklich Start und Ziel der Strecke sind (Wegpunkte koennen auch lose POIs sein)
            if (candidates.size() >= 2 && candidates.size() <= MAX_STOPS
                    && near(candidates.get(0), first) && near(candidates.get(candidates.size() - 1), last)) {
                return candidates;
            }
        }

        List<Point> stops = new ArrayList<>();
        stops.add(named(first, "Start"));
        double total = km[km.length - 1];
        int vias = total < 20 ? 0 : SAMPLED_VIAS;
        int index = 0;
        for (int v = 1; v <= vias; v++) {
            double target = total * v / (vias + 1);
            while (index < km.length - 1 && km[index] < target) index++;
            stops.add(named(line.get(index), null));
        }
        boolean roundTrip = GeoUtils.distanceKm(first.lat(), first.lng(), last.lat(), last.lng()) < 0.2;
        stops.add(named(last, roundTrip ? "Start (Rundtour)" : "Ziel"));
        return stops;
    }

    private static boolean near(Point a, Point b) {
        return GeoUtils.distanceKm(a.lat(), a.lng(), b.lat(), b.lng()) < 2;
    }

    private static Point named(Point p, String fallback) {
        return p.name() != null ? p : new Point(p.lat(), p.lng(), p.ele(), fallback);
    }

    // ---------- Export ----------

    /** GPX 1.1 mit Wegpunkten (Start, Zwischenstopps, Ziel) und der Strecke als Track. */
    public String export(Route route) {
        List<Map<String, Object>> waypoints = readList(route.getWaypointsJson(), new TypeReference<>() {});
        List<List<Double>> geometry = readList(route.getGeometryJson(), new TypeReference<>() {});
        List<List<Double>> profile = readList(route.getElevationProfileJson(), new TypeReference<>() {});
        String name = route.getName() == null || route.getName().isBlank() ? "Motograph-Tour" : route.getName();

        StringBuilder gpx = new StringBuilder(64 + geometry.size() * 70);
        gpx.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<gpx version=\"1.1\" creator=\"Motograph\" xmlns=\"http://www.topografix.com/GPX/1/1\" ")
                .append("xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" ")
                .append("xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd\">\n")
                .append("  <metadata>\n    <name>").append(xml(name)).append("</name>\n")
                .append("    <time>").append(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)).append("</time>\n")
                .append("  </metadata>\n");

        for (Map<String, Object> w : waypoints) {
            if (!(w.get("lat") instanceof Number lat) || !(w.get("lng") instanceof Number lng)) continue;
            gpx.append("  <wpt lat=\"").append(coord(lat.doubleValue())).append("\" lon=\"").append(coord(lng.doubleValue())).append("\">");
            Object label = w.get("label");
            if (label != null && !label.toString().isBlank()) {
                gpx.append("<name>").append(xml(shortLabel(label.toString()))).append("</name>");
            }
            gpx.append("</wpt>\n");
        }

        if (geometry.size() >= 2) {
            double[] km = GeoUtils.cumulativeKm(geometry);
            gpx.append("  <trk>\n    <name>").append(xml(name)).append("</name>\n    <trkseg>\n");
            int p = 0;
            for (int i = 0; i < geometry.size(); i++) {
                List<Double> point = geometry.get(i);
                gpx.append("      <trkpt lat=\"").append(coord(point.get(1))).append("\" lon=\"").append(coord(point.get(0))).append("\">");
                if (profile.size() >= 2) {
                    while (p < profile.size() - 2 && profile.get(p + 1).get(0) < km[i]) p++;
                    gpx.append("<ele>").append(Math.round(interpolate(profile.get(p), profile.get(p + 1), km[i]))).append("</ele>");
                }
                gpx.append("</trkpt>\n");
            }
            gpx.append("    </trkseg>\n  </trk>\n");
        }
        return gpx.append("</gpx>\n").toString();
    }

    /** Dateiname ohne Sonderzeichen, die Browser oder Navis stoeren */
    public static String fileName(Route route) {
        String base = route.getName() == null ? "" : route.getName()
                .replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("Ä", "Ae")
                .replace("Ö", "Oe").replace("Ü", "Ue").replace("ß", "ss")
                .replaceAll("[^A-Za-z0-9 _-]+", " ").trim().replaceAll("\\s+", "_");
        if (base.isEmpty()) base = "motograph-tour";
        return (base.length() > 60 ? base.substring(0, 60) : base) + ".gpx";
    }

    // ---------- Hilfen ----------

    private static Document parse(byte[] bytes) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            // Keine DTDs/externen Entitaeten (XXE)
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            Document doc = builder.parse(new ByteArrayInputStream(bytes));
            if (!"gpx".equals(doc.getDocumentElement().getLocalName())) {
                throw badRequest("Das ist keine GPX-Datei.");
            }
            return doc;
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw badRequest("Die GPX-Datei konnte nicht gelesen werden.");
        }
    }

    private static List<Element> elements(Document doc, String localName) {
        NodeList nodes = doc.getElementsByTagNameNS("*", localName);
        List<Element> result = new ArrayList<>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); i++) result.add((Element) nodes.item(i));
        return result;
    }

    private static void addPoint(List<Point> target, Element element) {
        try {
            double lat = Double.parseDouble(element.getAttribute("lat"));
            double lng = Double.parseDouble(element.getAttribute("lon"));
            if (!Double.isFinite(lat) || !Double.isFinite(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180) return;
            String ele = childText(element, "ele");
            double height = Double.NaN;
            if (ele != null) {
                try {
                    height = Double.parseDouble(ele);
                } catch (NumberFormatException ignored) {
                    // ohne Hoehe weiter
                }
            }
            target.add(new Point(lat, lng, height, childText(element, "name")));
        } catch (NumberFormatException ignored) {
            // kaputter Punkt: ueberspringen
        }
    }

    private static String childText(Element element, String localName) {
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element e && localName.equals(e.getLocalName())) {
                String text = e.getTextContent();
                return text == null || text.isBlank() ? null : text.trim();
            }
        }
        return null;
    }

    /** Name des ersten Elements parent (z.B. trk) */
    private static String text(Document doc, String parent, String child) {
        List<Element> parents = elements(doc, parent);
        return parents.isEmpty() ? null : childText(parents.get(0), child);
    }

    /** Douglas-Peucker, iterativ (Tracks koennen 100.000 Punkte haben) */
    static List<Point> simplify(List<Point> points, double toleranceKm) {
        if (points.size() < 3) return points;
        boolean[] keep = new boolean[points.size()];
        keep[0] = keep[points.size() - 1] = true;
        java.util.ArrayDeque<int[]> stack = new java.util.ArrayDeque<>();
        stack.push(new int[]{0, points.size() - 1});
        while (!stack.isEmpty()) {
            int[] range = stack.pop();
            int from = range[0];
            int to = range[1];
            double maxDistance = 0;
            int index = -1;
            for (int i = from + 1; i < to; i++) {
                double d = crossTrackKm(points.get(i), points.get(from), points.get(to));
                if (d > maxDistance) {
                    maxDistance = d;
                    index = i;
                }
            }
            if (index >= 0 && maxDistance > toleranceKm) {
                keep[index] = true;
                stack.push(new int[]{from, index});
                stack.push(new int[]{index, to});
            }
        }
        List<Point> result = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) if (keep[i]) result.add(points.get(i));
        return result;
    }

    /** Abstand von p zur Strecke a-b, lokal eben gerechnet (fuer wenige Meter Toleranz genau genug) */
    private static double crossTrackKm(Point p, Point a, Point b) {
        double kx = 111.32 * Math.cos(Math.toRadians(a.lat()));
        double ky = 110.57;
        double ax = a.lng() * kx, ay = a.lat() * ky;
        double bx = b.lng() * kx - ax, by = b.lat() * ky - ay;
        double px = p.lng() * kx - ax, py = p.lat() * ky - ay;
        double length2 = bx * bx + by * by;
        double t = length2 == 0 ? 0 : Math.max(0, Math.min(1, (px * bx + py * by) / length2));
        double dx = px - t * bx, dy = py - t * by;
        return Math.sqrt(dx * dx + dy * dy);
    }

    /** Punkte ohne Hoehe bekommen die des naechsten Nachbarn mit Hoehe */
    private static void fillGaps(double[] heights, List<Point> points) {
        double last = Double.NaN;
        for (int i = 0; i < heights.length; i++) {
            if (!Double.isNaN(points.get(i).ele())) last = points.get(i).ele();
            else if (!Double.isNaN(last)) heights[i] = last;
        }
        double next = Double.NaN;
        for (int i = heights.length - 1; i >= 0; i--) {
            if (!Double.isNaN(points.get(i).ele())) next = points.get(i).ele();
            else if (Double.isNaN(last) && !Double.isNaN(next)) heights[i] = next;
        }
    }

    /** Hysterese wie ElevationUtils: kleine Schwankungen (GPS-Rauschen) zaehlen nicht */
    static double[] gainAndLoss(double[] heights) {
        double gain = 0, loss = 0;
        double reference = heights[0];
        for (double h : heights) {
            double diff = h - reference;
            if (diff >= ELEVATION_NOISE_M) {
                gain += diff;
                reference = h;
            } else if (diff <= -ELEVATION_NOISE_M) {
                loss -= diff;
                reference = h;
            }
        }
        return new double[]{gain, loss};
    }

    private static List<List<Double>> profile(double[] km, double[] heights) {
        int step = Math.max(1, (int) Math.ceil(km.length / (double) MAX_PROFILE_POINTS));
        List<List<Double>> profile = new ArrayList<>();
        for (int i = 0; i < km.length; i += step) profile.add(List.of(round(km[i], 2), (double) Math.round(heights[i])));
        if ((km.length - 1) % step != 0) profile.add(List.of(round(km[km.length - 1], 2), (double) Math.round(heights[km.length - 1])));
        return profile;
    }

    /**
     * Grobe Fahrzeit fuer Motorradtouren ohne Routing: je kurviger, desto langsamer.
     * Wird ersetzt, sobald man die Route im Planer neu berechnen laesst.
     */
    static double estimateMinutes(double km, double curviness) {
        double speed = curviness < 40 ? 75 : curviness < 80 ? 62 : curviness < 150 ? 52 : 42;
        return Math.round(km / speed * 60);
    }

    private static double straightKm(List<Point> points) {
        double sum = 0;
        for (int i = 1; i < points.size(); i++) {
            sum += GeoUtils.distanceKm(points.get(i - 1).lat(), points.get(i - 1).lng(), points.get(i).lat(), points.get(i).lng());
        }
        return round(sum, 1);
    }

    private static List<Map<String, Object>> waypoints(List<Point> points) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) {
            Point p = points.get(i);
            String label = p.name() != null ? p.name()
                    : i == 0 ? "Start" : i == points.size() - 1 ? "Ziel" : "Punkt " + i;
            result.add(Map.of("label", label, "lat", round(p.lat(), 6), "lng", round(p.lng(), 6)));
        }
        return result;
    }

    private static double interpolate(List<Double> a, List<Double> b, double km) {
        double span = b.get(0) - a.get(0);
        double t = span <= 0 ? 0 : Math.max(0, Math.min(1, (km - a.get(0)) / span));
        return a.get(1) + (b.get(1) - a.get(1)) * t;
    }

    private <T> List<T> readList(String json, TypeReference<List<T>> type) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<T> list = mapper.readValue(json, type);
            return list == null ? List.of() : list;
        } catch (Exception e) {
            return List.of();
        }
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String shortLabel(String label) {
        String[] parts = label.split(",");
        return parts.length > 2 ? (parts[0].trim() + ", " + parts[1].trim()) : label.trim();
    }

    private static String coord(double value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    private static String xml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String stripExtension(String fileName) {
        if (fileName == null || fileName.isBlank()) return null;
        String base = fileName.replaceAll("^.*[\\\\/]", "");
        int dot = base.lastIndexOf('.');
        return (dot > 0 ? base.substring(0, dot) : base).replace('_', ' ').trim();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value.trim();
        return null;
    }

    private static double round(double value, int decimals) {
        double factor = Math.pow(10, decimals);
        return Math.round(value * factor) / factor;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
