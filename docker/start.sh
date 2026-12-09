#!/usr/bin/env bash
set -Eeuo pipefail

profile=${SPRING_PROFILES_ACTIVE:?Informe production ou debug}
case "$profile" in
    production|debug) ;;
    *) echo "Perfil inválido: use production ou debug." >&2; exit 1 ;;
esac
: "${POSTGRES_PASSWORD:?Informe a senha de migração}"
: "${DB_PASSWORD:?Informe a senha da aplicação}"

postgres_pid=
app_pid=
mail_pid=

stop_children() {
    trap '' TERM INT
    # Spring needs its database while shutting down.
    if [[ -n "$app_pid" ]]; then
        kill -TERM "$app_pid" 2>/dev/null || true
        wait "$app_pid" 2>/dev/null || true
    fi
    if [[ -n "$mail_pid" ]]; then
        kill -TERM "$mail_pid" 2>/dev/null || true
        wait "$mail_pid" 2>/dev/null || true
    fi
    if [[ -n "$postgres_pid" ]]; then
        # SIGINT asks PostgreSQL for a fast, clean shutdown.
        kill -INT "$postgres_pid" 2>/dev/null || true
        wait "$postgres_pid" 2>/dev/null || true
    fi
}

trap 'stop_children' EXIT
trap 'exit 0' TERM INT

postgres_address=127.0.0.1
if [[ "$profile" == debug ]]; then
    postgres_address=0.0.0.0
fi
docker-entrypoint.sh postgres -c "listen_addresses=$postgres_address" &
postgres_pid=$!
# The init server uses only a Unix socket. TCP becomes available after init scripts finish.
for ((attempt = 0; attempt < 90; attempt++)); do
    if pg_isready -q -h 127.0.0.1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"; then
        break
    fi
    if ! kill -0 "$postgres_pid" 2>/dev/null || ((attempt == 89)); then
        echo "PostgreSQL não ficou disponível." >&2
        exit 1
    fi
    sleep 1
done

children=("$postgres_pid")
if [[ "$profile" == debug ]]; then
    gosu almach mailpit --listen 0.0.0.0:8025 --smtp 0.0.0.0:1025 &
    mail_pid=$!
    children+=("$mail_pid")
else
    # Compose can mount the keys as owner-only files. Read them before dropping privileges.
    if [[ -z "${JWT_PRIVATE_KEY:-}" ]]; then JWT_PRIVATE_KEY=$(< /run/secrets/JWT_PRIVATE_KEY); fi
    if [[ -z "${JWT_PUBLIC_KEY:-}" ]]; then JWT_PUBLIC_KEY=$(< /run/secrets/JWT_PUBLIC_KEY); fi
    export JWT_PRIVATE_KEY JWT_PUBLIC_KEY
    gosu almach java -jar /app/app.jar &
    app_pid=$!
    children+=("$app_pid")
fi

if wait -n "${children[@]}"; then
    echo "Um processo do container Almach encerrou." >&2
    exit 1
else
    exit "$?"
fi
