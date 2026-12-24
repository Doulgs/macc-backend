#!/bin/sh
# Restores a backup into a NEW database, so it never overwrites the one in use:
#   restore.sh <file.dump | file.dump.age> <new database> [age identity file]
set -eu
umask 077
file="${1:?inform the backup file}"
database="${2:?inform the name of the new database}"

if psql --dbname postgres --tuples-only --no-align --set name="$database" <<'SQL' | grep -q 1
select 1 from pg_database where datname = :'name';
SQL
then
    echo "database $database already exists; choose another name" >&2
    exit 1
fi
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
case "$file" in
    *.age) age --decrypt --identity "${3:?inform the age identity file}" --output "$work/backup.dump" "$file"; file="$work/backup.dump" ;;
esac
createdb "$database"
pg_restore --exit-on-error --no-owner --dbname "$database" "$file"
psql --dbname "$database" --command "select (select max(installed_rank) from flyway_schema_history) as migrations, (select count(*) from accounts) as accounts, (select count(*) from workspaces) as workspaces, (select count(*) from financial_movements) as movements"
