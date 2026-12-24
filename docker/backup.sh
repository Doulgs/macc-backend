#!/bin/sh
# Daily logical backup of the production database, kept in the mounted /backups directory.
# "once" takes a single backup and exits with its status.
set -eu
umask 077

backup() {
    name="almach-$(date -u +%Y%m%dT%H%M%SZ).dump"
    rm -f /backups/*.partial
    pg_dump --format=custom --file="/backups/$name.partial" || return 1
    pg_restore --list "/backups/$name.partial" >/dev/null || return 1
    mv "/backups/$name.partial" "/backups/$name" || return 1
    # Old files are removed only after a new valid backup exists.
    find /backups -maxdepth 1 -name 'almach-*.dump' -mtime "+${BACKUP_RETENTION_DAYS:-14}" -delete
    echo "backup completed: $name"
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
