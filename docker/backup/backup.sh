#!/bin/sh
# Daily logical backup of the production database, kept in the mounted /backups directory.
# With BACKUP_REMOTE, an encrypted copy also goes to another place. "once" takes a single backup and exits.
set -eu
umask 077

RETENTION="${BACKUP_RETENTION_DAYS:-14}"
REMOTE="${BACKUP_REMOTE:-}"

if [ -n "$REMOTE" ] && [ -z "${BACKUP_AGE_RECIPIENT:-}" ]; then
    echo "BACKUP_REMOTE requires BACKUP_AGE_RECIPIENT: copies never leave the server without encryption" >&2
    exit 1
fi

backup() {
    name="almach-$(date -u +%Y%m%dT%H%M%SZ).dump"
    rm -f /backups/*.partial
    pg_dump --format=custom --file="/backups/$name.partial" || return 1
    pg_restore --list "/backups/$name.partial" >/dev/null || return 1
    mv "/backups/$name.partial" "/backups/$name" || return 1
    # Old files are removed only after a new valid backup exists.
    find /backups -maxdepth 1 -name 'almach-*.dump' -mtime "+$RETENTION" -delete
    echo "backup completed: $name"
    if [ -n "$REMOTE" ]; then
        send "$name" || return 1
    else
        echo "warning: BACKUP_REMOTE is empty, so the only copy is on this server" >&2
    fi
    touch /backups/.last-success
}

send() {
    encrypted="/backups/$1.age.partial"
    age --recipient "$BACKUP_AGE_RECIPIENT" --output "$encrypted" "/backups/$1" || return 1
    if ! rclone copyto --retries 3 "$encrypted" "$REMOTE/$1.age"; then rm -f "$encrypted"; return 1; fi
    rm -f "$encrypted"
    rclone delete --min-age "${RETENTION}d" --include 'almach-*.dump.age' "$REMOTE" || echo "old remote copies were not removed" >&2
    echo "encrypted copy sent: $1.age"
}

if [ "${1:-}" = once ]; then
    backup
    exit
fi

trap 'exit 0' TERM INT
while true; do
    if backup; then delay=86400; else echo "backup failed; retrying in 10 minutes" >&2; delay=600; fi
    sleep "$delay" &
    wait $!
done
