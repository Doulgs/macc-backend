# Backup e restauração

Mantenha backups criptografados e retenção documentada no PostgreSQL de produção.
Habilite recuperação pontual com WAL quando o provedor oferecer suporte. Faça
dump lógico em formato customizado para restauração independente quando aplicável.
Guarde segredos de aplicação e chave de criptografia do outbox separadamente.

Para restaurar, crie um banco PostgreSQL isolado com o mesmo major, recrie os
papéis e restaure o backup com a credencial de operações. Verifique a versão
Flyway antes de iniciar a aplicação e deixe o SMTP desativado no ambiente de
restauração. Confira quantidade de contas e empresas, reconcilie saldos por
movimentos e valide permissões do runtime com uma conta autorizada.
Registre o ponto restaurado e o tempo necessário antes de promover o ambiente.
