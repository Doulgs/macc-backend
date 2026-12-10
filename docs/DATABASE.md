# DATABASE.md — PostgreSQL, JPA and Flyway

## 1. Fonte de verdade

PostgreSQL e migrations Flyway representam o schema. Confirme DDL, constraints, índices, tipos, policies e o modelo real
de tenant antes de alterar código. A captura mostra `BaseEntity`, `SqlStore`, `BusinessRecords` e `CompanyRecords`, mas
não seu conteúdo. Não presuma que são entidades JPA, nem converta todo SQL existente para ORM.

## 2. BaseEntity e escopo

Adote uma `@MappedSuperclass` abstrata para atributos efetivamente comuns, alinhada ao padrão discutido de `id`,
`tenant`, `tenant_owner`, `created_at`, `updated_at`. Esse é um alvo para entidades de negócio tenant-scoped,
condicionado ao schema real. `tenant_owner` precisa ter significado confirmado (não presumir usuário, conta ou empresa).
Entidades globais de bootstrap, identity, referências públicas e controle de plataforma não devem receber um tenant
artificial; se necessário, separe base de auditoria/identidade de base tenant-scoped. Não altere a hierarquia atual sem
migration e revisão dos consumidores.

Exemplo apenas conceitual, assumindo UUID e colunas não nulas para entidade tenant-scoped; confirme tipos, estratégia de
ID e semântica antes de usar:

```java
@MappedSuperclass
@Getter
public abstract class BaseEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant", nullable = false, updatable = false)
    private UUID tenant;

    @Column(name = "tenant_owner", nullable = false)
    private UUID tenantOwner;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected BaseEntity() {
    }
}
```

O esboço não é uma classe completa: a criação deve exigir tenant/owner válidos, timestamps devem ser populados por uma
estratégia única (auditoria Spring Data, callbacks ou DB) e testados; atualizações via SQL/bulk não executam callbacks
JPA. Imutabilidade de tenant precisa também de validação e constraints; `updatable=false` não é segurança. Preserve
estratégia de geração e tipos atuais. `@MappedSuperclass` não cria tabela própria. Não adicione `@Version` global sem
verificar requisitos e schema; use nas entidades que exigem optimistic locking.

## 3. Entidades e relacionamentos

- `@Entity` + mapeamento claro; nomes SQL snake_case. Entidades não são DTOs.
- Prefira associações lazy quando adequado e fetch planejado por consulta; JPA pode tratar lazy em to-one como hint. Não
  depender de OSIV para serializar relações.
- `cascade` e `orphanRemoval` somente quando representam propriedade e ciclo de vida reais; não usar ALL
  indiscriminadamente. FK, NOT NULL, UNIQUE e CHECK no banco complementam validação da aplicação.
- Evite bidirecionalidade desnecessária. IDs de outros módulos em vez de grafo ORM cruzando fronteiras, quando adequado.
- Enums por nome ou código explícito e estável, não ordinal. Soft delete somente quando requisito; filtre leituras,
  defina uniqueness ativa e políticas de retenção. Não apagar histórico financeiro arbitrariamente.

## 4. Repositories e consultas tenant-safe

```java
public interface CustomerRepository extends JpaRepository<Customer, UUID> {
    Optional<Customer> findByIdAndTenant(UUID id, UUID tenant);

    Page<Customer> findAllByTenant(UUID tenant, Pageable pageable);
}
```

Exemplo esquemático: o campo `tenant` e o tipo UUID dependem da entidade real. Métodos herdados sem escopo, como
`findById`, `findAll`, `deleteById`, não devem ser chamados em fluxos tenant-scoped. Restrinja uso por
fachada/repository específico, testes e revisão; não presuma que a interface elimina métodos herdados. Para
update/delete bulk, inclua tenant no predicado e confira linhas afetadas; preserve invariantes, versões e auditoria.
Queries nativas, count, exports, joins, jobs e relatórios têm a mesma obrigação.

- SQL parametrizado via infraestrutura existente; não concatenar input. Whitelist para identificadores e ordenação.
- `SqlStore` pode continuar como infraestrutura técnica se for genérico e seguro; mova queries de domínio aos
  repositories/adapters proprietários. Não mantenha duas fontes de escrita concorrentes para a mesma regra de negócio.
- Em migração JDBC/JPA, verifique DataSource, transaction manager, flush, persistence context e atomicidade. SQL direto
  pode contornar cache, listeners e optimistic locking.

## 5. Constraints e integridade multi-tenant

Unicidade deve refletir o escopo real: por exemplo, `UNIQUE (tenant, number)` para número local ao tenant. Para impedir
referência cruzada, quando o modelo permitir, FK composta `(tenant, customer_id)` referencia chave única `(tenant, id)`
da tabela de destino. Exemplo hipotético; adicionar constraints após verificar dados existentes, nullability e índices.
Não substituir FK por checagem Java isolada. RLS opcional como defesa adicional; leia SECURITY antes de ativar.

## 6. Transações e concorrência

- Fronteira no service de caso de uso; rollback consistente. Uma transação por operação atômica, evitando I/O externo
  dentro de locks.
- Não confundir `readOnly` com bloqueio de escrita ou isolamento de tenant. Entenda nível de isolamento PostgreSQL
  efetivo e anomalias relevantes.
- Para saldo, numeração, estoque e liquidação, escolha `@Version`, update condicional atômico, lock pessimista ou nível
  de isolamento adequado conforme invariantes. Teste concorrência; retry limitado apenas quando seguro.
- Evite check-then-act sem constraint ou lock. Defina ordem de locks para reduzir deadlock. Bulk updates devem tratar
  versão, flush/clear e auditoria explicitamente.

## 7. Valores financeiros

- Use `BigDecimal` e `NUMERIC(p,s)` com precisão/escala definidas pelo domínio. Nunca `float`/`double` para valores
  monetários; moeda, arredondamento e escala devem ser explícitos. Use `compareTo` para igualdade numérica quando a
  escala não for semanticamente relevante.
- Reutilize `Money` existente após revisar seu contrato. Não mudar arredondamento, impostos, sinal contábil ou regras de
  Ledger sem autorização.
- Operações financeiras devem preservar invariantes e rastreabilidade. Se Ledger representar razão imutável, use
  estorno/lançamento compensatório conforme modelo existente, não alteração retroativa silenciosa. Não presumir
  contabilidade de partidas dobradas pela classe `Ledger`.
- Teste limites, valores negativos, zero, arredondamento, repetição, cancelamento e concorrência.

## 8. Flyway

Migrations em `../src/main/resources/db/migration` ou localização configurada. Use sequência já adotada, exemplo
`V12__create_sales.sql`. Uma migration aplicada não deve ser alterada, renomeada ou removida. Nova alteração exige
versão nova.

- Flyway controla schema; `spring.jpa.hibernate.ddl-auto=validate` é alvo recomendado quando compatível, não mudar
  config sem verificar inicialização. Nunca `update`, `create` ou `create-drop` em produção.
- Use expand/contract para renomeações e mudanças breaking: adicionar estrutura compatível, migrar/backfill com
  controle, validar, mudar consumidores e só depois remover legado com aprovação.
- Planeje locks, volume, transações e rollback operacional; `CREATE INDEX CONCURRENTLY` exige execução fora de bloco
  transacional e configuração compatível com Flyway. Não copie comando isolado sem validar mecanismo de migration.
- Não use clean, repair, baseline, drop ou truncate em ambiente compartilhado sem autorização explícita. Backup e
  estratégia de recuperação devem existir para operações de risco.
- Teste banco vazio e upgrade de versão anterior representativa, sem dados sensíveis. Não mascarar checksum inválido.

## 9. Índices e observação

Índices correspondem a filtros, joins e sort reais; para query por tenant + data, avaliar índice composto com tenant
como primeira coluna. Não indexar tudo. Validar com plano e volumes representativos; `EXPLAIN ANALYZE` executa a
instrução, não usar para escrita em produção. Conferir índices de FKs, seletividade, custo de escrita, bloat e
estatísticas. Leia PERFORMANCE.

# Escopo e RLS

`tenant` é a conta, `tenant_owner` é a marca e `workspace_id` é o workspace. Uma
conta tem várias empresas. Uma pessoa tem um registro de usuário por conta,
um vínculo em `accounts_users` e vínculos específicos em `workspace_members`.
Ser administrador em uma empresa não concede acesso a empresas irmãs.

O runtime `hourtech-app` não é dono das tabelas e não possui `BYPASSRLS`.
Consultas operacionais dependem de `app.tenant_id`, `app.tenant_owner_id` e
`app.workspace_id`, configurados com escopo local à transação. Vínculos e
objetos de negócio usam FKs compostas para impedir referências cruzadas.

A credencial de migrations é separada. Funções específicas de catálogo,
provisionamento e enumeração de trabalhos executam com privilégios do dono,
têm caminhos de busca fixos e execução revogada do papel `PUBLIC`. Workers
voltam à credencial e ao escopo operacionais antes de tratar dados de negócio.

```mermaid
erDiagram
    WHITELABELS ||--o{ ACCOUNTS: marca
    ACCOUNTS ||--o{ WORKSPACES: workspaces
    ACCOUNTS ||--o{ ACCOUNTS_USERS: membros
    USERS ||--o{ ACCOUNTS_USERS: vinculo
    USERS ||--o{ WORKSPACE_MEMBERS: acesso
    WORKSPACES ||--o{ WORKSPACE_MEMBERS: equipe
    WORKSPACES ||--o{ FINANCIAL_TRANSACTIONS: caixa
    FINANCIAL_TRANSACTIONS ||--o{ FINANCIAL_MOVEMENTS: movimentos
    WORKSPACES ||--o{ BUDGETS: orcamentos
    WORKSPACES ||--o{ SALES: vendas
    WORKSPACES ||--o{ WORKFLOWS: automacoes
```

## 10. Definition of Done

- [ ] Schema versionado e migrations testadas, sem edição de arquivo aplicado.
- [ ] BaseEntity/IDs/auditoria coerentes com schema e tipo de entidade.
- [ ] Todas as operações privadas escopadas; constraints impedem inconsistências relevantes.
- [ ] Transações e concorrência testadas; precisão financeira preservada.
- [ ] Queries paginadas e índices justificados; nenhuma alteração destrutiva não autorizada.

Referências: https://docs.spring.io/spring-data/jpa/reference/ ; https://docs.spring.io/spring-boot/how-to/data-initialization.html ; https://www.postgresql.org/docs/current/ ; https://documentation.red-gate.com/fd

A credencial fica em `users`, com e-mail normalizado único. `accounts_users` vincula o usuário a cada conta e `workspace_members` define os papéis por workspace. Os tokens de recuperação e verificação ficam em colunas de `users`, armazenados como hash com expiração. A API usa UUIDv7 em hexadecimal maiúsculo de 32 caracteres. O PostgreSQL usa o tipo nativo `uuid`.
