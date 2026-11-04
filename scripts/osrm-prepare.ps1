# Bereitet OpenStreetMap-Daten fuer den eigenen OSRM-Routing-Server vor.
#
# Beispiele:
#   .\scripts\osrm-prepare.ps1                         # Oesterreich (Standard)
#   .\scripts\osrm-prepare.ps1 -Region europe/germany/bayern
#   .\scripts\osrm-prepare.ps1 -Region europe/dach      # Deutschland, Oesterreich, Schweiz (gross!)
#
# Regionen: https://download.geofabrik.de  (Pfad ohne "-latest.osm.pbf")
# Danach:   docker compose --profile routing up -d motograph-osrm
#           und die App mit OSRM_URL=http://localhost:5000 starten.

param(
    [string]$Region = "europe/austria",
    [string]$Image = "ghcr.io/project-osrm/osrm-backend:v5.27.1"
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$data = Join-Path $root "osrm-data"
New-Item -ItemType Directory -Force $data | Out-Null

$pbf = Join-Path $data "region.osm.pbf"
$url = "https://download.geofabrik.de/$Region-latest.osm.pbf"

Write-Host "1/4 Lade $url ..."
Invoke-WebRequest -Uri $url -OutFile $pbf -UseBasicParsing

# Alte Ergebnisse entfernen, damit keine Dateien verschiedener Regionen gemischt werden
Get-ChildItem $data -Filter "region.osrm*" | Remove-Item -Force

Write-Host "2/4 osrm-extract (braucht je nach Region einige GB RAM und mehrere Minuten) ..."
docker run --rm -t -v "${data}:/data" $Image osrm-extract -p /opt/car.lua /data/region.osm.pbf
if ($LASTEXITCODE -ne 0) { throw "osrm-extract fehlgeschlagen" }

Write-Host "3/4 osrm-partition ..."
docker run --rm -t -v "${data}:/data" $Image osrm-partition /data/region.osrm
if ($LASTEXITCODE -ne 0) { throw "osrm-partition fehlgeschlagen" }

Write-Host "4/4 osrm-customize ..."
docker run --rm -t -v "${data}:/data" $Image osrm-customize /data/region.osrm
if ($LASTEXITCODE -ne 0) { throw "osrm-customize fehlgeschlagen" }

Write-Host ""
Write-Host "Fertig. Jetzt starten mit:"
Write-Host "  docker compose --profile routing up -d motograph-osrm"
Write-Host "  `$env:OSRM_URL = 'http://localhost:5000'   # dann die App starten"
