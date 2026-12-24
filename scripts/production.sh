#!/bin/sh
# Prepares, checks and starts production. It never prints secret values.
#   scripts/production.sh init <domain> <operator e-mail>
#   scripts/production.sh check
#   scripts/production.sh up
set -eu
umask 077
cd "$(dirname "$0")/.."
FILE="${ENV_FILE:-.env.production}"

value() { sed -n "s/^$1=//p" "$FILE" | tail -1 | sed "s/^[\"']//; s/[\"']\$//"; }

# Fills a variable only when it is empty, so a second run keeps the secrets in use.
fill() {
    [ -z "$(value "$1")" ] || return 0
    NAME="$1" TEXT="$2" awk 'BEGIN { name = ENVIRON["NAME"]; text = ENVIRON["TEXT"] }
        index($0, name "=") == 1 { print name "=" text; done = 1; next } { print }
        END { if (!done) print name "=" text }' "$FILE" > "$FILE.partial"
    mv "$FILE.partial" "$FILE"
}

init() {
    domain="${1:?inform the domain, such as app.example.com}"
    email="${2:?inform the e-mail of the platform operator}"
    [ -f "$FILE" ] || cp .env.example "$FILE"
    chmod 600 "$FILE"
    fill PUBLIC_DOMAIN "$domain"
    fill PRODUCTION_FRONTEND_URL "https://$domain"
    fill ALMACH_PUBLIC_HOSTS "$domain"
    fill POSTGRES_PASSWORD "$(openssl rand -hex 32)"
    fill DB_PASSWORD "$(openssl rand -hex 32)"
    fill BACKEND_BFF_SECRET "$(openssl rand -hex 32)"
    fill ALMACH_MAIL_KEY "$(openssl rand -base64 32)"
    fill REALTIME_API_KEY "$(openssl rand -hex 32)"
    fill REALTIME_TOKEN_SECRET "$(openssl rand -hex 32)"
    fill ALMACH_SECRETS_KEY "$(openssl rand -base64 32)"
    fill META_VERIFY_TOKEN "$(openssl rand -hex 24)"
    fill PLATFORM_ADMIN_EMAIL "$email"
    fill PLATFORM_ADMIN_TOTP_SECRET "$(LC_ALL=C tr -dc 'A-Z2-7' < /dev/urandom | head -c 32)"
    fill PLATFORM_BOOTSTRAP_PASSWORD "$(openssl rand -hex 16)"
    fill JWT_PRIVATE_KEY_FILE ./.secrets/jwt-private.pem
    fill JWT_PUBLIC_KEY_FILE ./.secrets/jwt-public.pem
    private="$(value JWT_PRIVATE_KEY_FILE)"
    public="$(value JWT_PUBLIC_KEY_FILE)"
    if [ ! -f "$private" ]; then
        mkdir -p "$(dirname "$private")" "$(dirname "$public")"
        openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$private" 2>/dev/null
        openssl pkey -in "$private" -pubout -out "$public"
    fi
    echo "Criado: $FILE. Preencha SMTP, Stripe, dados legais (LEGAL_*) e backup (BACKUP_*) e rode: scripts/production.sh check"
}

errors=0
fail() { echo "ERRO  $1"; errors=$((errors + 1)); }
warn() { echo "AVISO $1"; }
need() { [ -n "$(value "$1")" ] || fail "$1 está vazio: $2"; }

check() {
    [ -f "$FILE" ] || { echo "ERRO  $FILE não existe. Rode primeiro: scripts/production.sh init"; exit 1; }
    for name in PUBLIC_DOMAIN PRODUCTION_FRONTEND_URL ALMACH_PUBLIC_HOSTS POSTGRES_PASSWORD DB_PASSWORD BACKEND_BFF_SECRET ALMACH_MAIL_KEY REALTIME_API_KEY REALTIME_TOKEN_SECRET; do
        need "$name" "rode scripts/production.sh init"
    done
    for name in SMTP_HOST SMTP_FROM SMTP_USER SMTP_PASSWORD; do need "$name" "sem e-mail, contas novas não são confirmadas"; done
    for name in LEGAL_NAME LEGAL_DOCUMENT LEGAL_ADDRESS LEGAL_EMAIL; do need "$name" "aparece nos termos e na política de privacidade"; done
    for name in STRIPE_SECRET_KEY STRIPE_WEBHOOK_SECRET; do need "$name" "sem ele ninguém é cobrado"; done
    for name in BACKUP_AGE_RECIPIENT BACKUP_S3_ENDPOINT BACKUP_S3_REGION BACKUP_S3_BUCKET BACKUP_S3_ACCESS_KEY_ID BACKUP_S3_SECRET_ACCESS_KEY; do
        need "$name" "sem ele não há cópia fora do servidor"
    done
    for name in PLATFORM_ADMIN_EMAIL PLATFORM_ADMIN_TOTP_SECRET; do need "$name" "sem ele não há console da plataforma"; done

    domain="$(value PUBLIC_DOMAIN)"
    [ "$(value PRODUCTION_FRONTEND_URL)" = "https://$domain" ] || fail "PRODUCTION_FRONTEND_URL precisa ser https://$domain"
    case ",$(value ALMACH_PUBLIC_HOSTS)," in *",$domain,"*) ;; *) fail "ALMACH_PUBLIC_HOSTS precisa conter $domain" ;; esac
    [ "$(value POSTGRES_PASSWORD)" != "$(value DB_PASSWORD)" ] || fail "POSTGRES_PASSWORD e DB_PASSWORD precisam ser diferentes"
    case "$(value STRIPE_SECRET_KEY)" in
        *_live_*|"") ;;
        *) warn "a chave da Stripe é de teste: nenhum pagamento real será feito" ;;
    esac
    case "$(value STRIPE_WEBHOOK_SECRET)" in whsec_*|"") ;; *) fail "STRIPE_WEBHOOK_SECRET precisa começar com whsec_" ;; esac
    case "$(value BACKUP_AGE_RECIPIENT)" in
        age1*|"") ;;
        *) fail "BACKUP_AGE_RECIPIENT precisa ser a chave pública do age, que começa com age1" ;;
    esac
    if [ -n "$(value GOOGLE_CLIENT_ID)" ] && [ -z "$(value GOOGLE_CLIENT_SECRET)" ]; then fail "GOOGLE_CLIENT_ID precisa de GOOGLE_CLIENT_SECRET"; fi
    [ -n "$(value GOOGLE_CLIENT_ID)" ] || warn "GOOGLE_* vazio: a opção de entrar com o Google fica escondida"
    if [ -n "$(value META_APP_ID)" ]; then
        for name in META_APP_SECRET META_VERIFY_TOKEN ALMACH_SECRETS_KEY; do need "$name" "o WhatsApp não funciona sem ele"; done
        [ -n "$(value META_SIGNUP_CONFIGURATION_ID)" ] || warn "META_SIGNUP_CONFIGURATION_ID vazio: o WhatsApp só conecta com token, sem a janela da Meta"
        [ -n "$(value STORAGE_BUCKET)" ] || warn "sem STORAGE_*, fotos e áudios do WhatsApp somem depois de 7 dias"
    else
        warn "META_* vazio: a central de conversas fica sem WhatsApp"
    fi
    if [ -z "$(value ASSISTANT_ANTHROPIC_KEY)$(value ASSISTANT_OPENAI_KEY)$(value ASSISTANT_GEMINI_KEY)$(value ASSISTANT_DEEPSEEK_KEY)" ]; then
        warn "ASSISTANT_*_KEY vazio: a Hour.IA só funciona para empresas que conectarem a própria chave"
    fi
    [ -n "$(value STORAGE_BUCKET)" ] || warn "STORAGE_* vazio: produtos ficam sem imagem"
    [ -z "$(value PLATFORM_BOOTSTRAP_PASSWORD)" ] || warn "depois do primeiro acesso ao console, apague PLATFORM_BOOTSTRAP_PASSWORD"

    private="$(value JWT_PRIVATE_KEY_FILE)"
    public="$(value JWT_PUBLIC_KEY_FILE)"
    if [ ! -f "$private" ] || [ ! -f "$public" ]; then fail "chaves JWT não encontradas"
    elif [ "$(openssl pkey -in "$private" -pubout 2>/dev/null)" != "$(cat "$public")" ]; then fail "as chaves JWT não formam um par"; fi

    if [ -n "$domain" ] && command -v curl >/dev/null; then
        # Exit code 6 means that the name does not resolve; nothing needs to answer yet.
        code=0
        curl --silent --output /dev/null --max-time 5 "http://$domain" || code=$?
        [ "$code" -ne 6 ] || fail "o domínio $domain ainda não aponta para nenhum servidor"
    fi
    compose --profile production --profile edge config --quiet || fail "compose.yml não aceita esta configuração"
    if [ "$errors" -gt 0 ]; then echo "$errors pendência(s)."; return 1; fi
    echo "Tudo certo para subir."
}

compose() { docker compose --env-file "$FILE" "$@"; }

up() {
    check
    volume="$(value PRODUCTION_POSTGRES_VOLUME)"
    docker volume create "${volume:-andromeda_production-postgres-data}" >/dev/null
    compose --profile production --profile edge up -d --build --wait --wait-timeout 1200 postgres-production realtime production web proxy
    compose --profile production up -d --build backup
}

case "${1:-}" in
    init) shift; init "$@" ;;
    check) check ;;
    up) up ;;
    *) echo "uso: scripts/production.sh init <domínio> <e-mail> | check | up" >&2; exit 2 ;;
esac
