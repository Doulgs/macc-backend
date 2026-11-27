# Ambiente local do MACC

Na pasta `macc-backend`, execute:

```sh
docker compose --profile debug up -d --build --wait debug
```

O container `macc-backend` roda PostgreSQL e Mailpit. O Spring Boot roda
localmente pelo IntelliJ. A API usa `http://127.0.0.1:18090/api/v1`, o
PostgreSQL usa `127.0.0.1:15434`, o SMTP usa `127.0.0.1:11025` e o
painel do Mailpit fica em `http://127.0.0.1:18026`.

Para rodar o frontend local, configure `BACKEND_INTERNAL_URL=http://127.0.0.1:18090/api/v1`
no `.env.local` de `macc-frontend` e use o mesmo `BACKEND_BFF_SECRET` do
backend. Inicie o Next.js com `pnpm dev` e abra `http://localhost:3000/cadastro`.
A primeira empresa é criada com a conta. Em **Configurações → Empresas**,
use **Novo workspace**. Selecione a empresa, abra **Equipe** e crie o convite.

## Debug no IntelliJ IDEA

Abra `macc-backend` como projeto Gradle. Com o container saudável, selecione
**MACC Local Debug** e clique em **Debug**. Se já tem uma configuração Spring
Boot **MACC**, ela funciona com **Active profiles** em `debug` e o diretório
de trabalho na pasta `macc-backend`. O perfil lê as portas e as credenciais
do `../../.env` nessa pasta.

Para disparar um breakpoint em `IdentityController.branding`, chame
`GET http://127.0.0.1:18090/api/v1/public/branding`.

## Troca para produção

Pare a sessão local do IntelliJ ao trocar para produção. Use um perfil por vez. Os perfis usam o mesmo nome de container e volumes
distintos. Remova o container de debug e suba o perfil de produção:

```sh
docker compose --profile debug rm -sf debug
docker compose --profile production up -d --build --wait production
```

O volume de debug permanece disponível para a próxima execução. A porta
padrão da API de produção é `18091`. Configure a origem pública e o SMTP
real antes de publicar. Para voltar ao debug, remova o container do
serviço `production` com `docker compose --profile production rm -sf production`
e suba `debug` novamente.

## Dados fictícios para demonstração

Com o container de **debug** em execução e a conta `syntaxsoul` já cadastrada:

```sh
python3 scripts/seed-local-demo.py
```

O script preserva os registros existentes, salva um backup completo em
`.backups/before-demo-*.dump` e executa a carga em uma única transação.
Ele recusa containers que não sejam do serviço `debug` e recusa uma segunda
carga identificada pelo marcador `MACC-DEMO-2026-11`.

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
