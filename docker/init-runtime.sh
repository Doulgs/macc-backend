#!/bin/sh
set -eu
psql -v ON_ERROR_STOP=1 -v runtime_password="$DB_PASSWORD" --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
CREATE ROLE finance_app LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD :'runtime_password';
GRANT CONNECT ON DATABASE macc TO finance_app;
GRANT USAGE ON SCHEMA public TO finance_app;
SQL
