#!/bin/sh
set -eu
psql -v ON_ERROR_STOP=1 -v runtime_password="$DB_PASSWORD" -v database="$POSTGRES_DB" --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
CREATE ROLE "hourtech-app" LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD :'runtime_password';
GRANT CONNECT ON DATABASE :"database" TO "hourtech-app";
GRANT USAGE ON SCHEMA public TO "hourtech-app";
SQL
