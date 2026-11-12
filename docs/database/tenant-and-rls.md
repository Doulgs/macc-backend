# Escopo e RLS

`tenant` é a conta, `tenant_owner` é a marca e `company_id` é a empresa. Uma
conta tem várias empresas. Uma pessoa tem um registro de usuário por conta,
um vínculo em `accounts_users` e vínculos específicos em `users_companies`.
Ser administrador em uma empresa não concede acesso a empresas irmãs.

O runtime `finance_app` não é dono das tabelas e não possui `BYPASSRLS`.
Consultas operacionais dependem de `app.tenant_id`, `app.tenant_owner_id` e
`app.company_id`, configurados com escopo local à transação. Vínculos e
objetos de negócio usam FKs compostas para impedir referências cruzadas.

A credencial de migrations é separada. Funções específicas de catálogo,
provisionamento e enumeração de trabalhos executam com privilégios do dono,
têm caminhos de busca fixos e execução revogada do papel `PUBLIC`. Workers
voltam à credencial e ao escopo operacionais antes de tratar dados de negócio.

```mermaid
erDiagram
  WHITELABELS ||--o{ ACCOUNTS : marca
  ACCOUNTS ||--o{ COMPANIES : workspaces
  ACCOUNTS ||--o{ ACCOUNTS_USERS : membros
  USERS ||--o{ ACCOUNTS_USERS : vinculo
  USERS ||--o{ USERS_COMPANIES : acesso
  COMPANIES ||--o{ USERS_COMPANIES : equipe
  COMPANIES ||--o{ FINANCIAL_TRANSACTIONS : caixa
  FINANCIAL_TRANSACTIONS ||--o{ FINANCIAL_MOVEMENTS : movimentos
  COMPANIES ||--o{ BUDGETS : orcamentos
  COMPANIES ||--o{ SALES : vendas
  COMPANIES ||--o{ WORKFLOWS : automacoes
```
