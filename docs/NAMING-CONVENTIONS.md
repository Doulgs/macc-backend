# NAMING-CONVENTIONS.md — English-only technical naming

## 1. Regra obrigatória

Todos os identificadores técnicos novos devem ser em inglês, independentemente do idioma da tarefa. Comentários, logs técnicos e nomes de testes também em inglês. Textos exibidos ao usuário respeitam a localização da aplicação. Documentação pode estar em português conforme padrão da equipe.

| Elemento | Padrão | Exemplo |
|---|---|---|
| Package Java | minúsculas, sem hífen | `finance.dto.request` |
| Arquivo Java | PascalCase, nome do tipo público | `CreateSaleRequest.java` |
| Classe, interface, record, enum | PascalCase | `SaleRepository` |
| Método, campo, parâmetro | camelCase | `findByTenantAndId` |
| Constante, valor de enum | UPPER_SNAKE_CASE | `PENDING_PAYMENT` |
| Tabela SQL | snake_case, plural por padrão | `payment_methods` |
| Coluna SQL | snake_case | `created_at` |
| Constraint / índice | prefixo semântico + snake_case | `uq_sales_tenant_number` |
| URL REST | kebab-case, recursos no plural | `/payment-methods` |
| Path variable / JSON | camelCase, salvo contrato existente | `saleId` |
| Configuração YAML | convenção Spring/kebab-case | `app.security.token-ttl` |
| Variável de ambiente | UPPER_SNAKE_CASE | `DATABASE_URL` |
| Evento | domínio.ação | `sale.created` |
| Migration Flyway | V<version>__description.sql | `V12__create_sales.sql` |
| Documento | UPPER-KEBAB-CASE | `JAVA-CONVENTIONS.md` |
| Branch/commit | inglês; padrão do repositório | `refactor/finance-module` |

## 2. Semântica de classes

Use `Sale` para entidade, `SalesController` para recurso, `SaleRepository` para persistência, `SalesService` para casos de uso, `CreateSaleRequest`/`SaleResponse` para contratos e `SaleMapper` para conversão. Prefira nomes de caso de uso para serviços especializados, como `InvoiceService` ou `PaymentSettlementService`.

Não use `Modern`, `Custom`, `New`, `Advanced`, `Enhanced`, `V2` como adjetivos decorativos. Não crie `ServiceImpl` por padrão; prefira nome que expresse a implementação quando existir interface real, como `PostgresSaleRepository`.

Evite `BusinessRecords`, `CommonUtils`, `DataManager`, `processData` como novos agregadores genéricos. Identifique a responsabilidade antes de renomear os existentes. Não use sufixo `Entity` ou prefixo `I` por obrigação; siga uma convenção única no módulo.

## 3. Métodos e variáveis

- `find...`: resultado pode faltar; `get...`/`require...`: contrato definido para ausência, normalmente exceção quando obrigatório.
- `create`, `update`, `delete`, `cancel`, `approve`, `settle`: expressar ação real, não `execute` genérico sem contexto.
- `isActive`, `hasPermission`, `canAccess`: booleanos positivos. Não usar `flag`, `obj`, `data2` sem significado.
- `tenantId`, `companyId`, `accountId`, `userId`: não tratar como sinônimos. `tenant` e `tenant_owner` preservam a semântica do schema real.
- Teste: `shouldRejectAccessFromAnotherTenant` ou convenção Given/When/Then em inglês.
- Evite traduções literais que distorçam o vocabulário financeiro; mantenha glossário quando termos como invoice, quote, obligation, ledger e receivable forem ambíguos.

## 4. SQL e API

Índices: `idx_<table>_<columns>`; uniques: `uq_...`; foreign keys: `fk_...`; checks: `ck_...`. Respeite limite de identificadores do PostgreSQL e convenção existente. Migrations seguem ordem real, não renumerar arquivos aplicados.

Rotas representam recursos; preserve versões reais da API. Ações de domínio podem ser subrecursos quando necessário. Não invente `/api/v2` por convenção de nomes.

## 5. Compatibilidade e migração

- Nunca traduza nomes impostos por frameworks, bibliotecas, claims JWT, contratos de terceiros ou padrões como `application.yml`.
- Não renomeie rotas públicas, JSON, tabelas, colunas ou valores persistidos sem análise de consumidores e plano de compatibilidade aprovado.
- Renomear entidade/classe pode mudar nome JPQL ou mapeamento implícito; valide consultas, serialização, imports, configuração, migrations e testes.
- Não altere migration já aplicada. Alteração SQL de nome exige nova migration e estratégia de rollout compatível.
- Não confunda interface localizada com código em português. Valores fornecidos pelo usuário não devem ser traduzidos automaticamente.

## 6. Definition of Done

- [ ] Identificadores novos em inglês e casos corretos para Java/SQL/HTTP.
- [ ] Sem prefixos decorativos ou abreviações obscuras.
- [ ] Contratos externos preservados; renomeações verificadas em todos os consumidores.
- [ ] Testes e logs técnicos coerentes; documentação atualizada quando necessário.
