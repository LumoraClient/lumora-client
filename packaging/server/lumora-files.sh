# Used by install.sh and update.sh: puts the files of packaging/server where they belong. SRC is the folder they are in.
# Nothing here starts or stops the backend.

install_backend() {
    install -m 644 -o root -g root "$SRC/lumora-social-server.jar" /opt/lumora/backend/lumora-social-server.jar
    install -m 755 -o root -g root "$SRC/lumora-backup.sh" "$SRC/lumora-backup-releases.sh" /opt/lumora/backend/
    install -m 644 -o root -g root "$SRC/lumora-backend.service" "$SRC/lumora-backup.service" "$SRC/lumora-backup-releases.service" "$SRC/lumora-backup.timer" /etc/systemd/system/
    install -m 644 -o root -g root "$SRC/lumora-logrotate" /etc/logrotate.d/lumora
    systemctl daemon-reload
}

install_nginx() {
    site=/etc/nginx/sites-available/lumora
    install -d -m 755 -o root -g root /etc/nginx/snippets /etc/nginx/conf.d /etc/nginx/modules-enabled
    install -m 644 -o root -g root "$SRC/nginx-lumora-http.conf" /etc/nginx/conf.d/lumora.conf
    install -m 644 -o root -g root "$SRC/nginx-lumora-locations.conf" /etc/nginx/snippets/lumora.conf
    install -m 644 -o root -g root "$SRC/nginx-lumora-main.conf" /etc/nginx/modules-enabled/90-lumora.conf
    # Ubuntu's default is enough for 384 players per processor
    sed -i 's/^\([[:space:]]*worker_connections\) 768;/\1 4096;/' /etc/nginx/nginx.conf
    if [ ! -f "$site" ]; then
        # certbot adds TLS to this file later: only installed once
        install -m 644 -o root -g root "$SRC/nginx-lumora.conf" "$site"
    elif ! grep -q 'include snippets/lumora.conf;' "$site"; then
        # a site from before 2027 holds everything itself: its map and locations go, the lines of certbot stay
        awk '
            depth == 0 && /^map / { skip = 1 }
            /^[[:space:]]+location / { skip = 1 }
            !skip && /^[[:space:]]*#/ && seen { next }
            !skip { print }
            !skip && !seen && /^[[:space:]]*server_name / { print "    include snippets/lumora.conf;"; seen = 1 }
            {
                line = $0
                opened = gsub(/{/, "", line)
                closed = gsub(/}/, "", line)
                depth += opened - closed
                if (skip && depth == skipped) { skip = 0 }
                if (!skip) { skipped = depth }
            }' "$site" > "$site.new"
        cat "$site.new" > "$site"
        rm "$site.new"
    fi
    ln -sf "$site" /etc/nginx/sites-enabled/lumora
}
