# Baut Motograph am PC und spielt es auf dem Raspberry Pi ein.
#
#   .\scripts\deploy-pi.ps1              # mit Tests
#   .\scripts\deploy-pi.ps1 -SkipTests   # schneller, ohne Tests
#   .\scripts\deploy-pi.ps1 -Pi lucas@foodmanager.taile2220b.ts.net   # von unterwegs ueber Tailscale
#
# Schritte: JAR bauen -> als ~/motograph/motograph.jar auf den Pi kopieren -> dort nur den Backend-Container neu bauen.
# Datenbank, Keycloak und Caddy laufen weiter.

param(
    [string]$Pi = "lucas@192.168.0.134",
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

function Fail([string]$message) {
    Write-Host "FEHLER: $message" -ForegroundColor Red
    exit 1
}

if (-not $SkipTests) {
    # MotographApplicationTests startet die ganze App und braucht dafuer die lokale DB (localhost:15432)
    Write-Host "0/3 Starte lokale Test-Datenbank (Docker Desktop muss laufen) ..." -ForegroundColor Cyan
    docker compose up -d motograph-db
    if ($LASTEXITCODE -ne 0) { Fail "Lokale DB startet nicht. Docker Desktop starten oder mit -SkipTests bauen." }
}

Write-Host "1/3 Baue JAR ..." -ForegroundColor Cyan
$mvnArgs = @("clean", "package")
if ($SkipTests) { $mvnArgs += "-DskipTests" }
& .\mvnw.cmd @mvnArgs
if ($LASTEXITCODE -ne 0) { Fail "Maven-Build fehlgeschlagen (Tests? Dann -SkipTests zum schnellen Testen)." }

$jar = Get-ChildItem target\*.jar | Where-Object { $_.Name -notlike "*-plain.jar" } | Select-Object -First 1
if (-not $jar) { Fail "Keine JAR in target\ gefunden." }

Write-Host "2/3 Kopiere $($jar.Name) -> ${Pi}:motograph/motograph.jar ..." -ForegroundColor Cyan
scp $jar.FullName "${Pi}:motograph/motograph.jar"
if ($LASTEXITCODE -ne 0) { Fail "scp fehlgeschlagen (Pi erreichbar? Passwort/SSH-Key?)." }

Write-Host "3/3 Starte Backend auf dem Pi neu ..." -ForegroundColor Cyan
ssh $Pi "cd ~/motograph && ls -l motograph.jar && docker compose up -d --build motograph-backend"
if ($LASTEXITCODE -ne 0) { Fail "docker compose auf dem Pi fehlgeschlagen." }

Write-Host ""
Write-Host "Fertig. Logs ansehen:  ssh $Pi `"cd ~/motograph && docker compose logs -f motograph-backend`"" -ForegroundColor Green
