# Motograph

Motograph ist eine lokale Webanwendung zur Verwaltung von Motorrad-Touren.

## Projektidee und Zweck

Motograph loest ein einfaches Problem: Tourdaten liegen oft verteilt in Notizen, Apps und Messenger-Chats.
Die Anwendung bringt diese Daten an einem Ort zusammen.

### Vision

Eine nachvollziehbare Tour-Historie aufbauen, die spaeter auch fuer Teamfahrten und mobile Clients genutzt werden kann.

### Zielgruppe

- Einzelne Motorradfahrer
- Kleine Fahrgruppen
- Entwickler, die API + Frontend lokal erweitern wollen

### Kernfunktionen

- Benutzer anlegen und loeschen
- Touren auf der Karte planen (Start, Ziel, Zwischenstopps) und speichern
- Strecke ohne Autobahn und/oder ohne Maut berechnen (dafuer wird statt OSRM der freie Valhalla-Server
  der FOSSGIS genutzt, Motorrad-Profil; eigener Server ueber `VALHALLA_URL`)
- "Unterwegs"-Anzeige: Live-Standort, alle Halte mit km/Fahrzeit und naechster Halt
- Navigation ("Navigation starten"): Fahreransicht mit Abbiegehinweisen, Sprachansagen, Karte in Fahrtrichtung,
  Ankunftszeit und automatischer Neuberechnung, wenn man von der Route abkommt.
  Zum Testen am PC `map.html?sim` aufrufen, dann wird die Route automatisch abgefahren.
  Auf dem Handy braucht der Standort HTTPS (oder `localhost`): siehe [HTTPS im Heimnetz](#https-im-heimnetz-handy).
- Tankstellen und Raststaetten/Rastplaetze entlang der Route bzw. im Kartenausschnitt (OpenStreetMap):
  Marke, Kraftstoffe, Ausstattung (WC, Luft, Shop, Automat), Oeffnungszeiten mit "jetzt offen"
  (`OpeningHours`), Liste nach Streckenkilometer, Klick fuegt sie als Zwischenstopp an der richtigen Stelle ein;
  in der Navigation die naechste offene Tankstelle und Raststaette voraus
- "Kurvig"-Modus: meidet Autobahnen und nimmt (bei Start + Ziel ohne Zwischenstopps) die kurvigste von bis zu
  drei Valhalla-Alternativen. Jede Route bekommt einen Kurvigkeits-Wert (Grad Richtungswechsel pro km, siehe
  `GeoUtils.curviness`): < 40 kaum Kurven, < 80 leicht kurvig, < 150 kurvig, darueber sehr kurvig
- Rundtour-Generator: nach Fahrzeit oder km, in eine Himmelsrichtung oder zufaellig. Mit "Kurvig" werden drei
  Runden probiert und die kurvigste mit passender Laenge genommen
- Wetter unterwegs: Abfahrtszeit waehlen, dann zeigt die Karte Temperatur, Regenrisiko und Boeen an jedem Halt
  und etwa alle 30 Fahrminuten zur jeweiligen Ankunftszeit (Open-Meteo, ohne API-Key, bis 16 Tage voraus),
  inkl. Warnung bei Regen, Sturmboeen oder Glaettegefahr
- Routen teilen: Link + QR-Code (Routen-Seite, 🔗 auf der Kachel). Der Link (`/app/share.html?t=...`) funktioniert
  ohne Konto; angemeldete Fahrer koennen die Route mit "In Motograph uebernehmen" in ihre Routen speichern.
  "Freigabe beenden" macht den Link ungueltig
- Ausfahrten (`/app/rides.html`): Termin, Treffpunkt, optional eine Route; andere sagen zu/vielleicht/ab.
  Wetter am Treffpunkt zur Startzeit wird angezeigt
- Gruppen-Livekarte (`/app/live.html?ride=<id>`, ueber "Live-Karte" bei der Ausfahrt): alle Teilnehmer teilen
  ihren Standort per WebSocket (`/ws/live`) und sehen sich gegenseitig. Wer mehr als 2,5 km hinter der Spitze
  liegt (ohne Route: 3 km vom Gruppenmittelpunkt), gilt als abgehaengt und wird allen gemeldet; ausserdem
  "abseits der Route" (> 1 km) und "Signal weg" (90 s keine Position). Positionen bleiben nur im Speicher.
  Zum Testen am PC: `live.html?ride=<id>&sim` faehrt die Route ab; mit zweitem Konto in einem anderen Browser
  sieht man die Gruppe
  - Sammelpunkt: der Tourguide (wer die Ausfahrt angelegt hat) setzt mit "Wir warten hier" oder "Punkt waehlen"
    einen Pin; alle sehen ihn mit ihrer Ankunftszeit (entlang der Route, sonst Luftlinie x 1,3; im Stand mit
    50 km/h gerechnet). Ist jemand abgehaengt, schlaegt die Karte den naechsten sicheren Halt vor
    (Tankstelle, Raststaette, Rastplatz 1-25 km vor der Spitze, ohne Route im Umkreis von 8 km), den der
    Tourguide mit einem Tipp als Sammelpunkt uebernimmt
- Andere Fahrer auf der Karte (wie bei Waze): beim ersten Oeffnen der Karte fragt ein Pop-up, ob man sichtbar sein
  will und fuer wen ("Alle Fahrer" oder "Nur ausgewaehlte"). Die Entscheidung speichert der Server pro Konto
  (Tabelle `map_presence_settings`), aendern geht jederzeit ueber den 👁-Knopf oben auf der Karte. Der Standort
  selbst wird nur im Speicher gehalten, solange die Karte offen ist, und verfaellt nach 5 Minuten (beim Schliessen
  sofort). Gegenseitig: wer unsichtbar ist, sieht auch niemanden
- GPX: auf der Karte "📂 GPX laden" (Kurviger, Calimoto, Garmin, TomTom ...; Track oder Route, Hoehen aus der
  Datei oder dem Hoehenmodell) und "⬇ GPX" (Track + Wegpunkte, GPX 1.1, z.B. fuer TomTom MyDrive oder Garmin).
  Auf der Routen-Seite: "GPX importieren" speichert direkt, ⬇ auf jeder Kachel laedt die Route herunter.
  Geteilte Routen gibt es unter `/api/share/<token>/gpx` auch ohne Konto
- Routen-Galerie (`/app/gallery.html`, ohne Konto): im Teilen-Dialog "In der oeffentlichen Galerie zeigen"
  anhaken. Suche nach Text, Region (Ort + Umkreis oder eigener Standort), Laenge und Kurvigkeit, sortiert nach
  Bewertung (wenige Bewertungen werden Richtung 3 Sterne gezogen), Neuheit, Kurven, Laenge oder Naehe.
  Angemeldete Fahrer koennen dort bewerten. "Freigabe beenden" nimmt die Route auch aus der Galerie
- Ausfahrten-Chat: 💬 an jeder Ausfahrt; neue Nachrichten gehen per Push an alle, die (vielleicht) mitfahren
- Kalender: 📅 laedt die Ausfahrt als `.ics` (Google, Apple, Outlook) mit Erinnerung eine Stunde vorher;
  Dauer = Fahrzeit der Route + 30 % Pausen, ohne Route 4 h
- Push-Erinnerungen ("🔔 Erinnerungen aktivieren" auf der Ausfahrten-Seite): am Vortag und eine Stunde vor dem
  Start. Braucht HTTPS (bzw. localhost); auf dem iPhone nur in der installierten App (Zum Home-Bildschirm).
  Die VAPID-Schluessel erzeugt der Server beim ersten Start und legt sie in der Tabelle `app_settings` ab;
  Kontaktadresse fuer die Push-Dienste ueber `MOTOGRAPH_PUSH_SUBJECT` (z.B. `mailto:du@example.org`).
  Beim Abmelden wird das Push-Abo des Geraets entfernt
- Tour-Fahrplan: Route planen → Ausfahrt anlegen → Freunde einladen → gemeinsam fahren → Rueckblick.
  Der Stepper erscheint auf dem Dashboard ("Deine naechste Tour"), an eigenen Ausfahrten und nach dem Speichern
  einer Route; jeder Schritt verlinkt den naechsten (`rides.html?new=1&route=<id>&club=<id>` oeffnet das Formular vorbefuellt)
- Onboarding (Dashboard): Checkliste "Los geht's" (Motorrad, erste Tour, Ausfahrt, Freunde einladen, erste Fahrt),
  beim allerersten Besuch ein Willkommens-Fenster; Fortschritt ueber `GET /api/onboarding`, ausblenden mit `PUT /api/onboarding`
- Rueckblick (`/app/trip.html?id=<trip>` bzw. `?ride=<ausfahrt>`): Navigation (⏺, standardmaessig an) und Live-Karte
  ("Standort teilen") zeichnen die Fahrt auf (`recorder.js`, im Funkloch lokal gepuffert und spaeter nachgereicht).
  Strecke, Fahrzeit, Ø/Max, Hoehenmeter, Kurvigkeit, Fotos (im Browser verkleinert, EXIF/GPS entfernt) und
  "🌍 In der Galerie teilen" (Track wird als Route gespeichert und veroeffentlicht). Gruppen-Rueckblick zeigt alle
  Fahrten einer Ausfahrt farbig auf einer Karte. Fahrtenbuch im Profil
- Clubs (`/app/clubs.html`): feste Gruppen mit Einladungslink (`?join=<token>`), offene Clubs unter "Clubs entdecken",
  Rollen Gruender/Admin/Mitglied, Routensammlung, Club-Ausfahrten (nur fuer Mitglieder sichtbar, alle werden automatisch
  eingeladen), "Ganzen Club einladen" bei normalen Ausfahrten
- Hinweise auf der Karte: 🏞 Aussicht, 🏍 Bikertreff, ⚠ Rollsplitt (14 Tage), ⛔ Gefahr (7 Tage), 🚧 Baustelle (30 Tage),
  optional mit Foto. "Noch da" verlaengert, zwei "ist weg" beenden eine Warnung. In der Navigation: Ansage
  ca. 1 km vorher, ⚠-Knopf meldet Gefahren mit einem Tipp. Blitzer bewusst nicht (in Deutschland duerfen Fahrer
  Blitzer-Warner waehrend der Fahrt nicht benutzen, § 23 Abs. 1c StVO)
- Profil (`/app/profile.html`, fremde: `?user=<id>`): Beschreibung, Fahrstil, Heimatort (nur fuer dich, Wetter-Tipp),
  Statistik, Lieblingsrouten, Clubs, Motorraeder (Tank, Verbrauch, Standgeraeusch, km-Stand; Fahrten zaehlen automatisch dazu)
- Wartungsbuch je Motorrad: Oel, Kette, Reifen, Inspektion, Bremsfluessigkeit, Pickerl (§57a), Batterie ... nach km und/oder
  Monaten; "Erledigt" mit Datum/km/Kosten; Push-Erinnerung einmal bei "bald faellig" (30 Tage bzw. bis 500 km) und bei "faellig"
- Tankreichweite: Planer zeigt noetige Tankstopps mit konkreten Tankstellen (15 % Reserve), die Navigation zaehlt
  die Reichweite herunter (⛽, Tankstand antippen zum Einstellen) und warnt, wenn die letzte erreichbare Tankstelle naht
- Wetter-Tipp (Dashboard): Wetter an 9 Punkten rund um den Heimatort (± 60 km, 10/13/16 Uhr) -> "Am Samstag ist es
  im Sueden trocken" + 3 passende Runden aus eigenen, Lieblings- und Galerie-Routen (`GET /api/suggestions/weather`,
  30 min Cache wegen Open-Meteo-Limit)
- Saisonale Sperren (`src/main/resources/data/seasonal-closures.json`): Wintersperren grosser Paesse (Grossglockner,
  Timmelsjoch, Stilfser Joch, Furka ...) und Tiroler Laerm-Fahrverbote (> 95 dB Standgeraeusch, z.B. Hahntennjoch)
  am Abfahrtstag. `TourRoutingService` rechnet bei einem Treffer mit Valhalla-`exclude_polygons` neu (kleines
  Kaestchen um die Kreuzungsstelle, der FOSSGIS-Server erlaubt max. 10 km Umfang) und meldet umfahrene bzw. nicht
  umfahrbare Sperren. Termine sind Richtwerte, bitte jaehrlich pruefen
- Routen erfassen (Name, Distanz, Hoehenmeter)
- Routen als Favoriten merken
- Dashboard mit Kennzahlen

## Frontend

Das neue Frontend liegt unter `src/main/resources/static/app/` und ist im Browser unter `/app/index.html` erreichbar.

- `GET /` leitet auf `/app/index.html` um
- `GET /api` liefert eine API-Uebersicht
- `GET /api/users`, `GET /api/routes` liefern Daten

## Lokaler Start

1. Docker Desktop starten
2. Infrastruktur starten:

```powershell
docker compose up -d
```

3. App starten (IDE oder Maven):

```powershell
./mvnw.cmd spring-boot:run
```

4. Frontend oeffnen:

- `http://localhost:8090/app/index.html` (lokaler JVM-Start mit `server.port=8090`)

## Login & Registrierung (Keycloak)

`docker compose up -d` startet auch Keycloak (`http://localhost:8180`, Admin-Konsole: `admin` / `admin`).
Der Realm `motograph` samt Client `motograph-app` und Testbenutzer `demo` / `demo` wird beim ersten Start
aus `keycloak/motograph-realm.json` importiert.

- Alle Seiten und `/api/**` erfordern einen Login; nicht angemeldete Browser landen auf der Keycloak-Anmeldeseite
  (dort gibt es auch den Link "Registrieren")
- `/register` oeffnet direkt das Registrierungsformular
- `GET /api/me` liefert den angemeldeten Benutzer; beim ersten Login wird er automatisch in `users` angelegt
- Schreibende API-Aufrufe brauchen den Header `X-XSRF-TOKEN` (Wert aus dem Cookie `XSRF-TOKEN`)

Aenderungen an der Realm-Datei greifen nur bei einem frischen Keycloak
(`docker compose down` und Volume `motograph-keycloak-data` loeschen).

## HTTPS im Heimnetz (Handy)

GPS, Service Worker und "App installieren" gehen im Browser nur mit HTTPS oder auf `localhost`.
Ein Caddy-Container stellt deshalb alles unter `https://<PC-IP>:8443` bereit, Keycloak inklusive
(unter derselben Adresse, sonst wuerde der Login auf dem Handy auf "localhost" zeigen).

```powershell
.\scripts\https-setup.ps1          # App im Docker
.\scripts\https-setup.ps1 -Ide     # App aus der IDE (Port 8083); dort KEYCLOAK_URL=https://<PC-IP>:8443 setzen
```

Das Skript erkennt die IP, schreibt `.env` (`MOTOGRAPH_HOST`, `KEYCLOAK_PUBLIC_URL`, `MOTOGRAPH_UPSTREAM`),
startet die Container, traegt die neue Adresse als erlaubte Weiterleitung im Keycloak-Client ein und legt das
Root-Zertifikat unter `certs/motograph-root-ca.crt` ab.

Handy (gleiches WLAN):
1. `http://<PC-IP>:8088/motograph-ca.crt` oeffnen und als CA-Zertifikat installieren
   (Android: Einstellungen > Sicherheit > Verschluesselung > Zertifikat installieren > CA-Zertifikat;
   iPhone: Profil installieren, dann Einstellungen > Allgemein > Info > Zertifikatsvertrauen einschalten).
   Ohne vertrautes Zertifikat geht zwar die Seite nach einer Warnung auf, aber kein Service Worker.
2. `https://<PC-IP>:8443` oeffnen, anmelden, "App installieren" (Knopf oben oder Browsermenue)

Aendert sich die IP (anderes WLAN), das Skript einfach erneut ausfuehren. Ohne `.env` laeuft alles wie
bisher ueber `http://localhost`. Die Windows-Firewall muss eingehende Verbindungen auf 8443/8088 erlauben.

## Karte

- Grundkarte (`basemap.js`): Vektorkarte von [OpenFreeMap](https://openfreemap.org) (OSM-Daten, kostenlos, ohne
  API-Schluessel), im Browser mit MapLibre gezeichnet und per `maplibre-gl-leaflet` in Leaflet eingebunden.
  Stile „Straße“ (liberty) und „Nacht“ (dark), Beschriftungen auf Deutsch umgestellt (`name:de`).
  Ohne WebGL automatisch die alten OSM-Rasterkacheln; Auswahl wird im Browser gemerkt.
- Kleine Kartenvorschauen (Routenliste, Galerie) bleiben Raster: Browser erlauben nur ca. 16 WebGL-Karten pro Seite.
- Navigation: Ausfahrtsnummer + Wegweiser (Valhalla `maneuver.sign`, OSRM `exits`/`destinations`), Fahrspuren
  (nur OSRM, `intersections[].lanes`) und gelbe Ausfahrtsschilder entlang der Route.

## App installieren & offline (PWA)

- `manifest.webmanifest` + Icons (`scripts/generate-icons.mjs` erzeugt sie neu) machen Motograph installierbar,
  mit Schnellzugriffen auf Karte, Ausfahrten und Routen
- Service Worker `sw.js`:
  - Seiten: zuerst aus dem Netz, im Funkloch die zuletzt geladene Version
  - CSS/JS/Icons: sofort aus dem Cache, im Hintergrund aktualisiert
  - `/api/me`, Routen und Ausfahrten: zuletzt geladene Antwort offline verfuegbar (wird beim Abmelden geloescht)
  - Kartenkacheln (Raster und Vektor von OpenFreeMap): alle angesehenen Kacheln werden gespeichert (max. ca. 4000, aelteste fliegen raus).
    Tipp: Route vor der Fahrt im WLAN einmal entlang zoomen. Gezieltes Vorab-Laden ganzer Gebiete ist ueber
    `tile.openstreetmap.org` laut [Tile-Policy](https://operations.osmfoundation.org/policies/tiles/) nicht erlaubt;
    dafuer braeuchte es einen eigenen Kachel-Server oder einen Anbieter, der das erlaubt
- Offline geht: gespeicherte Routen ansehen, Karte, eigener Standort. Nicht offline: neue Routen berechnen,
  Wetter, POIs, Live-Karte

## Tests

```powershell
./mvnw.cmd test -Dtest='*Test,!MotographApplicationTests'   # ohne Datenbank
./mvnw.cmd test                                               # alles, braucht laufende Datenbank (docker compose up -d)
```

- `RoutingServiceTest`: gegen einen lokalen Fake-Valhalla/OSRM-Server (prueft auch, was gesendet wird:
  Autobahn/Maut meiden, Alternativen fuer "kurvig", Fehlermeldungen, Hoehenprofil)
- `RouteServiceTest`: Anlegen mit aktuellem Benutzer, Loeschen in der richtigen Reihenfolge
- `SecurityConfigTest`: wer was ohne Login darf (geteilte Routen, PWA-Dateien), 401 statt Redirect fuer die API,
  CSRF-Ablauf genau wie in `app.js`, Login/Registrierung/Logout ueber Keycloak
- `ForwardedHeadersTest`: hinter Caddy zeigen Login- und Logout-Weiterleitungen auf `https://<PC-IP>:8443`
- `GeoUtilsTest`, `LiveRideServiceTest`: Kurvigkeit, wer ist abgehaengt
- `SeasonalClosureServiceTest`: Sperrzeitraeume ueber den Jahreswechsel, Laerm-Fahrverbot nur fuer laute Motorraeder,
  Neuberechnung mit Ausschlussflaeche (auch mehrfach), nicht umfahrbare Sperren
- `MaintenanceDueTest`, `TrackMathTest`, `CommunityRulesTest`: Faelligkeit von Wartungen, Auswertung von GPS-Tracks
  (Pausen, Spruenge, Vereinfachung), Hinweise (Ablauf, Stimmen), Foto-Typpruefung, Club-Sichtbarkeit und -Rollen, Wetter-Tipp

## API-Beispiele

```powershell
Invoke-RestMethod -Method Post -Uri http://localhost:8090/api/users -ContentType "application/json" -Body '{"username":"Lucas","email":"lucas@example.com","password":"test123"}'
Invoke-RestMethod -Method Get -Uri http://localhost:8090/api/users
```

```powershell
Invoke-RestMethod -Method Post -Uri http://localhost:8090/api/routes -ContentType "application/json" -Body '{"name":"Eifel Runde","distanceKm":172.4,"elevationGain":2140,"user":{"id":1}}'
Invoke-RestMethod -Method Get -Uri http://localhost:8090/api/routes
```

## Hinweis zum Betriebsmodus

Wenn du stattdessen nur Docker Compose nutzt, liegt das Backend-Frontend unter `http://localhost:8080/app/index.html`.

