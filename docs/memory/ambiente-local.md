# Ambiente local do HourTech

Na pasta `Almach`, prepare os volumes locais e suba o perfil de debug:

```sh
docker volume create andromeda_postgres-data
docker volume create andromeda_redis-data
docker volume create andromeda_mailpit-data
docker compose --profile debug up -d --wait
```

O Docker Desktop agrupa `postgres`, `nginx`, `redis`, `centrifugo` e
`mailpit` no projeto `andromeda`. O Spring Boot roda pelo IntelliJ em
`http://127.0.0.1:18090/api/v1`. O banco continua acessível em
`127.0.0.1:15434`, o SMTP em `127.0.0.1:11025` e o Mailpit em
`http://127.0.0.1:18026`. O Nginx encaminha o WebSocket do Centrifugo
em `ws://127.0.0.1:18080/connection/websocket`.

O PostgreSQL usa o volume `andromeda_postgres-data`. Os três volumes são
externos ao Compose e ficam no Docker Desktop local. `docker compose
--profile debug down` remove os containers e preserva os volumes. O próximo
`up` monta os mesmos dados novamente.

Para rodar o frontend local, configure `BACKEND_INTERNAL_URL=http://127.0.0.1:18090/api/v1`
no `.env.local` de `Mirach` e defina `BACKEND_BFF_SECRET` com o mesmo
valor de `DEBUG_BACKEND_BFF_SECRET` no `.env` do Almach. Inicie o Next.js com `pnpm dev` e abra `http://localhost:3000/cadastro`.
A primeira empresa é criada com a conta. Em **Configurações → Empresas**,
use **Novo workspace**. Selecione a empresa, abra **Equipe** e crie o convite.

## Debug no IntelliJ IDEA

Abra `Almach` como projeto Gradle. Com os serviços saudáveis, selecione
**Almach Local Debug** e clique em **Debug**. Se já tem uma configuração Spring
Boot **Almach**, ela funciona com **Active profiles** em `debug` e o diretório
de trabalho na pasta `Almach`. O perfil lê as portas e as credenciais
do `.env` nessa pasta.

Para disparar um breakpoint em `IdentityController.branding`, chame
`GET http://127.0.0.1:18090/api/v1/public/branding`.

## Troca para produção

Pare a sessão local do IntelliJ e use um perfil por vez:

```sh
docker compose --profile debug down
docker volume create andromeda_production-postgres-data
docker compose --profile production up -d --build --wait production
```

Em uma instalação de produção existente, configure `PRODUCTION_POSTGRES_VOLUME`
e `POSTGRES_DB` com os nomes do volume e do banco atuais antes de subir.

A API roda no container `almach` e usa o PostgreSQL do container
`almach-postgres`. A porta padrão da API é `18091`. O Compose monta
o mesmo volume de produção usado na instalação anterior.

Para usar a API em container com Redis, Centrifugo, Nginx e Mailpit em uma
instalação local, crie também os volumes de Redis e Mailpit descritos acima:

```sh
SMTP_HOST=mailpit SMTP_PORT=1025 SMTP_AUTH=false SMTP_STARTTLS=false \
  SMTP_FROM=hourtech@example.test docker compose --profile debug --profile production \
  up -d --build --wait production redis mailpit nginx
```

Configure a origem pública e o SMTP real antes de publicar. Para voltar ao
debug, pare a API e o banco de produção com
`docker compose --profile production stop production postgres-production`
e suba o perfil debug.

## Dados fictícios para demonstração

Com o PostgreSQL de **debug** em execução e a conta `syntaxsoul` já cadastrada:

```sh
python3 scripts/seed-local-demo.py
```

O script preserva os registros existentes, salva um backup completo em
`.backups/before-demo-*.dump` e executa a carga em uma única transação.
Ele exige o serviço `postgres` do projeto `andromeda` e recusa uma segunda
carga identificada pelo marcador `ALMACH-DEMO-2026-11`.

A carga inclui contas e categorias, lançamentos dos últimos seis meses,
transferências e estorno, clientes, catálogo, vendas com parcelas, contas a
pagar/receber abertas, parciais, pagas e canceladas, baixas, orçamentos em
vários estados, aprovações, equipe, convites, notificações e automações com
histórico. Há cenários de saldo negativo e títulos vencidos para testar
alertas e apresentação. Os nomes de demonstração usam `[DEMO]` e os e-mails
usam `example.test`. Uma filial fictícia pode ser selecionada pelo usuário
proprietário em Empresas.

Os usuários fictícios não têm senha utilizável. Tokens e concessões de acesso
fictícios estão expirados; o usuário fictício da plataforma está revogado.
O evento de outbox fictício já está processado. As automações estão em rascunho
ou pausadas e podem ser inspecionadas sem executar novas ações automaticamente.
As tabelas de catálogo e configuração já existentes são reaproveitadas;
o histórico do Flyway é preservado.
