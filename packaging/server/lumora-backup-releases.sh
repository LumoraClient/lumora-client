#!/bin/sh
# /opt/lumora/backend/lumora-backup-releases.sh: nightly copy of /opt/lumora/data/releases (builds and launcher versions).
# Files are named after their content and never change, so only new ones are copied. What disappears from the server
# (old snapshots) stays in removed/<day> for 14 days, as long as the database dumps that may still need it.
set -eu
SRC=${1:-/opt/lumora/data/releases}
DIR=${2:-/opt/lumora/backup-releases}
umask 077
mkdir -p "$DIR/files" "$DIR/removed"
rsync -a --delete --exclude='*.tmp' --backup --backup-dir="$DIR/removed/$(date +%Y-%m-%d)" "$SRC/" "$DIR/files/"
find "$DIR/removed" -mindepth 1 -maxdepth 1 -type d -mtime +14 -exec rm -rf {} +
