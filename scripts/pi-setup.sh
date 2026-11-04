#!/usr/bin/env bash
# Richtet Motograph auf dem Raspberry Pi ein (Docker + Tailscale muessen schon laufen).
#
#   bash scripts/pi-setup.sh            # Standard: https://<pi>.<tailnet>.ts.net:10000
#   PUBLIC_PORT=8444 bash scripts/pi-setup.sh
#   KEEP_DEMO=1 bash scripts/pi-setup.sh   # Demo-User (demo/demo) nicht loeschen
#
# Mehrfach ausfuehren ist ok: vorhandene Passwoerter in .env bleiben erhalten.
set -euo pipefail
cd "$(dirname "$0")/.."

PUBLIC_PORT="${PUBLIC_PORT:-10000}"
LOCAL_PORT="${LOCAL_PORT:-8090}"

fail() { echo "FEHLER: $*" >&2; exit 1; }
command -v docker >/dev/null || fail "docker nicht gefunden"
command -v tailscale >/dev/null || fail "tailscale nicht gefunden"
[ -f motograph.jar ] || fail "motograph.jar fehlt. Am PC zuerst .\\scripts\\deploy-pi.ps1 ausfuehren (oder JAR per scp hierher kopieren)."

# ---------- 1. Tailscale-Adresse ----------
PUBLIC_HOST="${PUBLIC_HOST:-$(tailscale status --json | python3 -c 'import json,sys; print(json.load(sys.stdin)["Self"]["DNSName"].rstrip("."))')}"
[ -n "$PUBLIC_HOST" ] || fail "Tailscale-DNS-Name nicht ermittelt (MagicDNS an?). PUBLIC_HOST=... setzen."
PUBLIC_URL="https://${PUBLIC_HOST}:${PUBLIC_PORT}"
echo "1/5 Adresse: $PUBLIC_URL"

# ---------- 2. .env ----------
touch .env
get() { grep -E "^$1=" .env | tail -n1 | cut -d= -f2- || true; }
set_kv() { grep -vE "^$1=" .env > .env.tmp || true; echo "$1=$2" >> .env.tmp; mv .env.tmp .env; }
gen() { openssl rand -hex 24; }

for key in MOTOGRAPH_DB_PASSWORD KEYCLOAK_DB_PASSWORD KEYCLOAK_ADMIN_PASSWORD KEYCLOAK_CLIENT_SECRET; do
    [ -n "$(get "$key")" ] || set_kv "$key" "$(gen)"
done
set_kv COMPOSE_FILE docker-compose.pi.yml
set_kv COMPOSE_PROJECT_NAME motograph
set_kv MOTOGRAPH_PUBLIC_HOST "$PUBLIC_HOST"
set_kv MOTOGRAPH_PUBLIC_PORT "$PUBLIC_PORT"
set_kv MOTOGRAPH_LOCAL_PORT "$LOCAL_PORT"
set_kv KEYCLOAK_PUBLIC_URL "$PUBLIC_URL"
chmod 600 .env
mkdir -p backups
echo "2/5 .env geschrieben (Passwoerter stehen dort)"

# ---------- 3. Container ----------
echo "3/5 Baue und starte Container (erster Build dauert auf dem Pi ein paar Minuten) ..."
docker compose up -d --build

# ---------- 4. Keycloak-Client auf neue Adresse + Secret umstellen ----------
echo "4/5 Warte auf Keycloak ..."
KC_ENV=(-e PUBLIC_URL="$PUBLIC_URL" -e ADMIN_PW="$(get KEYCLOAK_ADMIN_PASSWORD)"
        -e CLIENT_SECRET="$(get KEYCLOAK_CLIENT_SECRET)" -e KEEP_DEMO="${KEEP_DEMO:-0}")
ok=0
for _ in $(seq 1 90); do
    if docker exec "${KC_ENV[@]}" motograph-keycloak bash -c \
        '/opt/keycloak/bin/kcadm.sh config credentials --config /tmp/kcadm.config --server http://localhost:8080 --realm master --user admin --password "$ADMIN_PW"' >/dev/null 2>&1; then
        ok=1; break
    fi
    sleep 2
done
[ "$ok" = 1 ] || fail "Keycloak antwortet nicht oder Admin-Passwort passt nicht (Keycloak-DB schon vorher mit anderem Passwort angelegt?)"

docker exec -i "${KC_ENV[@]}" motograph-keycloak bash -s <<'EOF'
set -e
KC="/opt/keycloak/bin/kcadm.sh"
CFG="--config /tmp/kcadm.config"
ID=$($KC get clients $CFG -r motograph -q clientId=motograph-app --fields id --format csv --noquotes)
[ -n "$ID" ] || { echo "Client motograph-app nicht gefunden" >&2; exit 1; }
$KC update clients/$ID $CFG -r motograph \
  -s "redirectUris=[\"$PUBLIC_URL/*\"]" \
  -s "attributes.\"post.logout.redirect.uris\"=$PUBLIC_URL/*" \
  -s "secret=$CLIENT_SECRET"
echo "   Client motograph-app aktualisiert"
if [ "$KEEP_DEMO" != 1 ]; then
  while IFS=, read -r uid name; do
    if [ "$name" = demo ]; then $KC delete users/$uid $CFG -r motograph; echo "   Demo-User geloescht"; fi
  done < <($KC get users $CFG -r motograph -q username=demo --fields id,username --format csv --noquotes)
fi
EOF
# Backend neu starten, damit es sicher mit dem (neuen) Client-Secret laeuft
docker compose restart motograph-backend >/dev/null

# ---------- 5. Tailscale serve ----------
echo "5/5 tailscale serve: $PUBLIC_URL -> 127.0.0.1:$LOCAL_PORT"
sudo tailscale serve --bg --https="$PUBLIC_PORT" "http://127.0.0.1:$LOCAL_PORT"

echo
echo "Fertig: $PUBLIC_URL"
echo "  Handy: Tailscale-App an, Adresse oeffnen, registrieren, 'App installieren'."
echo "  Keycloak-Admin: $PUBLIC_URL/admin  (admin / KEYCLOAK_ADMIN_PASSWORD aus .env)"
echo "  Update:  git pull && docker compose up -d --build"
echo "  Backups: ./backups (taeglich, 14 Tage)"
