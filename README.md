# Almach

Backend do HourTech no ecossistema Andromeda.

API REST para empresas, equipe, finanças, orçamento, vendas, relatórios e automações.
Usa Java 21, Spring Boot 4, Gradle, Flyway e PostgreSQL 18.

O `compose.yml` oferece os perfis `debug` e `production`. Em debug, o
IntelliJ executa a API localmente, e o Docker roda PostgreSQL, Redis, Mailpit,
Centrifugo e Nginx em containers separados. No perfil production, a API
e o PostgreSQL também rodam em containers separados. Veja [Ambiente local e Debug](docs/memory/ambiente-local.md).

O contrato da API está em [OpenAPI](docs/openapi.yaml). Em debug, a interface
interativa fica em `/swagger-ui.html`. Use `./gradlew check bootJar` (os testes
usam Testcontainers e exigem Docker) para validar e empacotar o backend fora do Docker.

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

O perfil `edge` publica o frontend (projeto `Mirach` na pasta vizinha) atrás do
Caddy, que obtém o certificado TLS. Aponte o DNS para o servidor, libere as portas
80 e 443 e configure `PUBLIC_DOMAIN=app.exemplo.com.br`,
`PRODUCTION_FRONTEND_URL=https://app.exemplo.com.br` e
`ALMACH_PUBLIC_HOSTS=app.exemplo.com.br`:

```sh
docker volume create andromeda_production-postgres-data
docker compose --profile production --profile edge up -d --build --wait
```

O perfil `production` grava um backup diário em `.backups/production`, com
retenção de `BACKUP_RETENTION_DAYS`. Esses arquivos ficam no mesmo servidor e sem
criptografia: copie-os criptografados para outro local. Para um backup imediato:

```sh
docker compose --profile production run --rm backup once
```

A API não inicia em produção sem `BACKEND_BFF_SECRET` ou com um
`PRODUCTION_FRONTEND_URL` público sem HTTPS. Sem SMTP, ela inicia e registra um
aviso: contas novas não conseguem confirmar o e-mail e ficam só com leitura.

Veja também [Operação da plataforma](docs/memory/platform-operation.md) e
[Dados e segurança](docs/database/tenant-and-rls.md). Antes de receber
dados de clientes, configure backups criptografados e verifique uma
restauração em ambiente isolado.

## Cobrança das assinaturas

A cobrança usa a Stripe, no cartão. Sem `STRIPE_SECRET_KEY`, ela fica desligada: contas novas nascem isentas e nenhuma conta é limitada.

1. Na Stripe, crie um webhook para `https://<PUBLIC_DOMAIN>/api/webhooks/stripe` com os eventos `checkout.session.completed` e `customer.subscription.created`, `updated`, `deleted`, `paused` e `resumed`.
2. Salve a configuração do portal do cliente, com troca de cartão, faturas e cancelamento. Deixe a troca de plano desligada: ela é feita no sistema, que confere os limites de uso.
3. Preencha `STRIPE_SECRET_KEY` e `STRIPE_WEBHOOK_SECRET`. Teste primeiro com a chave `sk_test_`.

Regras:

- Conta nova da marca HourTech recebe 7 dias no plano Empresa, sem cartão. Contas de marcas parceiras e as criadas antes da cobrança são isentas (`EXEMPT`).
- Teste terminado, pagamento pendente ou assinatura encerrada deixam a conta somente leitura (`402 SUBSCRIPTION_REQUIRED`) e param as automações. Pagar, revogar acessos e excluir empresas continuam liberados.
- O plano define funções e limites. `account_features` continua sendo o controle do operador: pode desligar uma função, e um limite definido no console prevalece sobre o do plano.
- Preços e limites ficam em `plans`. Um preço alterado vale para novas assinaturas e trocas de plano; quem já assina mantém o valor antigo.
- O webhook só avisa que algo mudou. O estado é sempre lido da Stripe com a linha da assinatura bloqueada, então eventos repetidos ou fora de ordem não causam erro.
