# HourTech: o que você precisa fazer para lançar

Atualizado em 23/12/2026. O código está pronto; o que falta depende de contas, decisões e documentos seus.
Os valores vão em `.env.production`, no servidor. Nunca coloque chaves no Git, em chat ou em e-mail.

## 1. Ordem sugerida

| # | Passo | Necessário para lançar? |
|---|---|---|
| 1 | Servidor, domínio e `production.sh init` | Sim |
| 2 | Dados legais e revisão dos termos | Sim |
| 3 | E-mail (SMTP) | Sim |
| 4 | Stripe | Sim |
| 5 | Backup fora do servidor | Sim |
| 6 | Provedor da Hour.IA | Para vender a Hour.IA |
| 7 | Armazenamento de arquivos | Recomendado: imagens de produtos e fotos do WhatsApp |
| 8 | Google | Opcional |
| 9 | Meta e WhatsApp | Opcional. Comece cedo: depende de aprovação da Meta |

Comece hoje por 2, 4 e 9, que dependem de análise de terceiros.

## 2. Testar no seu computador agora

1. Em `Mirach`, rode `pnpm install`.
2. Reinicie a API na IDE com o perfil `debug`. Ela aplica as migrações do banco até a V28.
3. Para ligar a Hour.IA, crie uma chave (seção 8) e coloque em `Almach/.env`: `ASSISTANT_ANTHROPIC_KEY=...`.

## 3. Servidor e domínio

- Um servidor Linux com Docker, com os dois repositórios lado a lado.
- Um domínio, por exemplo `app.seudominio.com.br`, com registro DNS tipo A para o IP do servidor.
- Portas 80 e 443 abertas. O certificado HTTPS é automático.

```sh
scripts/production.sh init app.seudominio.com.br seu-email@seudominio.com.br
scripts/production.sh check
scripts/production.sh up
```

`init` gera os segredos internos (banco, tokens, Centrifugo, cifra). `check` lista o que falta, sem mostrar valores.
Guarde uma cópia de `.env.production` e da pasta `.secrets` em um cofre de senhas. **Se `ALMACH_SECRETS_KEY` se perder,
todos os clientes terão de reconectar WhatsApp e chaves de IA.**

Depois do primeiro acesso ao console da plataforma, apague `PLATFORM_BOOTSTRAP_PASSWORD`.

## 4. Dados legais

| Variável | O que colocar |
|---|---|
| `LEGAL_NAME` | Razão social ou seu nome |
| `LEGAL_DOCUMENT` | CNPJ ou CPF |
| `LEGAL_ADDRESS` | Endereço completo |
| `LEGAL_EMAIL` | E-mail que recebe pedidos sobre dados pessoais |

- [ ] Peça a um advogado para revisar `/termos` e `/privacidade`. O texto é um ponto de partida, não um parecer.
- [ ] Confirme com o contador a emissão da **sua** nota de serviço para os assinantes. O sistema não emite notas.

## 5. E-mail

Contrate um serviço de envio com SMTP e autentique o domínio (SPF, DKIM e DMARC), ou as mensagens caem em spam.
Preencha `SMTP_HOST`, `SMTP_PORT`, `SMTP_USER`, `SMTP_PASSWORD` e `SMTP_FROM`.
Sem e-mail, contas novas não são confirmadas e ficam só com leitura.

- [ ] Teste: criar conta, confirmar e-mail, recuperar senha e convidar uma pessoa.

## 6. Stripe

1. Crie a conta em [dashboard.stripe.com](https://dashboard.stripe.com) e ative os pagamentos, com dados da empresa e conta bancária.
2. Comece no modo de teste. Copie a chave secreta para `STRIPE_SECRET_KEY`.
3. Crie um webhook para `https://SEU-DOMINIO/api/webhooks/stripe` com os eventos:
   `checkout.session.completed`, `customer.subscription.created`, `customer.subscription.updated`,
   `customer.subscription.deleted`, `customer.subscription.paused` e `customer.subscription.resumed`.
4. Copie o segredo do webhook (`whsec_...`) para `STRIPE_WEBHOOK_SECRET`.
5. Salve a configuração do **portal do cliente**: troca de cartão, faturas e cancelamento. Deixe a troca de plano **desligada**.
6. Teste uma assinatura completa. Só então troque as duas chaves pelas do modo real.

Não crie produtos nem preços: o sistema cria.

**Decida os valores.** Estão na tabela `plans`:

| Plano | Preço por mês | Empresas | Usuários | Créditos da Hour.IA |
|---|---|---|---|---|
| Essencial | R$ 59 | 1 | 3 | 2.000 |
| Profissional | R$ 149 | 3 | 10 | 6.000 |
| Empresa | R$ 349 | 10 | 30 | 15.000 |

Mudar o preço vale para assinaturas novas; quem já assina mantém o antigo. O teste dura 7 dias e não pede cartão.
Fontes de terceiros citam 3,99% + R$ 0,39 por cartão nacional na Stripe. **Confirme na sua conta**, junto com a tarifa de
assinaturas e o prazo de repasse: [stripe.com/br/pricing](https://stripe.com/br/pricing).

## 7. Backup

1. No seu computador, rode `age-keygen -o hourtech-backup.key`. Guarde o arquivo em **dois** lugares seguros.
2. Coloque só a chave pública (`age1...`) em `BACKUP_AGE_RECIPIENT`.
3. Crie um bucket privado S3 compatível, em conta ou chave diferente da usada nas imagens, e preencha `BACKUP_S3_*`.

- [ ] Restaure um backup em um banco de teste antes de receber o primeiro cliente. O comando está no `README.md`.

## 8. Hour.IA

Preencha ao menos uma chave. Você paga o provedor; os créditos do plano limitam o gasto de cada cliente.

| Variável | Onde criar |
|---|---|
| `ASSISTANT_ANTHROPIC_KEY` | [platform.claude.com](https://platform.claude.com/settings/keys) |
| `ASSISTANT_OPENAI_KEY` | [platform.openai.com](https://platform.openai.com/api-keys) |
| `ASSISTANT_GEMINI_KEY` | [aistudio.google.com](https://aistudio.google.com/apikey) |
| `ASSISTANT_DEEPSEEK_KEY` | [platform.deepseek.com](https://platform.deepseek.com/api_keys) |

Defina também um **limite de gasto mensal no painel de cada provedor**.

**Como funciona o crédito:** 1 crédito = US$ 0,001 de custo no provedor. A cota de 2.000 créditos custa no máximo cerca de
US$ 2 por mês para você. Com chave própria do cliente, cada resposta consome 2 créditos fixos e você não paga o provedor.

**Decida o modelo inicial** (`ASSISTANT_DEFAULT_MODEL`). Estimativa por pergunta que consulta o sistema, calculada pelo
tamanho real do pedido e pela tabela de preços, ainda não medida com um provedor real:

| Modelo | Créditos por pergunta | Perguntas no Essencial |
|---|---|---|
| `claude-opus-5-6` (atual) | 20 a 90 | 20 a 100 |
| `claude-sonnet-5-6` | 10 a 45 | 45 a 200 |
| `claude-haiku-5-5` | 2 a 4 | 500 a 1.000 |

O maior valor é o da primeira pergunta depois de alguns minutos parado; as seguintes aproveitam o cache.
O teste grátis dá 300 créditos (`ASSISTANT_TRIAL_CREDITS`): no Opus, são poucas perguntas. Para o teste render mais, use o
Haiku ou o Sonnet como modelo inicial, ou aumente essa cota.

- [ ] Faça 20 perguntas reais, veja o extrato em Configurações, Hour.IA, e ajuste cota ou modelo.
- [ ] O Claude Opus 5.6 guarda as conversas por 30 dias no provedor. Verifique se isso serve para seus clientes.
- [ ] Revise os preços em `ai_models` a cada trimestre.

## 9. Armazenamento de arquivos

Bucket **privado** S3 compatível, como o Backblaze B2. Preencha `STORAGE_ENDPOINT`, `STORAGE_REGION`, `STORAGE_BUCKET`,
`STORAGE_ACCESS_KEY_ID` e `STORAGE_SECRET_ACCESS_KEY`. Sem ele, produtos ficam sem imagem e as fotos do WhatsApp somem
depois de 7 dias.

## 10. Entrar com o Google

1. No [Google Cloud](https://console.cloud.google.com/auth/clients), configure a tela de consentimento como externa, com os
   escopos `openid`, `email` e `profile` e os endereços `/termos` e `/privacidade`.
2. Crie um cliente OAuth do tipo **Aplicativo da Web**.
3. URI de redirecionamento: `https://SEU-DOMINIO/api/auth/google/callback`. Para testes locais, cadastre também
   `http://localhost:3000/api/auth/google/callback`.
4. Preencha `GOOGLE_CLIENT_ID` e `GOOGLE_CLIENT_SECRET` e **publique** o aplicativo no painel.

## 11. Meta e WhatsApp

**Para o seu próprio número**

1. Crie um portfólio de negócios e faça a **verificação da empresa** na Meta.
2. Em [developers.facebook.com](https://developers.facebook.com/apps), crie um app do tipo Empresa e adicione o WhatsApp.
3. Preencha `META_APP_ID` e `META_APP_SECRET`. O `init` já gerou `META_VERIFY_TOKEN`.
4. Configure o webhook `https://SEU-DOMINIO/api/webhooks/meta` com esse token e assine `messages`, `smb_message_echoes` e `history`.
5. Publique o app. Em desenvolvimento, só chegam avisos de teste.
6. Crie um usuário do sistema com token permanente (`whatsapp_business_messaging` e `whatsapp_business_management`) e conecte em
   Comunicação, Canais, **Conectar com token**.

**Para seus clientes conectarem os números deles**

7. Peça a aprovação como **Tech Provider**, com acesso avançado às duas permissões. A Meta analisa e pode pedir vídeo de uso.
8. Crie a configuração do Embedded Signup e preencha `META_SIGNUP_CONFIGURATION_ID`.

**Custos:** a Meta cobra direto de quem é dono do número, que precisa cadastrar uma forma de pagamento no Gerenciador do
WhatsApp. Cada número tem 1.000 mensagens de atendimento grátis por mês. Uma fonte de terceiros, de julho de 2026, cita
R$ 0,32 por mensagem de marketing e R$ 0,035 por mensagem de utilidade. Confirme na
[tabela da Meta](https://developers.facebook.com/documentation/business-messaging/whatsapp/pricing).

## 12. Antes de abrir para clientes

- [ ] `scripts/production.sh check` termina sem erros.
- [ ] Conta criada, e-mail confirmado e plano assinado com cartão real, seguido de cancelamento.
- [ ] Venda no PDV, recebimento e relatório conferidos com dados seus.
- [ ] Hour.IA: uma consulta, uma ação aprovada e uma recusada.
- [ ] WhatsApp: uma mensagem recebida e outra enviada.
- [ ] Uso em um iPhone e em um Android físicos.
- [ ] Backup restaurado em teste.
- [ ] Alguém recebe aviso se o site cair. Monitore `https://SEU-DOMINIO/api/health`.

## 13. O que ainda não existe

- Emissão de nota fiscal. O cadastro da empresa já está preparado.
- Funil comercial: a tela é só uma prévia, sem gravar dados.
- Busca por significado (embeddings) na Hour.IA. A estrutura já permite adicionar com pgvector, inclusive no Neon.
- Compra avulsa de créditos. Hoje a cota só aumenta com um plano maior.
- A Hour.IA não envia nem importa arquivos, não paga planos e não mexe em senhas ou chaves.
