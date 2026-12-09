# Plataforma HourTech

O console em `/plataforma` administra marcas, domínios, estado das contas e concessões de recursos. Usa a conta técnica `almach-platform` e não lista empresas nem dados financeiros de clientes.

## Primeiro acesso

1. Gere um segredo aleatório de pelo menos 20 bytes em Base32 para um autenticador TOTP de seis dígitos, período de 30 segundos e HMAC-SHA1. Cadastre-o no autenticador do operador.
2. Injete `PLATFORM_ADMIN_EMAIL`, `PLATFORM_ADMIN_TOTP_SECRET` e `PLATFORM_BOOTSTRAP_PASSWORD` como segredos do serviço. A senha deve ter de 16 a 72 bytes. A primeira inicialização cria o proprietário técnico; o bootstrap não troca uma senha existente.
3. Remova `PLATFORM_BOOTSTRAP_PASSWORD` do ambiente após o provisionamento. Mantenha e-mail e segredo TOTP enquanto o console estiver habilitado.
4. No frontend HourTech, entre com o workspace `almach-platform`. Digite o código TOTP para desbloquear o console por dez minutos. O código aceito não pode ser reutilizado. A concessão fica na memória do navegador e só vale para a família da sessão autenticada.

Rotacione senhas e segredo TOTP usando o gerenciador de segredos e o fluxo de recuperação de senha. A ausência de `PLATFORM_ADMIN_TOTP_SECRET` desativa o desbloqueio do console.

## Nova marca

Cadastre a marca e o domínio. Publique o registro TXT mostrado pelo console em `_almach.<hostname>`, aguarde a propagação e clique em **Verificar DNS**. Configure TLS e o proxy para o hostname verificado. Use o mesmo artefato do frontend e cadastre a origem HTTPS da marca em `APP_ALLOWED_ORIGINS`. Configure o mesmo `BACKEND_BFF_SECRET` no frontend e no backend. O backend só aceita o host encaminhado por um BFF com o segredo correto e resolve o branding de domínios verificados.

Configure o SMTP antes de habilitar verificação obrigatória de e-mail. Em produção, configure `FRONTEND_URL` com o endereço público do produto; a origem padrão recebe links de recuperação e convite da HourTech; marcas em domínios verificados recebem links no próprio domínio.

## Automações e relatórios

- A edição salva o rascunho. Publicar cria uma versão imutável. O worker lê a versão publicada e executa apenas ações conhecidas no escopo da empresa. Pausar impede novas execuções.
- Os gatilhos de envio de orçamento e confirmação de despesa são registrados na transação de origem. Para contas a pagar, o worker usa o calendário da empresa. Ele deduplica por versão e evento; quando falta destinatário, tenta novamente antes de marcar falha no histórico.
- Os avisos aparecem nas notificações dos membros ativos que têm o papel aplicável na empresa. Solicitar aprovação cria um aviso para administradores; a aprovação segue as permissões e os comandos do próprio módulo de negócio.
- Dashboard e relatórios calculam caixa a partir de movimentos, respeitam o fuso da empresa e excluem transferências e saldos de abertura das receitas e despesas. Estornos diminuem o valor da classe original no dia do estorno. Saldos de obrigações em aberto refletem a posição atual. Exportação CSV síncrona é autorizada e auditada.
