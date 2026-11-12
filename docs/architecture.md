# Arquitetura

A API é um monólito Spring Boot. Identidade e workspaces resolvem sessão, marca,
conta, empresa e permissões antes de consultar os módulos de negócio. Financeiro,
orçamento, comercial, relatórios e automações usam a mesma transação PostgreSQL
e não usam cache global de autorização.

As migrations Flyway definem esquema e constraints. Os registros JPA herdados
de `BaseEntity` validam as cinco colunas comuns; comandos de domínio e agregações
usam SQL parametrizado para manter o escopo e as invariantes explícitos.

O frontend opera pelo BFF do Next.js. Cookies de sessão são HttpOnly e chaves de
cache de dados incluem a conta e a empresa ativa. O backend valida o workspace
em cada requisição, independentemente da interface.

- [Escopo e isolamento](database/tenant-and-rls.md)
- [Sessão e papéis](security/auth-and-rbac.md)
- [Movimentos e relatórios](finance/accounting-semantics.md)
- [Ambiente local](ambiente-local.md)
- [Console da plataforma](operacao-da-plataforma.md)
- [Backup e restauração](runbooks/backup-restore.md)
