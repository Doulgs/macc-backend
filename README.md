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

### Passo a passo do lançamento

No servidor, com os dois repositórios lado a lado:

```sh
scripts/production.sh init app.exemplo.com.br operador@exemplo.com.br
# Preencha em .env.production: SMTP, Stripe, dados legais e backup.
scripts/production.sh check
scripts/production.sh up
```

`init` cria `.env.production` e as chaves JWT com segredos aleatórios e nunca
substitui o que já existe. `check` aponta o que falta sem mostrar valores.
`up` só sobe os serviços depois de um `check` sem erros.

### Backup

O perfil `production` grava um backup diário em `.backups/production`, com
retenção de `BACKUP_RETENTION_DAYS`. Com `BACKUP_S3_BUCKET`, uma cópia
criptografada com `age` vai para outro local. O container fica `unhealthy`
após 26 horas sem um backup completo.

Gere o par de chaves **no seu computador**, com `age-keygen -o hourtech-backup.key`.
Coloque só a chave pública em `BACKUP_AGE_RECIPIENT`. Sem a chave privada, as
cópias externas não podem ser abertas: guarde-a em dois lugares seguros.

```sh
# Backup imediato
docker compose --env-file .env.production --profile production run --rm backup once
# Teste de restauração em um banco novo, sem tocar no banco em uso
docker compose --env-file .env.production --profile production run --rm \
  --entrypoint restore.sh backup /backups/<arquivo>.dump restauracao_teste
```

A API não inicia em produção sem `BACKEND_BFF_SECRET` ou com um
`PRODUCTION_FRONTEND_URL` público sem HTTPS. Sem SMTP, ela inicia e registra um
aviso: contas novas não conseguem confirmar o e-mail e ficam só com leitura.

Veja também [Operação da plataforma](docs/memory/platform-operation.md) e
[Dados e segurança](docs/database/tenant-and-rls.md). Antes de receber
dados de clientes, configure backups criptografados e verifique uma
restauração em ambiente isolado.

## Tempo real (Centrifugo)

Conversas e vendas chegam às telas abertas pelo Centrifugo, em dois canais por empresa: `messages:<empresa>` e
`sales:<empresa>`. A API publica depois que a transação termina, com uma chave de idempotência por mudança. O acesso
usa tokens de 10 minutos, emitidos em `GET /api/v1/realtime` conforme as permissões da pessoa.

No desenvolvimento, `docker compose --profile debug up -d` sobe o Centrifugo com chaves locais, que a API em modo
debug já conhece. O navegador usa a porta `18080` e a API publica na porta `18000`, aberta só para este computador.

Na produção, `scripts/production.sh` gera `REALTIME_API_KEY` e `REALTIME_TOKEN_SECRET`. O proxy publica apenas
`/connection/websocket`. Domínios de marcas parceiras entram em `REALTIME_EXTRA_ORIGINS`. Se o Centrifugo parar, o
sistema continua funcionando e as telas consultam a API de tempos em tempos.

## WhatsApp Business (Comunicação)

A central de conversas usa a API oficial da Meta (Cloud API). Sem `META_APP_ID`, a tela explica que o canal não foi configurado.

### Ligar o sistema à Meta

1. Em [developers.facebook.com](https://developers.facebook.com/apps), crie um app do tipo **Empresa** e adicione o produto **WhatsApp**.
2. Copie o ID e a chave secreta do app para `META_APP_ID` e `META_APP_SECRET`. Defina `META_VERIFY_TOKEN` com um texto aleatório e `ALMACH_SECRETS_KEY` com `openssl rand -base64 32`.
3. Reinicie a API. Em **WhatsApp > Configuração**, use a URL `https://<PUBLIC_DOMAIN>/api/webhooks/meta` e o mesmo token de verificação.
4. Assine os campos `messages`, `smb_message_echoes` e `history`. Os dois últimos espelham o aplicativo WhatsApp Business do celular.
5. Publique o app. Enquanto ele estiver em desenvolvimento, a Meta só entrega avisos de teste.

### Conectar o seu próprio número

Crie um usuário do sistema no Gerenciador de Negócios, dê acesso ao app e à conta do WhatsApp e gere um token permanente com `whatsapp_business_messaging` e `whatsapp_business_management`. No HourTech, abra **Comunicação > Canais > Conectar com token** e informe o token, o ID da conta e o ID do telefone.

### Permitir que cada cliente conecte o número dele

A conexão guiada (Embedded Signup v4) exige que a empresa seja verificada e aprovada como **Tech Provider**, com acesso avançado às duas permissões acima. Depois da aprovação:

1. Em **Login do Facebook para Empresas > Configurações**, crie uma configuração do tipo WhatsApp Embedded Signup e copie o ID para `META_SIGNUP_CONFIGURATION_ID`.
2. Cadastre `https://<PUBLIC_DOMAIN>/` nos domínios permitidos e nas URIs de redirecionamento.

### Regras que o sistema aplica

- O token de cada número fica cifrado no banco e é apagado ao desconectar. Um número atende uma única empresa por vez.
- Mensagem livre só dentro de 24 horas da última mensagem do cliente. Fora disso, só modelo aprovado pela Meta.
- Cada aviso da Meta é gravado antes de ser processado e repetido em caso de erro. Avisos duplicados ou fora de ordem não criam mensagens repetidas.
- Se a Meta não responde a um envio, a mensagem fica como não confirmada e nunca é reenviada sozinha.
- A Meta apaga os arquivos recebidos em 7 dias. Com `STORAGE_*`, uma cópia de até 16 MB vai para o armazenamento privado.
- A Meta cobra as mensagens diretamente da empresa dona do número, com as primeiras 1.000 respostas do mês gratuitas por número. O HourTech não repassa nem soma esse custo.

## Hour.IA

A assistente conversa e age pela própria API, com o acesso de quem está conversando. Cada habilidade é uma operação de
[`docs/openapi.yaml`](docs/openapi.yaml), escolhida e descrita em `src/main/resources/assistant/tools.json`. Para criar
uma habilidade, documente a operação no contrato e acrescente uma linha nesse arquivo. Ações com `confirm` esperam a
aprovação da pessoa em um cartão, montado com os dados gravados.

- **Chaves da plataforma:** `ASSISTANT_ANTHROPIC_KEY`, `ASSISTANT_OPENAI_KEY`, `ASSISTANT_GEMINI_KEY` e
  `ASSISTANT_DEEPSEEK_KEY`. Você paga o provedor e os créditos do plano limitam o uso.
- **Chave da empresa:** conectada em Configurações, Hour.IA, cifrada com `ALMACH_SECRETS_KEY`. Também aceita OpenRouter.
  Cada resposta custa 2 créditos fixos.
- **Créditos:** 1 crédito equivale a US$ 0,001 de custo. `plans.monthly_credits` define a cota mensal, `ai_models` os
  modelos e preços, `credit_entries` cada movimento e `credit_balances` o saldo. A cota renova no dia 1º e não acumula.
- **Contexto:** as últimas 20 interações da conversa. Conversas são privadas de cada pessoa, inclusive no banco (RLS).
- **Fora do alcance dela:** senhas, chaves, tokens, pagamento de plano, envio e importação de arquivos.
- **Embeddings no futuro:** cada mensagem é texto simples com id próprio. Uma tabela à parte com `vector` (pgvector, no
  Neon ou neste banco) pode referenciar esse id sem mudar o que existe.

Confira os preços de `ai_models` a cada trimestre: os provedores mudam valores e aposentam modelos.

## Entrar com o Google

A opção aparece sozinha quando `GOOGLE_CLIENT_ID` e `GOOGLE_CLIENT_SECRET` estão preenchidos.

1. No [Google Cloud Console](https://console.cloud.google.com/auth/clients), configure a tela de consentimento como externa, com os escopos `openid`, `email` e `profile`, e informe os endereços `/termos` e `/privacidade`.
2. Crie um cliente OAuth do tipo **Aplicativo da Web**.
3. Em URIs de redirecionamento, cadastre `https://<PUBLIC_DOMAIN>/api/auth/google/callback`. Para testar no computador, cadastre também `http://localhost:3000/api/auth/google/callback`. Cada marca parceira precisa do endereço do seu domínio.
4. Copie o ID e a chave secreta para o `.env` e reinicie a API.

Uma conta criada com senha só é ligada ao Google se o e-mail já estiver confirmado e o Google responder por ele (Gmail ou Google Workspace). Nos demais casos, a pessoa entra com a senha.

## Cobrança das assinaturas

A cobrança usa a Stripe, no cartão. Sem `STRIPE_SECRET_KEY`, ela fica desligada: contas novas nascem isentas e nenhuma conta é limitada.

1. Na Stripe, crie um webhook para `https://<PUBLIC_DOMAIN>/api/webhooks/stripe` com os eventos `checkout.session.completed` e `customer.subscription.created`, `updated`, `deleted`, `paused` e `resumed`.
2. Salve a configuração do portal do cliente, com troca de cartão, faturas e cancelamento. Deixe a troca de plano desligada: ela é feita no sistema, que confere os limites de uso.
3. Preencha `STRIPE_SECRET_KEY` e `STRIPE_WEBHOOK_SECRET`. Teste primeiro com a chave `sk_test_`.

Regras:

- Conta nova da marca HourTech recebe 7 dias no plano Empresa, sem cartão. Contas de marcas parceiras e as criadas antes da cobrança são isentas (`EXEMPT`).
- Teste terminado, pagamento pendente ou assinatura encerrada deixam a conta somente leitura (`402 SUBSCRIPTION_REQUIRED`) e param as automações. Pagar, revogar acessos e excluir empresas continuam liberados.
- O dono da conta, com e-mail confirmado, recebe um aviso dois dias antes do fim do teste e outro quando ele termina.
- No console, o operador pode isentar uma conta ou retomar a cobrança. Ao retomar, a conta ganha um novo período de teste.
- O plano define funções e limites. `account_features` continua sendo o controle do operador: pode desligar uma função, e um limite definido no console prevalece sobre o do plano.
- Preços e limites ficam em `plans`. Um preço alterado vale para novas assinaturas e trocas de plano; quem já assina mantém o valor antigo.
- O webhook só avisa que algo mudou. O estado é sempre lido da Stripe com a linha da assinatura bloqueada, então eventos repetidos ou fora de ordem não causam erro.
