# PLANO_BACKEND — Plataforma SaaS de Gestão Financeira, Orçamentos e Vendas

> **Status:** plano técnico de implementação | **Idioma:** pt-BR | **Versão:** 1.0 | **Data:** 11/11/2026  
> **Stack:** Java (recomendação: JDK 25 LTS) + Spring Boot 4.x + Gradle + Lombok + Flyway + Spring AOP + Spring Security + DTOs + Spring Data JPA/Jakarta Persistence + PostgreSQL + Docker.  
> **Documento complementar:** `plano_frontend.md`. Este documento define as invariantes de dados e os contratos que o frontend consumirá.

---

## 1. Objetivo, escopo e decisões arquiteturais

Construir um **backend REST para SaaS B2B multi-tenant e white-label** que suporte: criação de contas e empresas; acesso por usuários e permissões; contas financeiras; receitas, despesas e transferências; contas a pagar/receber; orçamentos; catálogo, clientes e vendas; relatórios; e, numa fase posterior, automações e administração da plataforma.

### 1.1 Princípios não negociáveis

1. **Monólito modular** com separação por domínio; não começar com microserviços.
2. **Banco PostgreSQL compartilhado**, dados de negócio separados por `tenant` e `tenant_owner`.
3. **UUID versão 7** em todos os registros de negócio, incluindo vínculos e tabelas auxiliares.
4. Todas as tabelas de negócio persistidas herdam um `abstract @MappedSuperclass BaseEntity`, com `id`, `tenant`, `tenant_owner`, `created_at`, `updated_at`.
5. Cadastro inicial cria registros em `accounts`, `users`, `companies` e associações aplicáveis **de modo atômico**.
6. `accounts.role` obrigatório com `ADMIN` ou `USER`, mas autorização efetiva reside nos vínculos de usuário e regras de recursos.
7. API nunca aceita `tenant`, `tenant_owner` ou timestamps de autoria provenientes do cliente.
8. Movimentos financeiros confirmados são auditáveis; exclusão/correção usa estorno, não atualização silenciosa de saldo.
9. Flyway é a fonte do esquema; `hibernate.ddl-auto=validate` fora de protótipos descartáveis.
10. Toda consulta, escrita, relatório e exportação valida tenant, white-label, empresa e permissão.

### 1.2 Decisões fixadas para este projeto

| Questão | Decisão | Justificativa |
|---|---|---|
| Tenant | `accounts.id` | cada account é unidade de isolamento |
| Proprietário do tenant | `whitelabels.id`, armazenado em `tenant_owner` | operador/marca que detém aquela conta |
| Identidade de usuário | registro `users` **por tenant** no MVP | evita perfil global com tenant ambíguo |
| Relação account-user | entidade `accounts_users` | membership explícito com papéis |
| Relação user-company | entidade `users_companies` | granularidade por empresa |
| `accounts.role` | enum `ADMIN/USER` | exigência preservada; representa classificação/perfil da própria conta, **não** substitui membership |
| Empresa inicial | uma `companies` para cada novo cadastro | onboarding simples |
| Feature flags | catálogo `features` + habilitações `account_features` | separar definição de concessão |
| Moeda | BRL no MVP, código ISO 4217 no esquema | permite expansão futura |
| Precisão | `BigDecimal` e `numeric(19,4)` para valores | sem `double`/`float` em dinheiro |
| Autenticação | Spring Security, access JWT curto e refresh rotativo | segurança e integração BFF |
| Consultas financeiras | agregações SQL no servidor | consistência e desempenho |
| Automação | definição no backend, execução por worker controlado | browser não executa regras de negócio |

### 1.3 Limite do MVP

Não desenvolver emissão fiscal NF-e/NFS-e, Open Finance, gateway de pagamento, contabilidade completa, ERP de estoque, faturamento recorrente SaaS e conciliação bancária automática. Criar interfaces/abstrações apenas quando exigidas por fluxos do MVP; manter caminhos de extensão.

---

## 2. Stack e dependências

### 2.1 Versões e compatibilidade

- **JDK 25 LTS** como recomendação; Java 21 LTS é opção de compatibilidade se alguma dependência exigir.
- **Spring Boot 4.x estável** compatível com o JDK escolhido (validar release exata no bootstrap).
- **Gradle 8.14+ ou 9.x**, de acordo com a release do Spring Boot e plugins.
- **PostgreSQL 17/18**; escolher a versão suportada pela hospedagem e fixá-la no Docker/CI.
- **Lombok** apenas para boilerplate; não gerar `@Data` indiscriminadamente em entidades JPA.
- **Flyway** com módulo específico para PostgreSQL.
- **Spring AOP** para preocupações transversais como auditoria/observabilidade; transações e segurança usam mecanismos nativos do Spring, não AOP customizado indiscriminado.

### 2.2 Dependências Gradle sugeridas

```groovy
plugins {
    id 'java'
    id 'org.springframework.boot' version '<versao-estavel-validada>'
    id 'io.spring.dependency-management' version '<versao-compativel>'
}

group = 'com.example.finance'
version = '0.1.0'

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}

dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-webmvc'
    implementation 'org.springframework.boot:spring-boot-starter-data-jpa'
    implementation 'org.springframework.boot:spring-boot-starter-security'
    implementation 'org.springframework.boot:spring-boot-starter-validation'
    implementation 'org.springframework.boot:spring-boot-starter-aop'
    implementation 'org.springframework.boot:spring-boot-starter-actuator'
    implementation 'org.springframework.boot:spring-boot-starter-oauth2-resource-server'
    implementation 'org.springframework.boot:spring-boot-starter-flyway'
    implementation 'org.flywaydb:flyway-database-postgresql'
    runtimeOnly 'org.postgresql:postgresql'
    implementation 'com.github.f4b6a3:uuid-creator:<versao-estavel-validada>'
    // springdoc-openapi: escolher artefato COMPATÍVEL com Spring Boot 4.x

    compileOnly 'org.projectlombok:lombok'
    annotationProcessor 'org.projectlombok:lombok'
    testCompileOnly 'org.projectlombok:lombok'
    testAnnotationProcessor 'org.projectlombok:lombok'

    testImplementation 'org.springframework.boot:spring-boot-starter-test'
    testImplementation 'org.springframework.security:spring-security-test'
    testImplementation 'org.testcontainers:junit-jupiter'
    testImplementation 'org.testcontainers:postgresql'
}

tasks.named('test') { useJUnitPlatform() }
```

> Snippet é arquitetural, não um `build.gradle` pronto: nomes dos starters de teste, gerenciamento de dependências e compatibilidade `springdoc` devem ser verificados contra a versão de Boot pinada. Se preferir, gerar o projeto inicial pelo Spring Initializr para obter um conjunto validado. Não publicar placeholders como versões em produção.

### 2.3 Convenções

- Endpoints REST versionados: `/api/v1`.
- Payloads JSON `camelCase` e tabelas `snake_case`.
- Datas/hora: `Instant` no Java, `timestamptz` no PostgreSQL, armazenadas em UTC; datas de competência/vencimento são `LocalDate` / `date`.
- JSON decimal monetário é string (`"150.00"`). Nunca calcular valor de dinheiro com `double`.
- Request DTOs com Jakarta Validation; response DTOs/records; entidades nunca serializadas diretamente.
- Usar `@Transactional` em application services; acesso a repositório pela aplicação e não diretamente dos controllers.

---

## 3. Arquitetura de monólito modular

```text
HTTP / Next.js BFF
       │
       ▼
Spring Security / Host resolver / Context / Rate limit
       │
       ▼
Controllers (DTO + validation)
       │
       ▼
Application Services / Use Cases (@Transactional)
       │
       ├── identity: accounts/users/memberships/companies
       ├── platform: whitelabels/features
       ├── finance: accounts, transactions, movements, payables/receivables
       ├── budgeting: budgets and budget lines
       ├── sales: customers, catalog items, sales and installments
       ├── reports: read models and aggregations
       ├── automation: workflows (phase 2)
       └── audit: immutable events
       │
       ▼
Repositories / JPA / SQL aggregations
       │
       ▼
PostgreSQL + RLS + indexes + Flyway
```

### 3.1 Estrutura de pacotes

```text
src/main/java/com/example/finance/
├── FinanceApplication.java
├── shared/
│   ├── domain/BaseEntity.java
│   ├── domain/UuidV7Generator.java
│   ├── security/TenantContext.java
│   ├── security/TenantResolver.java
│   ├── security/CompanyAccessService.java
│   ├── security/PermissionEvaluator.java
│   ├── persistence/TenantAwareRepository.java
│   ├── persistence/TenantRlsBinder.java
│   ├── web/ApiExceptionHandler.java
│   ├── web/PageResponse.java
│   ├── web/CorrelationIdFilter.java
│   ├── aop/AuditAspect.java
│   └── money/MoneyPolicy.java
├── identity/
│   ├── api/{AccountController,UserController,CompanyController}.java
│   ├── application/{RegistrationService,MembershipService}.java
│   ├── domain/{Account,User,Company,AccountUser,UserCompany}.java
│   ├── dto/
│   ├── repository/
│   └── security/
├── platform/
│   ├── api/
│   ├── application/
│   ├── domain/{Whitelabel,Feature,AccountFeature}.java
│   └── repository/
├── finance/
│   ├── account/
│   ├── transaction/
│   ├── movement/
│   ├── payable/
│   ├── receivable/
│   ├── category/
│   └── application/
├── budgeting/
│   ├── api/
│   ├── application/
│   ├── domain/
│   └── repository/
├── sales/
│   ├── customer/
│   ├── catalog/
│   ├── sale/
│   └── application/
├── reports/
├── automation/
├── audit/
└── infrastructure/
    ├── config/
    ├── mail/
    ├── scheduling/
    └── observability/

src/main/resources/
├── application.yml
├── application-local.yml
├── application-prod.yml
└── db/migration/
    ├── V1__core_identity_and_platform.sql
    ├── V2__memberships_and_features.sql
    ├── V3__financial_core.sql
    ├── V4__payables_receivables.sql
    ├── V5__budgets.sql
    ├── V6__sales.sql
    ├── V7__audit_idempotency.sql
    ├── V8__tenant_rls.sql
    └── V9__indexes_and_constraints.sql
```

Cada domínio possui sua própria `api`, `application`, `domain`, `repository` e `dto`. Dependências atravessam interfaces públicas de módulos, não entidades internas de qualquer pacote. Manter testes de arquitetura (ex.: ArchUnit) para impedir ciclos.

---

## 4. Modelagem do tenant, owner e relações

### 4.1 Regras semânticas explícitas

| Coluna | Tipo | Regra |
|---|---|---|
| `id` | UUID v7 | PK gerada no servidor |
| `tenant` | UUID FK → `accounts.id` | aponta a account à qual o registro pertence |
| `tenant_owner` | UUID FK → `whitelabels.id` | aponta o operador/white-label dono daquela conta |
| `created_at` | `timestamptz` | criação no servidor UTC |
| `updated_at` | `timestamptz` | última atualização no servidor UTC |

Essas cinco colunas existem em **todas as tabelas de domínio**, inclusive nas tabelas de relacionamento. A tabela de infraestrutura `flyway_schema_history` é uma exceção operacional: é gerenciada pelo Flyway, não uma entidade do sistema.

**Importante:** `tenant` não é o ID de `users`, não é o ID de `companies` e não é um `X-Tenant-Id` escolhido pelo cliente.

### 4.2 Casos especiais para entidades-raiz

- **`accounts`:** `accounts.tenant = accounts.id` (autorreferência). `tenant_owner` aponta ao white-label legítimo.
- **`whitelabels`:** são registros de catálogo de plataforma; `tenant = PLATFORM_ACCOUNT_ID`, ou seja, uma account técnica reservada. `tenant_owner = whitelabels.id` (o próprio white-label) para marca-raiz. Essas linhas nunca são expostas a consultas normais de tenants clientes.
- **`features`:** catálogo de funcionalidades da plataforma; `tenant = PLATFORM_ACCOUNT_ID`, `tenant_owner = DEFAULT_PLATFORM_WHITELABEL_ID`. Concessões a clientes estão em `account_features`, não em `features`.
- **`users`:** pertencem a exatamente um tenant no MVP. A unicidade do login é `(tenant, normalized_email)`; caso um mesmo e-mail participe de contas diferentes, possui perfis por tenant e autentica por contexto de workspace/domínio.
- **`companies`:** pertencem a uma account; várias companies podem compartilhar `tenant` e `tenant_owner`.
- **`accounts_users`:** armazena vínculo explícito `account_id ↔ user_id` e `membership_role`.
- **`users_companies`:** armazena vínculo explícito `user_id ↔ company_id` e `company_role`/permissões delegadas.

**Trade-off assumido:** `users` por tenant preserva isolamento e deixa `accounts_users` parcialmente redundante no MVP. Essa redundância é intencional para auditar vínculo e autorização. Se futuramente a mesma identidade de login precisar acessar várias accounts sem registros de usuário separados, criar módulo global `auth_identities` (com `BaseEntity` e sem acesso direto pelo tenant cliente), e vincular os perfis `users` a essa identidade. Não adaptar `users.tenant` dinamicamente ao trocar de conta.

### 4.3 Provisionamento inicial e ciclo de FK

Existe um **ciclo de referência** no bootstrap: account da plataforma referencia um white-label; o white-label referencia a account técnica. Para cumprir `NOT NULL` e FKs reais, criar estruturas primeiro, depois constraints `DEFERRABLE INITIALLY DEFERRED` nas FKs de raiz e persistir ambos em **uma única transação**, com UUID v7 pré-gerados. Alternativa técnica: procedimento administrativo de seed que faça a mesma operação sob transação restrita. Não aceitar `tenant=NULL` como solução definitiva.

Cadastro normal **não** possui ciclo insolúvel: resolve white-label já existente → pré-gera UUID da nova account → insere account com `tenant=id` → insere user/company/vínculos com o mesmo tenant. O serviço de provisionamento trabalha sob uma permissão administrativa restrita, separada do caminho de consultas RLS normal; não conceder `BYPASSRLS` à credencial de uso cotidiano da API.

### 4.4 Relações (modelo lógico)

```mermaid
erDiagram
  WHITELABELS ||--o{ ACCOUNTS : owns
  ACCOUNTS ||--o{ USERS : scopes
  ACCOUNTS ||--o{ COMPANIES : scopes
  ACCOUNTS ||--o{ ACCOUNTS_USERS : membership
  USERS ||--o{ ACCOUNTS_USERS : joins
  USERS ||--o{ USERS_COMPANIES : assigned
  COMPANIES ||--o{ USERS_COMPANIES : assigned
  FEATURES ||--o{ ACCOUNT_FEATURES : entitles
  ACCOUNTS ||--o{ ACCOUNT_FEATURES : enables
  COMPANIES ||--o{ FINANCIAL_ACCOUNTS : has
  COMPANIES ||--o{ FINANCIAL_TRANSACTIONS : has
  FINANCIAL_TRANSACTIONS ||--o{ FINANCIAL_MOVEMENTS : posts
  FINANCIAL_ACCOUNTS ||--o{ FINANCIAL_MOVEMENTS : contains
  COMPANIES ||--o{ BUDGETS : defines
  BUDGETS ||--o{ BUDGET_LINES : has
  COMPANIES ||--o{ SALES : owns
  SALES ||--o{ SALE_ITEMS : has
  SALES ||--o{ RECEIVABLES : generates
  RECEIVABLES ||--o{ PAYMENTS : settles
  PAYABLES ||--o{ PAYMENTS : settles
```

**Nota:** `payments` contém somente uma referência ativa a payable **ou** receivable, por `CHECK` de exclusividade; diagramas mostram as duas associações possíveis, não simultâneas.

---

## 5. Classe `BaseEntity` obrigatória

### 5.1 Implementação de referência

```java
package com.example.finance.shared.domain;

import com.github.f4b6a3.uuid.UuidCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@MappedSuperclass
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public abstract class BaseEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    protected UUID id;

    @Column(name = "tenant", nullable = false, updatable = false)
    protected UUID tenant;

    @Column(name = "tenant_owner", nullable = false, updatable = false)
    protected UUID tenantOwner;

    @Column(name = "created_at", nullable = false, updatable = false)
    protected Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    protected Instant updatedAt;

    protected void initializeScope(UUID accountId, UUID whitelabelId) {
        if (this.id != null) throw new IllegalStateException("Entity already initialized");
        this.id = UuidCreator.getTimeOrderedEpoch();
        this.tenant = java.util.Objects.requireNonNull(accountId);
        this.tenantOwner = java.util.Objects.requireNonNull(whitelabelId);
    }

    // Somente usado quando um serviço transacional pré-gerou o ID da account.
    protected void initializeWithId(UUID id, UUID accountId, UUID whitelabelId) {
        if (this.id != null) throw new IllegalStateException("Entity already initialized");
        this.id = java.util.Objects.requireNonNull(id);
        this.tenant = java.util.Objects.requireNonNull(accountId);
        this.tenantOwner = java.util.Objects.requireNonNull(whitelabelId);
    }

    @PrePersist
    protected void onCreate() {
        if (id == null || tenant == null || tenantOwner == null) {
            throw new IllegalStateException("id, tenant and tenantOwner are mandatory");
        }
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }
}
```

**Notas de implementação:**

- A construção das entidades deve ocorrer via *factory* de domínio/application service, não via setter público; `initializeWithId` existe para as entidades-raiz e bootstrap.
- O `@MappedSuperclass` **não cria** tabela `base_entity`; as colunas são herdadas no mapeamento das tabelas concretas.
- Não usar `@GeneratedValue(strategy = UUID)` ou `UUID.randomUUID()` quando o contrato exige UUIDv7.
- Em updates SQL nativos/bulk updates, callbacks JPA não executam: preencher `updated_at = now()` explicitamente ou instalar trigger de banco como proteção adicional.
- Evitar `@Data` e `@EqualsAndHashCode` baseados em relacionamentos em entidades Hibernate; igualdade por identidade persistida com atenção a proxies.
- `Instant.now()` depende de relógio sincronizado; padronizar relógio UTC/NTP e opcionalmente injetar `Clock` na camada de aplicação para testes.
- Para triggers/auditoria sob múltiplas instâncias, considerar `created_at`/`updated_at` com defaults PostgreSQL; `@PrePersist` segue como contrato da aplicação.

### 5.2 Exemplo de entidade

```java
@Entity
@Table(name = "accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Account extends BaseEntity {
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 10)
    private AccountRole role; // ADMIN | USER (classificação exigida)

    @Column(name = "name", nullable = false, length = 160)
    private String name;

    @Column(name = "slug", nullable = false, unique = true, length = 120)
    private String slug;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private AccountStatus status;

    // Factory: gera accountId UUIDv7 e chama initializeWithId(accountId, accountId, whiteLabelId)
}
```

---

## 6. Inventário completo de tabelas

**Contrato comum obrigatório:** as cinco colunas de `BaseEntity` aparecem em **todas** as tabelas abaixo; a lista de campos indica somente as colunas adicionais. FKs tenant/owner e unicidade específica serão criadas em Flyway.

### 6.1 Identidade e plataforma — núcleo obrigatório

| Tabela | Campos adicionais essenciais | Índices e invariantes |
|---|---|---|
| `accounts` | `name`, `slug`, `role`, `status`, `plan_code`, `locale`, `timezone`, `onboarding_status` | `UNIQUE(slug)`; `role IN (ADMIN,USER)`; `tenant=id` |
| `users` | `full_name`, `email`, `normalized_email`, `password_hash`, `email_verified_at`, `status`, `last_login_at` | `UNIQUE(tenant,normalized_email)`; hash Argon2id/BCrypt |
| `companies` | `legal_name`, `trade_name`, `document_type`, `document_number`, `currency`, `timezone`, `status`, `is_primary` | `UNIQUE(tenant,document_number)` onde não nulo; uma primária por tenant |
| `whitelabels` | `name`, `slug`, `primary_domain`, `verified_domain`, `logo_url`, `primary_color`, `status` | `UNIQUE(primary_domain)`, domain verificado |
| `features` | `feature_key`, `description`, `category`, `default_enabled`, `status` | `UNIQUE(feature_key)` |
| `accounts_users` | `account_id`, `user_id`, `membership_role`, `status`, `is_owner`, `invited_at`, `joined_at` | `UNIQUE(tenant,account_id,user_id)` |
| `users_companies` | `user_id`, `company_id`, `company_role`, `status` | `UNIQUE(tenant,user_id,company_id)` |
| `account_features` | `account_id`, `feature_id`, `enabled`, `limits_json`, `expires_at` | `UNIQUE(tenant,account_id,feature_id)` |
| `whitelabel_domains` *(fase 2)* | `whitelabel_id`, `domain`, `verified_at`, `is_primary` | `UNIQUE(domain)` |
| `invitations` | `email`, `account_id`, `company_ids_json` ou vínculos próprios, `role`, `token_hash`, `expires_at`, `accepted_at` | token de uso único e expiração |
| `refresh_sessions` | `user_id`, `token_hash`, `family_id`, `expires_at`, `rotated_at`, `revoked_at`, `user_agent_hash` | acesso via token hash, índice por user |
| `password_reset_tokens` | `user_id`, `token_hash`, `expires_at`, `used_at` | token de uso único |

**Observação de normalização:** se convite envolver muitas empresas ou escopos, substituir `company_ids_json` por `invitation_companies` (também herdando `BaseEntity`). Preferir relações quando houver integridade referencial relevante.

### 6.2 Financeiro — MVP

| Tabela | Campos adicionais essenciais | Regras |
|---|---|---|
| `financial_accounts` | `company_id`, `name`, `type`, `currency`, `initial_balance`, `opening_date`, `status` | saldo inicial cria evento de abertura rastreável |
| `financial_categories` | `company_id`, `parent_id`, `name`, `kind`, `status` | hierarquia sem ciclos; `INCOME/EXPENSE` |
| `financial_transactions` | `company_id`, `category_id`, `type`, `description`, `amount`, `currency`, `effective_date`, `status`, `reference_type`, `reference_id`, `reversed_transaction_id` | `INCOME/EXPENSE/TRANSFER/ADJUSTMENT` com regras por tipo |
| `financial_movements` | `company_id`, `transaction_id`, `financial_account_id`, `amount_signed`, `currency`, `posted_at`, `movement_type` | movimentos confirmados imutáveis |
| `transfers` | `company_id`, `transaction_id`, `source_account_id`, `destination_account_id`, `amount`, `effective_date`, `status` | duas postings: `-valor`, `+valor` |
| `payables` | `company_id`, `supplier_name`, `description`, `original_amount`, `outstanding_amount`, `due_date`, `status`, `category_id` | valor devido não negativo |
| `receivables` | `company_id`, `customer_id`, `sale_id`, `installment_number`, `description`, `original_amount`, `outstanding_amount`, `due_date`, `status` | pagamento parcial/total |
| `payments` | `company_id`, `payable_id?`, `receivable_id?`, `financial_account_id`, `amount`, `paid_at`, `transaction_id`, `status` | **exatamente um** de `payable_id`, `receivable_id` não nulo |
| `suppliers` *(opcional MVP)* | `company_id`, `name`, `document_number`, `email` | facilitar contas a pagar sem texto livre |

Saldo financeiro deve ser derivado de **movimentos confirmados**, nunca editado diretamente como campo mutável. `financial_transactions` contém evento/intent, e `financial_movements` registra seus efeitos sobre saldos. Transferências internas têm soma de movimentos igual a zero dentro da mesma moeda.

### 6.3 Orçamento — MVP

| Tabela | Campos adicionais essenciais | Regras |
|---|---|---|
| `budgets` | `company_id`, `name`, `period_start`, `period_end`, `status`, `submitted_by`, `approved_by`, `approved_at`, `version` | um estado por orçamento e `@Version` para concorrência |
| `budget_lines` | `budget_id`, `company_id`, `category_id`, `limit_amount`, `alert_percentage`, `notes` | `UNIQUE(tenant,budget_id,category_id)` |
| `budget_approvals` | `budget_id`, `user_id`, `decision`, `comment`, `decided_at` | histórico imutável |

`realized` é calculado sobre despesas pagas/confirmadas no intervalo e categorias corretas (visão caixa do MVP). Se evolução para competência for necessária, criar semântica própria e exibi-la separadamente. `committed` (despesas aprovadas ainda não pagas) é opcional e não deve ser somado como realizado.

### 6.4 Comercial — MVP

| Tabela | Campos adicionais essenciais | Regras |
|---|---|---|
| `customers` | `company_id`, `name`, `document_type`, `document_number`, `email`, `phone`, `status` | dados pessoais sob LGPD |
| `catalog_items` | `company_id`, `sku`, `name`, `kind`, `unit`, `base_price`, `currency`, `status` | `PRODUCT/SERVICE`, sem estoque no MVP |
| `sales` | `company_id`, `customer_id`, `sale_number`, `status`, `subtotal`, `discount_total`, `tax_total`, `total`, `currency`, `confirmed_at`, `version` | venda confirmada gera recebíveis |
| `sale_items` | `sale_id`, `company_id`, `catalog_item_id?`, `description_snapshot`, `quantity`, `unit_price`, `discount_amount`, `line_total` | snapshot imutável após confirmação |
| `sale_installments` | `sale_id`, `company_id`, `sequence`, `due_date`, `amount`, `receivable_id` | soma parcelas = total venda |

### 6.5 Suporte transversal e fase 2

| Tabela | Campos adicionais | Finalidade |
|---|---|---|
| `audit_logs` | `actor_user_id`, `action`, `entity_type`, `entity_id`, `before_json`, `after_json`, `ip_hash`, `correlation_id` | trilha auditável, retenção definida |
| `idempotency_keys` | `key`, `actor_user_id`, `endpoint`, `payload_hash`, `response_status`, `response_json`, `expires_at` | deduplicação de POST financeiro |
| `outbox_events` | `aggregate_type`, `aggregate_id`, `event_type`, `payload_json`, `published_at`, `attempts` | eventos assíncronos confiáveis |
| `notification_events` | `user_id`, `type`, `payload_json`, `read_at`, `status` | alertas |
| `workflows` *(fase 2)* | `company_id`, `name`, `status`, `published_version` | automações |
| `workflow_versions` *(fase 2)* | `workflow_id`, `version_number`, `definition_json`, `published_at` | versionamento |
| `workflow_runs` *(fase 2)* | `workflow_version_id`, `status`, `started_at`, `finished_at`, `error_code` | execução rastreável |
| `attachments` *(fase 2)* | `owner_entity_type`, `owner_entity_id`, `storage_key`, `sha256`, `content_type`, `size_bytes` | arquivos com acesso validado |

### 6.6 Colunas e tipos de banco

- `id`, `tenant`, `tenant_owner`, `*_id`: `uuid`.
- Dinheiro em contas/transações/pagamentos: `numeric(19,4)` com `CHECK` de não-negatividade onde aplicável; arredondamento para exibição conforme moeda.
- Quantidade de item: `numeric(18,4)`; unit price `numeric(19,4)`; totais definidos por regra de arredondamento documentada.
- `created_at`, `updated_at`, `posted_at`: `timestamptz`.
- Vencimento/competência: `date`.
- `status`, `role`, `type`: strings limitadas com `CHECK`; preferir `VARCHAR` + validação de domínio a enum SQL rígido se a evolução exigir migrations frequentes.
- Identificadores pessoais: texto, jamais tipo numérico (zeros à esquerda); considerar criptografia de campo conforme risco.
- JSONB apenas onde é realmente variável, sem converter relacionamento central em JSON.

---

## 7. Migrations SQL e integridade referencial

### 7.1 V1 — fundação e ciclo de bootstrap

```sql
-- Excerto ilustrativo de V1__core_identity_and_platform.sql
CREATE TABLE accounts (
    id UUID PRIMARY KEY,
    tenant UUID NOT NULL,
    tenant_owner UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    name VARCHAR(160) NOT NULL,
    slug VARCHAR(120) NOT NULL UNIQUE,
    role VARCHAR(10) NOT NULL CHECK (role IN ('ADMIN', 'USER')),
    status VARCHAR(24) NOT NULL,
    CONSTRAINT ck_accounts_self_tenant CHECK (id = tenant),
    CONSTRAINT uq_accounts_tenant_id UNIQUE (tenant, id)
);

CREATE TABLE whitelabels (
    id UUID PRIMARY KEY,
    tenant UUID NOT NULL,
    tenant_owner UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    name VARCHAR(160) NOT NULL,
    slug VARCHAR(120) NOT NULL UNIQUE,
    primary_domain VARCHAR(255) NOT NULL UNIQUE,
    status VARCHAR(24) NOT NULL,
    CONSTRAINT ck_whitelabel_self_owner CHECK (id = tenant_owner)
);

-- FKs de raiz: DEFERRABLE permite seed atômico da account técnica e white-label.
ALTER TABLE accounts
  ADD CONSTRAINT fk_accounts_tenant
  FOREIGN KEY (tenant) REFERENCES accounts(id)
  DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE accounts
  ADD CONSTRAINT fk_accounts_tenant_owner
  FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id)
  DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE whitelabels
  ADD CONSTRAINT fk_whitelabels_tenant
  FOREIGN KEY (tenant) REFERENCES accounts(id)
  DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE whitelabels
  ADD CONSTRAINT fk_whitelabels_owner
  FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id)
  DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE users (
    id UUID PRIMARY KEY,
    tenant UUID NOT NULL REFERENCES accounts(id),
    tenant_owner UUID NOT NULL REFERENCES whitelabels(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    full_name VARCHAR(160) NOT NULL,
    email VARCHAR(254) NOT NULL,
    normalized_email VARCHAR(254) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    status VARCHAR(24) NOT NULL,
    UNIQUE (tenant, normalized_email),
    UNIQUE (tenant, id)
);

CREATE TABLE companies (
    id UUID PRIMARY KEY,
    tenant UUID NOT NULL REFERENCES accounts(id),
    tenant_owner UUID NOT NULL REFERENCES whitelabels(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    legal_name VARCHAR(180) NOT NULL,
    trade_name VARCHAR(160),
    currency CHAR(3) NOT NULL DEFAULT 'BRL',
    timezone VARCHAR(64) NOT NULL DEFAULT 'America/Sao_Paulo',
    status VARCHAR(24) NOT NULL,
    UNIQUE (tenant, id)
);
```

**Importante:** o exemplo é um recorte — as migrations reais incluem colunas do inventário e constraints/índices próprios. `whitelabels` é catálogo de plataforma: exigir também, por validação administrativa/DB trigger, que seu `tenant` seja a account técnica; `CHECK` não pode consultar outra tabela. Uma `accounts.tenant_owner` deve referenciar white-label existente e ativo na operação de cadastro, checado no serviço.

### 7.2 Exemplo de join table com colunas BaseEntity

```sql
CREATE TABLE users_companies (
    id UUID PRIMARY KEY,
    tenant UUID NOT NULL REFERENCES accounts(id),
    tenant_owner UUID NOT NULL REFERENCES whitelabels(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    user_id UUID NOT NULL,
    company_id UUID NOT NULL,
    company_role VARCHAR(30) NOT NULL,
    status VARCHAR(24) NOT NULL,
    CONSTRAINT uq_user_company UNIQUE (tenant, user_id, company_id),
    CONSTRAINT fk_uc_user FOREIGN KEY (tenant, user_id)
        REFERENCES users (tenant, id),
    CONSTRAINT fk_uc_company FOREIGN KEY (tenant, company_id)
        REFERENCES companies (tenant, id)
);
```

**Pattern obrigatório:** `UNIQUE(tenant,id)` na tabela de destino + FK composta `(tenant,foreign_id)` para impedir vincular registros de diferentes tenants. Repetir em `accounts_users`, `sales`/`sale_items`, `budgets`/`budget_lines`, `payments`/receivables e demais tabelas. Para reforçar isolamento entre marcas, validar também correspondência de `tenant_owner` na aplicação ou criar `UNIQUE(tenant,tenant_owner,id)` e FKs triplas onde se justificar.

### 7.3 Índices recomendados

```sql
CREATE INDEX ix_users_scope_email ON users (tenant, normalized_email);
CREATE INDEX ix_companies_scope ON companies (tenant, tenant_owner);
CREATE INDEX ix_uc_company ON users_companies (tenant, company_id, status);
-- Para tabelas financeiras criadas nas migrations seguintes:
CREATE INDEX ix_tx_scope_date ON financial_transactions
    (tenant, company_id, effective_date DESC, id);
CREATE INDEX ix_mov_scope_account_date ON financial_movements
    (tenant, company_id, financial_account_id, posted_at DESC);
CREATE INDEX ix_recv_scope_due ON receivables
    (tenant, company_id, status, due_date);
CREATE INDEX ix_sales_scope_date ON sales
    (tenant, company_id, created_at DESC);
```

Adicionar índices com base em `EXPLAIN (ANALYZE, BUFFERS)`, cardinalidade e filtros reais. Evitar excesso de índices em tabelas com escrita financeira frequente.

### 7.4 UUID v7 e constraint opcional

`UUID v7` obedece RFC 9562 e é gerado por `UuidCreator.getTimeOrderedEpoch()` no serviço/domínio. O PostgreSQL armazena como `uuid`; não depende de função DB geradora. Pode-se adicionar um `CHECK` de versão na migração (por exemplo, sobre a posição da string UUID) depois de validar todos os seeds/integrações. **Não** confiar apenas em formato de string recebido: a API deve ignorar `id` em POST e criar no servidor.

---

## 8. Cadastro, onboarding e membership: transação atômica

### 8.1 Payload de registro

```json
{
  "fullName": "Maria Silva",
  "email": "maria@example.com",
  "password": "senha-forte-enviada-por-HTTPS",
  "company": {
    "legalName": "Empresa Exemplo Ltda",
    "tradeName": "Empresa Exemplo",
    "currency": "BRL",
    "timezone": "America/Sao_Paulo"
  }
}
```

O cliente não envia `role`, `tenant`, `tenantOwner`, `id`, `createdAt` nem `updatedAt`. O backend define `accounts.role=ADMIN` para o titular inicial, `accounts_users.membership_role=OWNER`, `users_companies.company_role=ADMIN`. A regra `accounts.role` pode ser alterada administrativamente apenas se houver caso de negócio claro; não usá-la como fonte isolada de autorização.

### 8.2 Sequência de provisionamento

```mermaid
sequenceDiagram
    participant UI as Frontend BFF
    participant API as RegistrationController
    participant SVC as RegistrationService
    participant DB as PostgreSQL
    UI->>API: POST /api/v1/auth/register
    API->>SVC: validateAndRegister(request, verifiedHost)
    SVC->>DB: resolve/verify Whitelabel by host
    SVC->>SVC: validate email, pwd, plan; pre-generate account UUIDv7
    SVC->>DB: BEGIN (restricted provisioner)
    SVC->>DB: INSERT accounts (tenant = account.id)
    SVC->>DB: INSERT users (tenant = account.id)
    SVC->>DB: INSERT companies (tenant = account.id)
    SVC->>DB: INSERT accounts_users (OWNER)
    SVC->>DB: INSERT users_companies (ADMIN)
    SVC->>DB: INSERT outbox_events (verification email)
    SVC->>DB: COMMIT
    SVC-->>API: registration result
    API-->>UI: 201 Created
```

**Regras críticas:**

- Whitelabel é determinado pelo host resolvido de maneira segura; validar `Host` contra hosts permitidos e domínios confirmados pelo operador. Nunca aceitar `tenant_owner` arbitrário do payload.
- Aplicar rate limit por IP/e-mail e chave de idempotência do registro.
- Resolver concorrência de nomes/slug e e-mails com UNIQUE DB; capturar erro em DTO padronizado.
- Hash de senha com Argon2id (preferencial) ou BCrypt conforme requisitos e hardware; nunca hash simples.
- Transação inclui `outbox_events`, mas **não** envia e-mail dentro da transação; worker publica após commit.
- Em erro, rollback de todos os inserts; não deixar conta órfã sem usuário/empresa.
- E-mail de verificação não expõe se usuário existente em outra conta.
- Criar categorias iniciais com catálogo de seed consistente opcionalmente dentro dessa transação.
- `account_features` recebe concessões iniciais após verificar pacote/plano associado à marca e à nova conta.

### 8.3 Exemplo de serviço (pseudocódigo Java)

```java
@Transactional
public RegistrationResult register(RegisterRequest request, VerifiedBrand brand) {
    registrationPolicy.validate(request, brand);
    UUID accountId = uuidV7Generator.newId();
    Account account = accountFactory.create(accountId, brand.id(), request.company().tradeName());
    User owner = userFactory.owner(accountId, brand.id(), request);
    Company company = companyFactory.primary(accountId, brand.id(), request.company());

    accountRepository.save(account);
    userRepository.save(owner);
    companyRepository.save(company);
    accountUserRepository.save(memberFactory.owner(account, owner));
    userCompanyRepository.save(companyMemberFactory.admin(owner, company));
    featureService.grantInitialFeatures(account, brand);
    outboxRepository.save(verificationEvent(account, owner));

    return RegistrationResult.from(account, owner, company);
}
```

**O pseudocódigo exige implementação de provisionador controlado para RLS:** `@Transactional` sozinho não concede permissão de inserir em uma account ainda não existente. Definir SQL procedures/role restrita para provisionamento ou serviço dedicado com credenciais segregadas e permissions mínimas. Não desabilitar RLS globalmente.

### 8.4 Autorização dos relacionamentos

- `accounts_users.account_id = accounts.id`, `accounts_users.tenant = account_id`.
- `accounts_users.user_id` pertence ao mesmo tenant.
- `users_companies.user_id` e `company_id` pertencem ao mesmo tenant.
- Um usuário deve possuir `accounts_users` ativo **e** vínculo de empresa ativo para acessar conteúdo da empresa.
- Owner inicial não pode ser removido se isso deixar conta sem responsável (transferência explícita de propriedade).
- Convite expirado/revogado não pode criar membership.
- Nunca permitir criar vínculo entre `company A (tenant X)` e `user B (tenant Y)`; testar em nível SQL e aplicação.

---

## 9. Segurança multi-tenant e Row-Level Security

### 9.1 Resolução do contexto

Toda requisição autenticada resolve:

```text
AuthenticatedRequestContext {
  userId: UUID,
  tenantId: UUID,           # accounts.id
  tenantOwnerId: UUID,      # whitelabels.id
  allowedCompanyIds: Set<UUID>,
  activeCompanyId?: UUID,
  membershipRoles: Set<Role>,
  permissions: Set<String>,
  effectiveFeatures: Set<String>
}
```

O contexto vem de token validado **e checagem de estado vigente no banco** (membership ativa, tenant não suspenso, white-label válido, empresa autorizada). Informações em JWT podem ficar obsoletas após revogação: validar no banco/cache de curta duração com invalidação.

**Identidade do tenant:** para login multitenant, resolver workspace/domínio explicitamente; não selecionar account com base apenas no primeiro usuário encontrado pelo e-mail. A checagem de marca no hostname deve cruzar `accounts.tenant_owner`.

### 9.2 Defesa em profundidade

1. **Spring Security:** autenticação, JWT, controles de acesso e papéis.
2. **Application services:** validação de membership, empresa autorizada e regra de negócio.
3. **Repository queries:** sempre com `tenant` + `company_id` quando existir.
4. **PostgreSQL RLS:** segunda barreira contra consulta sem filtro.
5. **FKs compostas:** impossibilitam criação de vínculos cross-tenant.
6. **Auditoria:** tentativas negadas e operações financeiras relevantes.

### 9.3 Política RLS base (exemplo)

```sql
ALTER TABLE financial_transactions ENABLE ROW LEVEL SECURITY;
ALTER TABLE financial_transactions FORCE ROW LEVEL SECURITY;

CREATE POLICY financial_tx_tenant_policy ON financial_transactions
  FOR ALL TO "hourtech-app"
  USING (
    tenant = NULLIF(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = NULLIF(current_setting('app.tenant_owner_id', true), '')::uuid
  )
  WITH CHECK (
    tenant = NULLIF(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = NULLIF(current_setting('app.tenant_owner_id', true), '')::uuid
  );
```

**Obrigatório para execução segura:**

- Usuário DB `hourtech-app` **não** é dono de tabelas, não é superuser e não possui `BYPASSRLS`.
- Vincular contexto a **cada transação de banco** antes de executar consultas: `SELECT set_config('app.tenant_id', ?, true)` e `SELECT set_config('app.tenant_owner_id', ?, true)` no mesmo connection/transaction scope. `true` limita à transação. Sem contexto: política nega.
- Garantir `SET LOCAL`/`set_config` antes de **qualquer SELECT**, inclusive de autenticação dependente de tenant. Consultas de identidade pública usam fluxo seguro, separado, explicitamente autorizado.
- Cuidado com pool HikariCP: não usar `SET` persistente na sessão; não liberar conexão antes do commit.
- Não considerar o valor de configuração de sessão um segredo: a RLS assume que SQL executado pela aplicação é confiável. SQL injection é risco grave; restringir permissões de banco, parametrizar queries e proibir SQL dinâmico não confiável.
- Políticas especiais para catálogo de plataforma e accounts autocontidas não podem usar a mesma política cega. Criar roles/procedures segregadas e testes próprios.
- RLS **não substitui autorização por empresa**. Verificar `company_id` no serviço e, se desejado, acrescentar políticas DB que dependam de empresa ativa.

### 9.4 Testes de isolamento obrigatório

- Conta A/Marca 1 nunca lê/escreve na Conta B/Marca 1.
- Conta A/Marca 1 nunca lê/escreve na Conta C/Marca 2.
- Colaborador de empresa A não consulta empresa B dentro do mesmo tenant se não estiver autorizado.
- Requisições com `companyId` forjado recebem 403/404.
- Inserção com `tenant` de outro escopo falha em RLS/FK.
- Query sem contexto RLS retorna zero/erro, não dados globais.
- Pool concorrente de conexões não conserva tenant da requisição anterior.
- Histórico/auditoria/exportações/jobs têm o mesmo isolamento.
- Requisição com `Host` forjado não adota white-label de terceiro.

---

## 10. Autenticação, sessão e controle de acesso

### 10.1 Login

- Fluxo: **account slug/workspace + domínio de white-label validado** → account autorizada por esse white-label → usuário por `(tenant, normalized_email)` → senha → membership ativa → MFA opcional futuro → sessão. Um domínio de white-label pode hospedar múltiplas accounts: o host sozinho não escolhe automaticamente o tenant.
- Spring Security com BCrypt/Argon2id de acordo com benchmark.
- Access token JWT assimétrico curto (ex.: 5–15 minutos); `iss`, `aud`, `sub`, `exp`, `iat`, `jti`, tenant e versão de sessão; não incluir senhas nem dados financeiros.
- Refresh token opaco, rotativo, hash no banco e detecção de reuse; BFF mantém cookies `HttpOnly`.
- Revogação por logout, mudança de senha, suspensão da conta e remoção de membro.
- Cooldown/rate limit por usuário/IP e resposta neutra para credenciais inválidas.
- CSRF se autenticação via cookie é usada nos endpoints do browser/BFF; CORS com origens específicas, não wildcard com credentials.

### 10.1.1 Contrato de login sem ambiguidade

```json
{
  "workspaceSlug": "empresa-exemplo",
  "email": "maria@example.com",
  "password": "senha-enviada-por-HTTPS"
}
```

Se o domínio/subdomínio de uma única account já estiver mapeado e validado, `workspaceSlug` poderá ser inferido pelo servidor; na URL genérica do produto e no domínio compartilhado de um white-label, o campo é necessário. Resolver marca + slug **antes** de consultar senha, sem revelar a existência de outras accounts ou usuários em erros de autenticação.

### 10.2 Papéis versus permissões

**Separação obrigatória:**

- `accounts.role`: enum `ADMIN` ou `USER`, atendendo exigência de esquema; indica a **classificação da account**.
- `accounts_users.membership_role`: `OWNER | ADMIN | MEMBER | VIEWER` (escopo da conta).
- `users_companies.company_role`: `ADMIN | FINANCE | SALES | VIEWER` (escopo da empresa).
- `permissions`: permissões efetivas derivadas das duas memberships, escopo da empresa e feature flags.

Exemplos: `financial.read`, `financial.write`, `transactions.confirm`, `transfers.create`, `sales.write`, `sales.confirm`, `budget.approve`, `users.invite`, `companies.manage`, `reports.export`, `platform.whitelabel.manage`.

O backend usa `@PreAuthorize` apenas em conjunto com verificações de escopo/objeto feitas no service. `accounts.role=ADMIN` **não garante** que o usuário atual pode administrar toda a conta.

### 10.3 Recuperação e convites

- Tokens aleatórios fortes, armazenados apenas em hash, de uso único e expiração curta.
- Convite contém tenant/whitelabel/empresa/role validados no servidor; e-mail não serve como prova de posse.
- Recuperação de senha invalida sessões existentes e incrementa `session_version` se usado.
- E-mail não verificado: limitar ações financeiras até conclusão do onboarding, conforme política.

---

## 11. Motor financeiro e integridade do dinheiro

### 11.1 Modelo de eventos de negócio e movimentos

`financial_transactions` é o comando/evento de negócio financeiro. Quando confirmado, o serviço grava `financial_movements` imutáveis. O saldo de uma conta financeira é:

```text
saldo_atual(account) = soma(financial_movements.amount_signed)
```

O saldo inicial da conta gera um movimento de abertura com referência auditável. Não manter um `balance` mutável como fonte primária: cache/materialized read model é permitido se comparável à soma das postings.

**Transações:**

- Receita externa: 1 movimento positivo (`+amount`).
- Despesa externa: 1 movimento negativo (`-amount`).
- Transferência interna: 2 movimentos com `-amount` origem e `+amount` destino, mesma moeda e operação.
- Ajuste de saldo: operação auditada com justificativa, nunca edição silenciosa de `initial_balance` em conta ativa.
- Reversão: nova transação de estorno com movimentos opostos e vínculo ao original; original permanece no histórico.

Para evitar dupla contabilização, a criação das postings deve ter chave lógica/unique por `transaction_id`, `movement_type` e lado da transferência. Serviços de confirmação são idempotentes.

### 11.2 Máquina de estado de transações

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> SCHEDULED
    DRAFT --> CONFIRMED
    SCHEDULED --> CONFIRMED
    DRAFT --> CANCELED
    SCHEDULED --> CANCELED
    CONFIRMED --> REVERSED
    CANCELED --> [*]
    REVERSED --> [*]
```

- `DRAFT`/`SCHEDULED`: sem posting realizado.
- `CONFIRMED`: gera posting dentro da mesma transação SQL.
- `CANCELED`: possível somente antes de confirmar.
- `REVERSED`: original permanece e há transação inversa confirmada.
- Mover status fora dessa máquina responde `409 Conflict` ou `422 Unprocessable Content`, conforme política de API.

### 11.3 Contas a pagar e receber

- Payable/receivable representam obrigações, não saldo de banco.
- Uma baixa cria `payment`, `financial_transactions` e `financial_movements` na mesma transação.
- Aplicar lock otimista com `@Version` ou `SELECT ... FOR UPDATE` sobre obrigação, evitando duas baixas concorrentes acima do saldo aberto.
- `SUM(payments CONFIRMED) <= original_amount`; `outstanding_amount` reduz somente com baixa confirmada. Pode ser materializado com constraint de serviço e reconciliação periódica.
- Reversão de pagamento recompõe outstanding mediante evento de estorno; audit trail mantém histórico.
- Taxas, multas e descontos financeiros requerem categorias/lançamentos separados; não modificar valor nominal sem trilha.

### 11.4 Precisão e arredondamento

- Backend usa `BigDecimal` e `RoundingMode.HALF_EVEN` ou `HALF_UP` **definido por regra explícita**, não pelo padrão implícito. Sugestão inicial: `HALF_UP` para valores comerciais, com política por moeda e operação.
- Preço unitário e quantidade usam precisão de 4 casas; total da linha arredondado para 2 casas em BRL após `quantity × unitPrice − discounts` segundo política documentada.
- Soma de linhas deve ser igual ao total da venda e soma de parcelas deve ser igual ao total, distribuindo eventual centavo residual na última parcela.
- Rejeitar moedas distintas em transferência interna no MVP; câmbio futuro exigirá operação FX explícita.
- Datas de lançamentos do caixa usam `effective_date`; timestamp de criação não define competência automaticamente.

### 11.5 Exemplos de invariantes

```text
transfer.origin != transfer.destination
transfer.amount > 0
sum(transfer.postings) == 0
payment.amount > 0
payment.amount <= receivable.outstandingAmount
sum(sale.items.lineTotal) == sale.total
sum(sale.installments.amount) == sale.total
budgetLine.limitAmount >= 0
userCompany.user.tenant == userCompany.company.tenant
transaction.company.tenant == transaction.tenant
```

---

## 12. Gestão de orçamentos

### 12.1 Modelo operacional

- Orçamento é da `company_id` e cobre `[period_start, period_end]` em datas locais da empresa.
- Linhas vinculam categorias de despesa a limites monetários.
- Estados: `DRAFT`, `SUBMITTED`, `APPROVED`, `ACTIVE`, `REJECTED`, `CLOSED`.
- `APPROVED` gera trilha `budget_approvals`, autor e timestamp.
- Mudança material após aprovação exige nova versão e/ou reabertura autorizada; não sobrescrever histórico.
- Realizado para cada categoria, na visão de caixa MVP: soma absoluta dos movimentos negativos classificados como despesa externa pagos no período. Ignorar transferências/estornos de forma coerente com reversões.
- Percentual: `actual / limit * 100`; com limite zero, indicar “sem limite definido” ou “estourado” conforme política, evitando divisão por zero.
- Fases futuras: política bloqueante, centro de custo, múltiplas aprovações, orçamento anual com distribuição mensal.

### 12.2 Concorrência

Adicionar `@Version` a `budgets` e controlar transição dentro de transaction boundary. Uma aprovação concorrente não gera aprovação dupla. Para thresholds, persistir o percentual e o modo de alerta na linha de orçamento.

---

## 13. Vendas e integração financeira

### 13.1 Pipeline de vendas

```mermaid
flowchart TD
    A[Venda DRAFT] --> B[Adicionar itens e cliente]
    B --> C[Validar totais / parcelas]
    C --> D[Confirmar venda]
    D --> E[Venda CONFIRMED]
    E --> F[Gerar receivables e installments]
    F --> G{Cliente pagou?}
    G -- Parcial --> H[Registrar baixa parcial]
    G -- Total --> I[Registrar baixa total]
    H --> G
    I --> J[Movimento positivo em conta financeira]
```

**Regras de negócio:**

- Venda `DRAFT` pode ser editada/excluída conforme permissão; confirmada é documento histórico, alterações via cancelamento/ajuste.
- Confirmar gera exatamente N receivables com parcelas coerentes e referência à venda.
- **Confirmar venda não cria movimento financeiro positivo**, apenas contas a receber.
- Baixa de recebível gera pagamento e movimento financeiro positivo.
- Venda cancelada sem pagamento pode cancelar recebíveis; com pagamento depende de política explícita de devolução/estorno (fase 2 ou bloqueio com erro claro).
- A relação entre `sale_installments` e `receivables` é 1:1 por parcela confirmada; garantir `UNIQUE(sale_id, sequence)` e vínculo de tenant.
- Não emitir documento fiscal automaticamente; exibir nota “comprovante comercial” quando necessário, não NF-e.

### 13.2 Clientes e catálogo

- Customer com documentos e contatos normalizados, vinculados à empresa.
- Produto/serviço com tipo, nome, unidade, moeda e preço sugerido; não acoplar estoque/nota fiscal ao MVP.
- Item de venda grava **snapshot** de descrição, preço, desconto e unidade, preservando o valor histórico mesmo que catálogo mude.
- Números de venda devem ser sequenciais por empresa e ano se houver requisito; **não usar UUIDv7 como número comercial visível**. UUIDv7 permanece PK; `sale_number` é identificador humano único por empresa.

---

## 14. Features, white-label e plataforma

### 14.1 Catálogo e concessões

`features` define capacidades do produto: `FINANCIAL_CORE`, `BUDGETS`, `SALES`, `ADVANCED_REPORTS`, `WORKFLOWS`, `MULTI_COMPANY`, `CUSTOM_BRANDING`. O operador gerencia concessões em `account_features` com `enabled`, limites e expiração. Uma feature não é uma permissão: habilita módulo, e o usuário ainda precisa autorização.

**Precedência recomendada:**

```text
feature disponível =
  catálogo feature ativa
  AND white-label autorizado a distribuí-la
  AND account possui entitlement ativo
  AND limites de conta não foram excedidos
```

A permissão do usuário é verificada depois. Quando white-label-specific entitlements forem necessários, criar `whitelabel_features` (também BaseEntity), sem colocar lista de contas diretamente em JSON da tabela `whitelabels`.

### 14.2 Domínios e branding

- `whitelabels.primary_domain` deve ser verificado e normalizado; domínios adicionais em `whitelabel_domains`.
- Em HTTP, não confiar cegamente em `X-Forwarded-Host`: aceitar apenas por proxy confiável, com lista de hosts/domínios verificados.
- `GET /api/v1/public/branding` expõe apenas nome, assets públicos, tema e login options; não expõe IDs internos, chaves ou entitlement sensível.
- Logos e assets via storage seguro com URLs verificadas, CSP e controle de tipo/tamanho.
- Painel `/platform` deve operar em contexto de privilégio separado, auditado e protegido por MFA para administradores.

### 14.3 Suspensão e limites

- `accounts.status = ACTIVE | SUSPENDED | CLOSED`.
- Contas suspensas: leitura restrita conforme política, nenhuma mutação financeira.
- Limites para company count, seats, relatórios e automações são verificados no backend durante a operação, não apenas na UI.
- Administração de white-label não permite ler os dados financeiros dos tenants clientes por padrão; suporte especial exige autorização e trilha auditável.

---

## 15. API REST, DTOs e padronização

### 15.1 Superfície de endpoints MVP

| Método e rota | Descrição | Permissão |
|---|---|---|
| `POST /api/v1/auth/register` | cadastro atômico | pública com rate limit |
| `POST /api/v1/auth/login` | autenticação | pública com rate limit |
| `POST /api/v1/auth/refresh` | rotacionar sessão | refresh válido |
| `POST /api/v1/auth/logout` | revogar sessão | autenticado |
| `GET /api/v1/auth/me` | contexto autenticado | autenticado |
| `GET /api/v1/public/branding` | tema público | pública, host validado |
| `GET/POST /api/v1/companies` | lista/cria empresa | company read/manage |
| `GET/POST /api/v1/users` | usuários | user read/manage |
| `POST /api/v1/invitations` | convidar membro | users.invite |
| `GET/POST /api/v1/financial-accounts` | contas financeiras | financial.read/write |
| `GET/POST /api/v1/transactions` | transações | financial.read/write |
| `POST /api/v1/transactions/{id}/confirm` | efetivar lançamento | transactions.confirm |
| `POST /api/v1/transactions/{id}/reverse` | estorno | transactions.reverse |
| `POST /api/v1/transfers` | transferir entre contas | transfers.create |
| `GET/POST /api/v1/payables` | contas a pagar | financial.read/write |
| `POST /api/v1/payables/{id}/payments` | registrar pagamento | financial.write |
| `GET/POST /api/v1/receivables` | contas a receber | financial.read/write |
| `POST /api/v1/receivables/{id}/payments` | registrar recebimento | financial.write |
| `GET/POST /api/v1/budgets` | orçamentos | budget.read/write |
| `POST /api/v1/budgets/{id}/submit` | submeter | budget.submit |
| `POST /api/v1/budgets/{id}/approve` | aprovar | budget.approve |
| `GET/POST /api/v1/customers` | clientes | customer.read/write |
| `GET/POST /api/v1/catalog-items` | catálogo | catalog.read/write |
| `GET/POST /api/v1/sales` | vendas | sales.read/write |
| `POST /api/v1/sales/{id}/confirm` | confirmar venda | sales.confirm |
| `POST /api/v1/sales/{id}/cancel` | cancelar venda | sales.cancel |
| `GET /api/v1/dashboard/{summary,cashflow,categories,alerts}` | agregações | dashboard.read |
| `GET /api/v1/reports/*` | relatórios | reports.read |
| `POST /api/v1/exports` | exportar | reports.export |

Manter contratos de update `PATCH /resource/{id}` específicos por entidade para evitar substituição indevida de campos imutáveis; mutações financeiras significativas devem usar **comandos de domínio** (`confirm`, `reverse`, `pay`, `cancel`) e não `PATCH status`.

### 15.2 Exemplo de DTO com validação

```java
public record CreateFinancialTransactionRequest(
    @NotNull UUID companyId,
    @NotNull UUID financialAccountId,
    @NotNull UUID categoryId,
    @NotNull TransactionType type,
    @NotBlank @Size(max = 240) String description,
    @NotNull @DecimalMin("0.01") BigDecimal amount,
    @NotNull String currency,
    @NotNull LocalDate effectiveDate,
    @NotNull TransactionStatus status
) {}
```

Não aceitar `TRANSFER` no DTO simples de despesa/receita se exigir duas contas: usar endpoint dedicado `/transfers`. Aplicar `@Validated`/`@Valid` no controller, além das regras de negócio do serviço.

### 15.3 Paginação, filtro e ordenação

Exemplo:

```http
GET /api/v1/transactions?companyId={uuid}&page=0&size=25&sort=effectiveDate,desc&startDate=2026-11-01&endDate=2026-11-30
```

- Paginação no servidor; limitar size (ex.: máximo 100).
- Whitelist de campos de sort para evitar exploração em SQL dinâmico.
- Filtros por período, empresa, status, categoria e texto.
- Em `GET /{id}`, devolver `404` para recurso de outro tenant, evitando existência revelada.
- Em acesso negado a ação conhecida do mesmo tenant, devolver `403` quando apropriado.

### 15.4 Exemplo de PageResponse

```json
{
  "items": [
    {
      "id": "019a9d3e-c9bd-7c01-8a6d-8e47f7b9a004",
      "description": "Internet escritório",
      "amount": "249.90",
      "currency": "BRL",
      "status": "CONFIRMED"
    }
  ],
  "page": 0,
  "size": 25,
  "totalItems": 1,
  "totalPages": 1
}
```

### 15.5 Erros padronizados

Usar `application/problem+json` conforme RFC 9457, com `code`, `fieldErrors` e `traceId` opcionais:

```json
{
  "type": "https://docs.example.com/problems/invalid-state",
  "title": "Transição inválida",
  "status": 409,
  "detail": "A transação já foi confirmada e não pode ser confirmada novamente.",
  "code": "TRANSACTION_ALREADY_CONFIRMED",
  "traceId": "f0b8d3e2..."
}
```

Mapa: 400 payload malformado; 401 não autenticado; 403 permissão negada; 404 não existe/no escopo; 409 conflito/idempotência/concorrência; 422 violação de regra de negócio; 429 limite de requisições; 5xx falha inesperada sem stacktrace exposta.

### 15.6 Idempotência

Endpoints obrigatoriamente idempotentes por chave: criar pagamentos, transferências, confirmar venda, confirmar/reverter transações e cadastro. O servidor registra `(tenant, endpoint, actor, idempotency_key, request_hash)` e resultado. Reuso da chave com payload distinto retorna `409`. Criar constraints/locks para serializar primeira execução e resposta; evitar corrida de requisições simultâneas com mesma chave.

---

## 16. Agregações e relatórios financeiros

### 16.1 Dashboard

`GET /api/v1/dashboard/summary?companyId=...&startDate=...&endDate=...`

Resposta sugerida:

```json
{
  "currency": "BRL",
  "period": { "startDate": "2026-11-01", "endDate": "2026-11-30" },
  "currentBalance": "12890.50",
  "incomeReceived": "9050.00",
  "expensePaid": "4800.25",
  "netCashflow": "4249.75",
  "openReceivables": "3100.00",
  "openPayables": "1250.00",
  "confirmedSales": "11500.00"
}
```

São valores **ilustrativos de schema**, não projeção nem dados de cliente. Dashboard deve agregar tabelas de movimentos/pagamentos/vendas com filtros de período, tenant e company; confirmar semântica de cutoff com timezone da empresa.

### 16.2 Queries consistentes

- Saldos: soma de `financial_movements.amount_signed` por conta financeira até data/hora de corte.
- Receita/despesa de caixa: movimentos externos confirmados classificados por tipo, excluindo transferências internas e incluindo reversões com tratamento de sinais.
- Recebíveis em aberto: soma do saldo pendente das obrigações ativas.
- Vendas realizadas: total de vendas confirmadas no período, sem misturar pagamento.
- Orçamento realizado: despesas confirmadas da categoria e período.
- Fluxo previsto: recebíveis/pagáveis abertos por vencimento; fluxo realizado: movimentos já postados.
- Comparativos: período anterior de igual duração, com política definida para meses de comprimentos distintos.

### 16.3 Performance

- Índices por `tenant, company_id, date/status`.
- Projeções DTO/SQL para agregações grandes; evitar N+1 e eager loading.
- Paginação consistente para listas e cursor-based pagination se volume exigir.
- Materialized views ou tabela de sumário **somente depois** de medir; reconciliar diariamente com movimentos.
- Relatórios pesados via job, `outbox_events` e armazenamento temporário com autorização e expiração.
- Evitar somar valores multi-moeda sem FX explícita; MVP rejeita consolidar moedas diferentes.

---

## 17. Spring AOP, auditoria e transações

### 17.1 Usos apropriados de AOP

- `@Audited(action=...)` em serviços de mutação para capturar ator, tenant, objeto, resultado e correlation id.
- Métricas de tempo e tracing para serviços críticos, sem expor PII.
- Não confiar apenas em `@AfterReturning` para auditar alterações que podem ser revertidas por rollback; preferir gravar `audit_logs`/`outbox_events` **dentro da mesma transação** ou usar evento após commit com garantia de outbox.
- Evitar `@Around` genérico que envolva query sem contexto/transaction definida.
- Spring `@Transactional` via proxy tem ressalva de self-invocation: serviços transacionais devem ser chamados por beans corretos.

### 17.2 Audit log

Registrar: `actor_user_id`, `tenant`, `tenant_owner`, ação, entidade, ID, timestamp, `correlation_id`, *before/after* mascarados quando apropriado e resultado. Proteger alterações/exclusões da tabela; retenção e exportação coerentes com LGPD. Não registrar senha, token, segredo, número de cartão ou documentos pessoais em texto puro nos diffs.

### 17.3 Outbox pattern

Para e-mail de cadastro, notificações e jobs de automação:

1. Serviço confirma operação e grava `outbox_events` na mesma transação.
2. Worker busca pendentes com lock (`FOR UPDATE SKIP LOCKED` quando adequado).
3. Publica e marca `published_at`; reprocessa falhas com backoff.
4. Consumidores idempotentes por event ID UUIDv7.

No MVP, worker pode rodar como job no mesmo monólito, sem Kafka/filas externas. Migrar para broker se volume exigir.

---

## 18. Segurança adicional, LGPD e operação

### 18.1 Proteções da aplicação

- TLS obrigatório, HSTS no proxy e CSP no frontend.
- Rate limit de login/cadastro/reset/exportações; headers/body limites e proteção contra abuso.
- Segredos em secret manager/variáveis de runtime; rotação das chaves JWT e senhas de banco.
- Não gravar PII sensível nos logs; mascarar CPF/CNPJ, e-mail em telemetria.
- Proteção contra mass assignment: DTOs explícitos sem `tenant`, `tenant_owner`, `role` não permitidos.
- Strings SQL sempre parametrizadas; queries nativas só com parâmetros.
- Validar webhooks externos e impedir SSRF em URLs de logos/attachments/integradores futuros.
- Acesso de suporte excepcional auditado, sob autorização explícita.

### 18.2 Privacidade e retenção

- Definir finalidade, base legal, tempo de retenção e política de eliminação de dados conforme LGPD.
- Minimização de PII no cadastro de cliente, retenção de eventos financeiros conforme obrigações legais aplicáveis.
- Soft delete apenas nos domínios onde fizer sentido; em finanças usar cancelamento/estorno com trilha.
- Backups criptografados; acesso por privilégio mínimo.
- Política de exportação/portabilidade e exclusão compatível com retenções obrigatórias.

### 18.3 Backups e desastre

- Backup PostgreSQL periódico com PITR/WAL se serviço gerenciado permitir.
- Testar restauração em staging com dados anonimizados.
- Monitorar crescimento de tabelas de eventos, índices, retenção e bloat.
- Separar database roles `migrator`, `hourtech-app`, `provisioner`, `reporting` conforme privilégios.

---

## 19. Docker, ambiente local e deploy

### 19.1 Compose conceitual

```yaml
services:
  postgres:
    image: postgres:18
    environment:
      POSTGRES_DB: finance
      POSTGRES_USER: finance_local
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:?required}
    volumes:
      - pgdata:/var/lib/postgresql
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U finance_local -d finance"]
      interval: 10s
      timeout: 5s
      retries: 5
    networks: [internal]

  backend:
    build: ./backend
    environment:
      SPRING_PROFILES_ACTIVE: local
      DB_URL: jdbc:postgresql://postgres:5432/finance
      DB_USER: ${DB_USER:?required}
      DB_PASSWORD: ${DB_PASSWORD:?required}
    depends_on:
      postgres: { condition: service_healthy }
    networks: [internal]

  frontend:
    build: ./frontend
    environment:
      BACKEND_INTERNAL_URL: http://backend:8080/api/v1
    ports: ["3000:3000"]
    depends_on: [backend]
    networks: [internal]

networks:
  internal:

volumes:
  pgdata:
```

**Atenção:** compose acima é **estrutura de referência**, não configuração pronta para produção. Para usar DB roles separados na aplicação, o bootstrap local deve criar roles/migrations e injetar `DB_USER` correto; `POSTGRES_USER` é apenas role de inicialização. Definir healthcheck próprio do backend, limites de recursos, secrets, volumes e paths da imagem `postgres:18` conforme imagem pinada. Nunca expor porta 5432 à internet.

### 19.2 Dockerfile e deploy

- Build multi-stage Gradle → runtime JRE/JDK compatível e não-root.
- Layer caching de dependências, `.dockerignore`, logs JSON e shutdown gracioso.
- Flyway via tarefa controlada de deploy ou inicialização com exclusão mútua; não rodar múltiplas migrações concorrentes desnecessárias.
- Actuator `/actuator/health/liveness`, `/readiness` com exposição restrita.
- Staging e production com credenciais, dados e backups separados.
- Migrations sempre backward-compatible durante rollout; estratégia expand → migrate → contract para breaking changes.

### 19.3 Configuração Spring relevante

```yaml
spring:
  datasource:
    url: ${DB_URL}
    username: ${DB_USER}
    password: ${DB_PASSWORD}
  jpa:
    hibernate:
      ddl-auto: validate
    open-in-view: false
  flyway:
    enabled: true

management:
  endpoints:
    web:
      exposure:
        include: health,info,prometheus
```

Revisar estratégia de compatibilidade de starter de métricas/Prometheus com Boot escolhido; endpoint `/actuator/prometheus` requer dependência apropriada e não deve ser aberto publicamente sem controle.

---

## 20. Observabilidade e requisitos não funcionais

### 20.1 Logs, métricas, tracing

- Logs JSON contendo `timestamp`, `service`, `traceId`, `spanId`, status e código de erro, sem payloads sensíveis.
- Micrometer + OpenTelemetry/OTLP para métricas e traces; monitoramento opcional com SigNoz.
- Métricas: latência por endpoint, erros 4xx/5xx, pool DB, tempo de query, row locks, transações financeiras por status, outbox backlog, tentativas de RLS negadas.
- Correlacionar frontend BFF e backend via `traceparent`/correlation ID.
- Alerta de job de reconciliação com divergência de saldos ou reprocessamento de payment.

### 20.2 SLOs iniciais propostos

| Operação | Meta de referência (medir e ajustar) |
|---|---|
| APIs comuns p95 | ≤ 300 ms em carga de referência |
| Dashboard agregado p95 | ≤ 800 ms com índices e período padrão |
| Pagamento/transferência p95 | ≤ 500 ms sem integrações externas |
| Disponibilidade API | 99,5% no primeiro estágio; elevar por necessidade |
| RPO/RTO | definidos após estratégia real de backup/restore |

Metas não são garantias de performance; validar com banco, volume, índices e infraestrutura reais.

---

## 21. Estratégia de testes automatizados

| Tipo | Ferramenta | Casos mínimos |
|---|---|---|
| Unit | JUnit 5 + Mockito/AssertJ | máquinas de estado, money math, validação, permissões |
| Integration | Spring Boot Test + Testcontainers PostgreSQL | migrations, constraints, JPA, queries, RLS |
| API | MockMvc ou RestAssured | DTO, status, erros e autorização |
| Architecture | ArchUnit | dependências entre módulos |
| Security | Spring Security Test | JWT inválido, tenant errado, membership revogada |
| Race conditions | concorrência + DB real | duas baixas, confirmações repetidas, refresh reuse |
| Migration | Flyway clean DB/upgrade | baseline → latest, integridade e seeds |
| Contract | OpenAPI validation | compatibilidade com frontend |
| Load | k6/Gatling | dashboard, lista transações e gravação |
| Backup/restore | rotina operacional | restauração e auditoria |

### 21.1 Matriz de testes de integração multi-tenant

- T1: account A + white-label X insere receita; account B + white-label X não lê.
- T2: account C + white-label Y não lê A nem B.
- T3: usuário de A não vincula empresa de B, via API nem SQL (FK composta).
- T4: `tenant_owner` de outro white-label falha no insert.
- T5: contexto RLS ausente = negação.
- T6: conexão Hikari reutilizada após transação A não herda o contexto A em B.
- T7: operador platform não usa endpoint financeiro de conta cliente por padrão.
- T8: feature desabilitada retorna autorização apropriada mesmo se UI tentar.
- T9: revogar usuário corta acesso a company e impede refresh.
- T10: host desconhecido/forjado não provisiona em marca errada.

### 21.2 Matriz de dinheiro e estados

- F1: receita confirmada `+100` aumenta saldo exatamente 100.
- F2: despesa confirmada `-30` reduz saldo exatamente 30.
- F3: transferir 25 entre contas altera ambas e conserva soma.
- F4: confirmar duas vezes com mesma chave não cria posting extra.
- F5: receber parcela de 200 em duas baixas (75 + 125) finaliza `PAID`.
- F6: baixa concorrente de saldo 100 com duas tentativas de 80: apenas uma ocorre.
- F7: venda confirmada 500 cria recebível 500 sem movimento de caixa.
- F8: soma de 3 parcelas da venda equivale ao total após distribuição de centavos.
- F9: estorno preserva histórico, reverte posting e deixa relatório coerente.
- F10: orçamento exclui transferências, considera despesas pagas do período/categoria.

---

## 22. Roadmap backend executável

> Faixas indicativas para 1 desenvolvedor backend experiente; atividades podem se sobrepor ao frontend após estabilizar contratos.

### Fase B0 — Fundação e infraestrutura (4–6 dias úteis)

- [ ] Criar projeto Spring Boot/Gradle/Java, Docker e Compose.
- [ ] Configurar PostgreSQL, Flyway, JPA validate e observabilidade básica.
- [ ] Implantar `BaseEntity`, gerador UUIDv7, DTOs, error handler e clock padrão.
- [ ] Definir OpenAPI, padrão de paginação e IDs.
- [ ] Configurar separação de DB roles e lint/testes CI.
- [ ] Criar migrações de núcleo, constraints e seed de plataforma por transação.

**Aceite:** migrar banco zerado, subir local e provar que todas as tabelas de negócio possuem as cinco colunas e UUID v7.

### Fase B1 — Identity, tenant, white-label e security (8–12 dias)

- [ ] Entidades e endpoints de `accounts`, `users`, `companies`, `whitelabels`, `features`.
- [ ] Criar `accounts_users`, `users_companies`, `account_features` e FKs compostas.
- [ ] Provisionamento atômico account/user/company/memberships.
- [ ] Login, refresh rotativo, logout, reset e verificação de e-mail.
- [ ] Autorização por membership/permissão e empresa ativa.
- [ ] Contexto de tenant confiável, RLS em tabelas de negócio e suite de isolamento.
- [ ] Branding público por host seguro e entitlements.

**Aceite:** contas e marcas diferentes são isoladas; cadastro nunca fica parcial; tenant e owner não são definidos pelo cliente.

### Fase B2 — Financeiro e movimentos (9–15 dias)

- [ ] Contas financeiras, categorias, saldos iniciais e listagens.
- [ ] Criar transação programada/confirmada/cancelada/estornada.
- [ ] Motor de movimentos e transferências duplas.
- [ ] Idempotência e locks para mutações.
- [ ] Contas a pagar/receber, pagamentos parciais e estornos.
- [ ] Testes de somatório, concurrency e reconciliação.

**Aceite:** todos os saldos derivam de movimentos e nenhum retry duplica postings.

### Fase B3 — Orçamentos (5–8 dias)

- [ ] `budgets`, `budget_lines`, `budget_approvals`.
- [ ] Fluxos de submissão, aprovação/rejeição, ativação e fechamento.
- [ ] Apuração realizado/limite/alertas por categoria/período.
- [ ] Testes de lock otimista e permissões.

**Aceite:** relatórios orçamentários batem com lançamentos classificados e transferências são excluídas.

### Fase B4 — Comercial e recebimento (7–12 dias)

- [ ] CRUD clientes, catálogo, vendas e itens.
- [ ] Totais, descontos, arredondamento e parcelas.
- [ ] Confirmar venda gerando receivables atomically.
- [ ] Cancelamentos e vínculo de recebíveis/pagamentos.
- [ ] Testes venda → parcela → baixa → saldo.

**Aceite:** venda não antecipa caixa; todo pagamento segue operação idempotente e auditável.

### Fase B5 — Dashboard, relatórios e hardening (5–9 dias)

- [ ] Endpoints agregados e relatórios por período/empresa.
- [ ] Índices, paginadores, limites e exportações.
- [ ] Audit log e outbox de notificação.
- [ ] Testes de carga, restauração e segurança multi-tenant completa.
- [ ] Deployment staging e checklist de produção.

**Aceite:** KPIs e relatórios reconciliam com movimentos; API passa testes de autorização e desempenho definidos.

### Fase B6 — Workflows e plataforma estendida (fase 2, 10–18 dias)

- [ ] Gestão white-label avançada, domínios e módulos.
- [ ] Definições versionadas e editor de workflow com schema tipado.
- [ ] Engine para gatilhos/condições/ações permitidas; worker + retries.
- [ ] Administração, execução, auditoria e métricas de fluxo.

**Aceite:** fluxo publicado executa no servidor, com escopo e idempotência; definição maliciosa não executa código arbitrário.

---

## 23. Checklist de aceite de produção

### Dados e identidade

- [ ] BaseEntity abstract com `@MappedSuperclass`, campos exatos e colunas mapeadas.
- [ ] Todas as entidades de domínio (inclusive joins) herdam BaseEntity e IDs são UUID v7.
- [ ] Todas as tabelas relevantes têm FKs `tenant` e `tenant_owner`, `NOT NULL` e timestamps.
- [ ] `accounts.tenant=id`, `accounts.role ∈ {ADMIN,USER}`.
- [ ] White-label de plataforma com bootstrap consistente e FKs reais.
- [ ] Registro cria account, user, company, account-user, user-company atomicamente.
- [ ] `users_companies` e `accounts_users` protegidos contra vínculos cross-tenant.

### Segurança

- [ ] Token e host validados; nenhuma confiança em tenant/owner do payload.
- [ ] Contexto do banco definido por transação e RLS habilitada/forçada.
- [ ] Sem `BYPASSRLS` na role de runtime; provisionamento segregado.
- [ ] Revogação, refresh reuse, rate limits e permission checks testados.
- [ ] Consultas, relatórios, exports e background jobs isolados por tenant.

### Financeiro

- [ ] `BigDecimal` e SQL `numeric` para dinheiro; política de arredondamento testada.
- [ ] Saldo computado sobre postings imutáveis.
- [ ] Transferência com duas postings iguais/opostas e nenhuma receita/despesa inflada.
- [ ] Pagamentos parciais, idempotência e concorrência validados.
- [ ] Venda cria recebível e baixa cria caixa; sem dupla contagem.
- [ ] Estorno preserva trilha e demonstração financeira ajustada.

### Operação

- [ ] Migrações reproduzíveis e testes em PostgreSQL real.
- [ ] CI, contrato OpenAPI, lint, unit, integration, security, load E2E aprovados.
- [ ] Backups e restauração testados; logs e metrics sem dados sensíveis.
- [ ] Documentação operacional de deployment e runbook de incidente.
- [ ] Chaves/secrets e domínios configurados por ambiente; HTTPS e containers não-root.

---

## 24. Riscos conhecidos, trade-offs e decisões pendentes

| Assunto | Risco | Encaminhamento |
|---|---|---|
| `accounts.role` | conta confundida com usuário | manter requisito mas role efetiva de usuário em membership |
| `users.tenant` | participação multi-account global não trivial | perfis por tenant no MVP; identidade global na evolução |
| FKs cíclicas plataforma | seed impossível se inserir isoladamente | gerar IDs antes, transação + FKs deferred |
| RLS + conexão pool | vazamento por contexto persistente | `set_config(...,true)` na mesma transação e teste de concorrência |
| Múltiplas empresas | acesso ao mesmo tenant sem autorização por company | validar company membership em todos os services |
| `tenant_owner` | usuário falsifica marca/domínio ou marca muda de dono | host confiável, domínio verificado; alteração de marca somente por operação administrativa transacional que atualize escopos dependentes e audite a migração |
| Financeiro e vendas | caixa contado na venda e na baixa | recebível na confirmação, posting só na liquidação |
| Arredondamento | parcelas não fecham | política explícita e residual controlado |
| Audit AOP | log criado antes de rollback | audit/outbox na transação |
| Flyway vs JPA | drift do esquema | validate, migrations versionadas e Testcontainers |
| Escala | dashboard soma milhões de rows | índices, agregações eficientes e read models medidos |
| White-label/feature flags | feature habilitada sem autorização | entitlement + membership + company scope obrigatórios |

**Decisões de negócio a formalizar antes da fase B3/B4 (defaults deste plano):** orçamento é informativo, não bloqueia pagamentos; visão padrão de orçamento/resultado é caixa; moeda inicial BRL; venda confirmada é imutável salvo cancelamento controlado; não emitir notas fiscais; multi-account do mesmo e-mail exige seleção de workspace e perfis por tenant.

---

## 25. Ordem de implementação sincronizada com frontend

| Ciclo | Backend entrega | Frontend desbloqueado |
|---|---|---|
| C0 | OpenAPI auth/branding + mock + core database | shell, login e onboarding visual |
| C1 | cadastro/login/me, memberships/companies, branding | login/cadastro real, gestão de conta |
| C2 | contas financeiras/transações/movimentos | dashboard básico, contas, transações |
| C3 | payables/receivables/payments | pagar/receber e fluxo de caixa |
| C4 | budgets/approvals | criação e análise de orçamentos |
| C5 | customers/catalog/sales/receivables | comercial completo |
| C6 | reports/exports + hardening | dashboards completos e relatórios |
| C7 | workflow/platform APIs | React Flow e console white-label |

Cada ciclo exige contrato OpenAPI, exemplos JSON, revisão de migração, testes de isolamento, check de métricas e publicação para staging.

---

## 26. Documentação mínima do repositório

Manter em `/docs`:

```text
docs/
├── architecture.md                   # módulos + limites
├── adr/
│   ├── 001-tenant-account-root.md
│   ├── 002-tenant-owner-whitelabel.md
│   ├── 003-users-per-tenant.md
│   ├── 004-base-entity-uuidv7.md
│   ├── 005-financial-movements.md
│   └── 006-row-level-security.md
├── api/openapi.yaml
├── database/er-diagram.md
├── database/tenant-and-rls.md
├── security/auth-and-rbac.md
├── finance/accounting-semantics.md
├── runbooks/deploy.md
├── runbooks/backup-restore.md
└── testing/acceptance-scenarios.md
```

### Glossário

- **Account:** raiz do tenant, configura workspace e guarda classificação `ADMIN/USER` exigida.
- **User:** identidade/perfil autenticável de um tenant específico no MVP.
- **Company:** empresa operacional pertencente à account.
- **Whitelabel:** operador/marca que é proprietário lógico de um conjunto de accounts.
- **Feature:** recurso do sistema; habilitado via entitlement, mas não equivale a permissão de usuário.
- **Membership:** vínculo explícito `account-user` ou `user-company` com papel/escopo.
- **Financial transaction:** evento financeiro de negócio.
- **Financial movement:** efeito confirmado e imutável numa conta financeira.
- **Receivable/Payable:** obrigação de receber/pagar, distinta do movimento de caixa.
- **Tenant owner:** ID da marca (`whitelabels.id`), **não** usuário owner.

---

## 27. Referências técnicas verificadas

- Spring Boot system requirements: https://docs.spring.io/spring-boot/system-requirements.html
- Spring Boot starter conventions: https://docs.spring.io/spring-boot/4.0/reference/using/build-systems.html
- Spring Security JWT resource server: https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html
- PostgreSQL RLS: https://www.postgresql.org/docs/current/ddl-rowsecurity.html
- PostgreSQL CREATE POLICY: https://www.postgresql.org/docs/current/sql-createpolicy.html
- Flyway PostgreSQL: https://documentation.red-gate.com/fd/postgresql-database-277579321.html
- UUID Creator: https://github.com/f4b6a3/uuid-creator
- RFC 9562 UUIDv7: https://www.rfc-editor.org/rfc/rfc9562
- Jakarta Persistence specification: https://jakarta.ee/specifications/persistence/

---

**Resultado esperado:** backend modular, auditável, de isolamento demonstrável por testes e esquema consistente, no qual todo registro pertence a uma account (`tenant`) e a um white-label (`tenant_owner`), incluindo os relacionamentos exigidos, e onde finanças, orçamentos e vendas compartilham regras contábeis operacionais rigorosas.
