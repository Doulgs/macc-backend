# Almach

Backend do HourTech no ecossistema Andromeda.

API REST para empresas, equipe, finanças, orçamento, vendas, relatórios e automações.
Usa Java 21, Spring Boot 4, Gradle, Flyway e PostgreSQL 18.

O `compose.yml` oferece os perfis `debug` e `production`. Em debug, o
IntelliJ executa a API localmente, e o Docker roda PostgreSQL, Redis, Mailpit,
Centrifugo e Nginx em containers separados. No perfil production, a API
e o PostgreSQL também rodam em containers separados. Veja [Ambiente local e Debug](docs/memory/ambiente-local.md).

O contrato da API está em [OpenAPI](docs/openapi.yaml). Em debug, a interface
interativa fica em `/swagger-ui.html`. Use `./gradlew check bootJar` para
validar e empacotar o backend fora do Docker.

## Produção

Para uma instalação nova, copie `.env.example` para `.env`. Preencha
`POSTGRES_PASSWORD`, `DB_PASSWORD`, `BACKEND_BFF_SECRET` e `ALMACH_MAIL_KEY`
(32 bytes em Base64) com segredos distintos. Gere ou injete o par RSA
estável indicado por `JWT_PRIVATE_KEY_FILE` e `JWT_PUBLIC_KEY_FILE`:

```sh
umask 077
mkdir -p .secrets
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out .secrets/jwt-private.pem
openssl pkey -in .secrets/jwt-private.pem -pubout -out .secrets/jwt-public.pem
```

Ajuste `PRODUCTION_FRONTEND_URL` e `ALMACH_PUBLIC_HOSTS` ao domínio servido
pelo proxy TLS. Use o mesmo `BACKEND_BFF_SECRET` no frontend. Configure
`SMTP_HOST`, `SMTP_PORT`, `SMTP_USER`, `SMTP_PASSWORD` e `SMTP_FROM`
para convites, confirmação e recuperação. A prontidão está em
`/actuator/health/readiness`. O Flyway usa credencial separada de
`hourtech-app`, a role de runtime sem `BYPASSRLS`.

Veja também [Operação da plataforma](docs/memory/platform-operation.md) e
[Dados e segurança](docs/database/tenant-and-rls.md). Antes de receber
dados de clientes, configure backups criptografados e verifique uma
restauração em ambiente isolado.
