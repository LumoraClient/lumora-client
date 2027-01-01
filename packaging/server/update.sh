#!/bin/sh
# Updates the Lumora backend of a server that install.sh has set up, run as root next to the files of packaging/server and
# lumora-social-server.jar:   sh update.sh <SHA-256 of the jar>
# Stops the backend, keeps a dump and all files that change in /opt/lumora/before/<time>, updates, and checks that the
# server answers. If anything fails it puts everything back, the database too, and ends with an error. Players are
# disconnected for some seconds and come back on their own. Rehearsed by .github/workflows/server.yml.
set -eu
SRC=$(cd "$(dirname "$0")" && pwd)
. "$SRC/lumora-files.sh"
SHA=${1:?"usage: sh update.sh <SHA-256 of lumora-social-server.jar>"}
# changed only by the rehearsal
HEALTH=${LUMORA_HEALTH:-http://127.0.0.1:25600/health}
WAIT=${LUMORA_WAIT:-60}
BUILDS=http://127.0.0.1:25601/api/v1/session
WORLDS=http://127.0.0.1:25602/health
DB=lumora
cd /

say() {
    echo "== $*"
}
sql() {
    runuser -u postgres -- psql -X -q -tA -v ON_ERROR_STOP=1 "$@"
}
schema() {
    sql -d "$DB" -c "SELECT max(version) FROM schema_version"
}
# the service runs, answers, and has not been started again meanwhile
healthy() {
    n=0
    while [ "$n" -lt "$WAIT" ]; do
        if [ "$(curl -s -m 2 "$HEALTH" || true)" = "ok" ] && [ "$(curl -s -m 2 -o /dev/null -w '%{http_code}' "$BUILDS" || true)" != "000" ]; then
            pid=$(systemctl show -p MainPID --value lumora-backend)
            sleep 6 # longer than systemd waits before it starts it again
            [ "$pid" != 0 ] && [ "$pid" = "$(systemctl show -p MainPID --value lumora-backend)" ] && return 0
        fi
        n=$((n + 1))
        sleep 1
    done
    return 1
}

say "checks"
[ "$(id -u)" = 0 ] || { echo "run as root"; exit 1; }
echo "$SHA  $SRC/lumora-social-server.jar" | sha256sum -c -
systemctl is-active --quiet lumora-backend || { echo "the backend is not running: look at that first"; exit 1; }
nginx -t -q
FREE=$(df -Pk /opt/lumora | awk 'NR == 2 { print $4 }')
SIZE=$(($(sql -c "SELECT pg_database_size('$DB')") / 1024))
[ "$FREE" -gt $((SIZE * 3 + 512000)) ] || { echo "not enough space: $FREE KB free"; exit 1; }
OLD=$(schema)

STAMP=$(date +%Y-%m-%d_%H-%M-%S)
KEEP=/opt/lumora/before/$STAMP
install -d -m 700 -o root -g root /opt/lumora/before "$KEEP"
FILES="opt/lumora/backend etc/systemd/system/lumora-backend.service etc/systemd/system/lumora-backup.service
    etc/systemd/system/lumora-backup-releases.service etc/systemd/system/lumora-backup.timer etc/logrotate.d/lumora
    etc/nginx/nginx.conf etc/nginx/sites-available/lumora etc/nginx/conf.d/lumora.conf etc/nginx/snippets/lumora.conf
    etc/nginx/modules-enabled/90-lumora.conf"

back() {
    trap - EXIT INT TERM HUP
    set +e
    say "FAILED: going back to the version before"
    systemctl stop lumora-backend
    tar -xpf "$KEEP/files.tar" -C /
    for f in $added; do
        rm -f "/${f:?}"
    done
    systemctl daemon-reload
    systemctl reset-failed lumora-backend
    if [ -f "$KEEP/lumora.dump" ] && [ "$(schema)" != "$OLD" ]; then
        # nothing is deleted: the database of the failed update stays under another name
        say "database back to schema $OLD, the other one stays as ${DB}_failed_$STAMP"
        sql -c "ALTER DATABASE $DB RENAME TO \"${DB}_failed_$STAMP\"" \
            && sql -c "CREATE DATABASE $DB OWNER lumora ENCODING 'UTF8' TEMPLATE template0" \
            && sql -c "REVOKE ALL ON DATABASE $DB FROM PUBLIC" \
            && runuser -u postgres -- pg_restore --exit-on-error --single-transaction -d "$DB" < "$KEEP/lumora.dump"
    fi
    systemctl start lumora-backend
    nginx -t -q && systemctl restart nginx
    HEALTH=http://127.0.0.1:25600/health
    WAIT=60
    if healthy; then
        say "the old version runs again, schema $(schema); files and dump: $KEEP"
    else
        say "THE OLD VERSION DOES NOT ANSWER: look at /opt/lumora/logs/backend.log; files and dump: $KEEP"
    fi
    exit 1
}

say "files kept in $KEEP"
present=
added=
for f in $FILES; do
    if [ -e "/$f" ]; then
        present="$present $f"
    else
        added="$added $f"
    fi
done
# shellcheck disable=SC2086 # a list
tar -cpf "$KEEP/files.tar" -C / $present
tar -tf "$KEEP/files.tar" > /dev/null
trap back EXIT INT TERM HUP

say "stop, and dump of the database (schema $OLD)"
systemctl stop lumora-backend
(umask 077; runuser -u postgres -- pg_dump --format=custom --compress=9 "$DB" > "$KEEP/lumora.dump.tmp")
runuser -u postgres -- pg_restore --file=/dev/null < "$KEEP/lumora.dump.tmp"
mv "$KEEP/lumora.dump.tmp" "$KEEP/lumora.dump"

say "new version"
install_backend
systemctl start lumora-backend
healthy
[ "$(curl -s -m 5 "$WORLDS")" = "ok" ] # not in healthy: the version before may not have it

say "nginx"
install_nginx
nginx -t -q
systemctl restart nginx
systemctl is-active --quiet nginx
# through nginx, as the players come: with TLS if there is a certificate
NAME=$(awk '$1 == "server_name" { sub(";", "", $2); print $2; exit }' /etc/nginx/sites-available/lumora)
if grep -q 'listen 443' /etc/nginx/sites-available/lumora; then
    [ "$(curl -s -m 5 ${LUMORA_CA:+--cacert "$LUMORA_CA"} --resolve "$NAME:443:127.0.0.1" "https://$NAME/health")" = "ok" ]
else
    [ "$(curl -s -m 5 --resolve "$NAME:80:127.0.0.1" "http://$NAME/health")" = "ok" ]
fi
trap - EXIT INT TERM HUP
say "done: schema $OLD -> $(schema); files and dump of before: $KEEP"
