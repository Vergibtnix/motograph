# Motograph

Motograph ist eine lokale Webanwendung zur Verwaltung von Motorrad-Touren.

## Projektidee und Zweck

Motograph loest ein einfaches Problem: Tourdaten liegen oft verteilt in Notizen, GPX-Dateien und Messenger-Chats.
Die Anwendung bringt diese Daten an einem Ort zusammen.

### Vision

Eine nachvollziehbare Tour-Historie aufbauen, die spaeter auch fuer Teamfahrten und mobile Clients genutzt werden kann.

### Zielgruppe

- Einzelne Motorradfahrer
- Kleine Fahrgruppen
- Entwickler, die API + Frontend lokal erweitern wollen

### Kernfunktionen

- Benutzer anlegen und loeschen
- Routen erfassen (Name, Distanz, Hoehenmeter)
- GPX-Datei hochladen
- Track per ID abrufen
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

