# Richtet HTTPS im Heimnetz ein: Caddy vor App und Keycloak, damit GPS, Service Worker und
# "App installieren" auch auf dem Handy funktionieren (Browser erlauben das nur mit HTTPS oder auf localhost).
#
# Beispiele:
#   .\scripts\https-setup.ps1                     # IP automatisch, App laeuft im Docker
#   .\scripts\https-setup.ps1 -Ide                # App laeuft in der IDE auf Port 8083
#   .\scripts\https-setup.ps1 -HostIp 192.168.1.50
#
# Danach:  https://<PC-IP>:8443  (am PC und am Handy, gleiches WLAN)
#          Root-Zertifikat fuers Handy: http://<PC-IP>:8088/motograph-ca.crt  bzw. certs\motograph-root-ca.crt

param(
    [string]$HostIp = "",
    [switch]$Ide,
    [string]$AdminUser = "admin",
    [string]$AdminPassword = "admin"
)

$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

function Fail([string]$message) {
    Write-Host "FEHLER: $message" -ForegroundColor Red
    exit 1
}

# ---------- 1. IP im Heimnetz ----------
if (-not $HostIp) {
    # Adapter mit Standard-Gateway = der, ueber den das WLAN/LAN laeuft (nicht Docker/WSL/VPN-Adapter ohne Gateway)
    $config = Get-NetIPConfiguration |
        Where-Object { $_.IPv4DefaultGateway -ne $null -and $_.NetAdapter.Status -eq "Up" } |
        Select-Object -First 1
    if (-not $config) { Fail "Keine Netzwerkverbindung mit Gateway gefunden. Bitte -HostIp angeben." }
    $HostIp = @($config.IPv4Address)[0].IPAddress
}
if ($HostIp -notmatch '^\d{1,3}(\.\d{1,3}){3}$') { Fail "'$HostIp' ist keine IPv4-Adresse." }

$publicUrl = "https://${HostIp}:8443"
$upstream = if ($Ide) { "host.docker.internal:8083" } else { "motograph-backend:8082" }
Write-Host "1/5 PC-Adresse im Heimnetz: $HostIp  ->  $publicUrl"

# ---------- 2. .env schreiben (andere Eintraege bleiben erhalten) ----------
$envFile = Join-Path $root ".env"
$values = [ordered]@{
    MOTOGRAPH_HOST = $HostIp
    KEYCLOAK_PUBLIC_URL = $publicUrl
    MOTOGRAPH_UPSTREAM = $upstream
}
$lines = @()
if (Test-Path $envFile) {
    $lines = Get-Content $envFile | Where-Object { $_ -notmatch '^\s*(MOTOGRAPH_HOST|KEYCLOAK_PUBLIC_URL|MOTOGRAPH_UPSTREAM)\s*=' }
}
foreach ($key in $values.Keys) { $lines += "$key=$($values[$key])" }
[System.IO.File]::WriteAllText($envFile, (($lines -join "`n") + "`n"), (New-Object System.Text.UTF8Encoding $false))
Write-Host "2/5 .env geschrieben"

# ---------- 3. Container starten ----------
Write-Host "3/5 Starte Container (Keycloak/App werden mit der neuen Adresse neu erstellt) ..."
if ($Ide) {
    docker compose up -d motograph-db motograph-keycloak-db motograph-keycloak motograph-caddy
} else {
    docker compose up -d --build
}
if ($LASTEXITCODE -ne 0) { Fail "docker compose ist fehlgeschlagen. Laeuft Docker Desktop?" }

# ---------- 4. Keycloak: neue Adresse als erlaubte Weiterleitung eintragen ----------
# Der Realm-Import greift nur beim allerersten Start, bestehende Installationen muessen aktualisiert werden.
Write-Host "4/5 Warte auf Keycloak und trage $publicUrl im Client motograph-app ein ..."
$kcadm = "/opt/keycloak/bin/kcadm.sh"
$ready = $false
for ($i = 0; $i -lt 90; $i++) {
    docker exec motograph-keycloak $kcadm config credentials --config /tmp/motograph-kcadm.config `
        --server http://localhost:8080 --realm master --user $AdminUser --password $AdminPassword 2>&1 | Out-Null
    if ($LASTEXITCODE -eq 0) { $ready = $true; break }
    Start-Sleep -Seconds 2
}
if (-not $ready) { Fail "Keycloak antwortet nicht (oder Admin-Zugang stimmt nicht: -AdminUser/-AdminPassword)." }

$redirects = @("http://localhost:8080/*", "http://localhost:8083/*", "http://localhost:8090/*",
    "https://localhost:8443/*", "$publicUrl/*")
$redirectJson = ($redirects | ForEach-Object { '"' + $_ + '"' }) -join ","
$logoutUris = $redirects -join "##"

# Als Datei in den Container kopieren: PowerShell 5.1 verschluckt Anfuehrungszeichen in Argumenten fuer docker exec
$kcScript = @'
#!/bin/bash
set -e
KC=/opt/keycloak/bin/kcadm.sh
CFG=/tmp/motograph-kcadm.config
ID=$($KC get clients --config $CFG -r motograph -q clientId=motograph-app --fields id --format csv --noquotes)
if [ -z "$ID" ]; then echo "Client motograph-app im Realm motograph nicht gefunden" >&2; exit 1; fi
$KC update clients/$ID --config $CFG -r motograph \
  -s 'redirectUris=[__REDIRECTS__]' \
  -s 'attributes."post.logout.redirect.uris"=__LOGOUT__'
echo "Client motograph-app aktualisiert"
'@
$kcScript = $kcScript.Replace("__REDIRECTS__", $redirectJson).Replace("__LOGOUT__", $logoutUris).Replace("`r`n", "`n")
$tmp = Join-Path $env:TEMP "motograph-kc.sh"
[System.IO.File]::WriteAllText($tmp, $kcScript, (New-Object System.Text.UTF8Encoding $false))
docker cp $tmp motograph-keycloak:/tmp/motograph-kc.sh | Out-Null
docker exec motograph-keycloak bash /tmp/motograph-kc.sh
if ($LASTEXITCODE -ne 0) { Fail "Keycloak-Client konnte nicht aktualisiert werden." }
Remove-Item $tmp -ErrorAction SilentlyContinue

# ---------- 5. Root-Zertifikat holen ----------
Write-Host "5/5 Hole das Root-Zertifikat von Caddy ..."
$certDir = Join-Path $root "certs"
New-Item -ItemType Directory -Force $certDir | Out-Null
$cert = Join-Path $certDir "motograph-root-ca.crt"
$found = $false
for ($i = 0; $i -lt 30; $i++) {
    docker exec motograph-caddy test -f /data/caddy/pki/authorities/local/root.crt 2>&1 | Out-Null
    if ($LASTEXITCODE -eq 0) { $found = $true; break }
    Start-Sleep -Seconds 1
}
if ($found) {
    docker cp motograph-caddy:/data/caddy/pki/authorities/local/root.crt $cert | Out-Null
} else {
    Write-Host "   Zertifikat noch nicht da - spaeter ueber http://${HostIp}:8088/motograph-ca.crt laden." -ForegroundColor Yellow
}

Write-Host ""
Write-Host "Fertig." -ForegroundColor Green
Write-Host "  App:            $publicUrl"
Write-Host "  Zertifikat:     http://${HostIp}:8088/motograph-ca.crt" $(if ($found) { "(auch: certs\motograph-root-ca.crt)" })
Write-Host ""
Write-Host "Handy (gleiches WLAN):"
Write-Host "  1. http://${HostIp}:8088/motograph-ca.crt oeffnen und als CA-Zertifikat installieren"
Write-Host "     Android: Einstellungen > Sicherheit > Verschluesselung > Zertifikat installieren > CA-Zertifikat"
Write-Host "     iPhone:  Profil installieren, dann Einstellungen > Allgemein > Info > Zertifikatsvertrauen einschalten"
Write-Host "  2. $publicUrl oeffnen, anmelden, im Browsermenue 'App installieren' bzw. 'Zum Home-Bildschirm'"
Write-Host ""
Write-Host "PC: Zertifikat per Doppelklick in 'Vertrauenswuerdige Stammzertifizierungsstellen' importieren,"
Write-Host "    oder weiter http://localhost:8080 bzw. :8083 nutzen (localhost braucht kein HTTPS)."
if ($Ide) {
    Write-Host ""
    Write-Host "IDE-Start: Umgebungsvariable KEYCLOAK_URL=$publicUrl setzen und App auf Port 8083 starten." -ForegroundColor Yellow
}
Write-Host ""
Write-Host "Windows-Firewall: Beim ersten Mal ggf. eingehende Verbindungen fuer Docker auf 8443/8088 erlauben."
