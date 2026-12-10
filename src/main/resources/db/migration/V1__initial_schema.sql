-- Identidade e plataforma
CREATE TABLE whitelabels (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL CHECK (tenant_owner = id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    name varchar(160) NOT NULL,
    slug varchar(96) NOT NULL UNIQUE,
    primary_domain varchar(253) NOT NULL UNIQUE,
    verified_domain boolean NOT NULL DEFAULT false,
    logo_url text,
    primary_color varchar(7) NOT NULL,
    status varchar(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INACTIVE')),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id) DEFERRABLE INITIALLY DEFERRED
);
CREATE TABLE accounts (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1) = '7'),
    tenant uuid NOT NULL CHECK (tenant = id),
    tenant_owner uuid NOT NULL REFERENCES whitelabels(id) DEFERRABLE INITIALLY DEFERRED,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    name varchar(160) NOT NULL,
    slug varchar(96) NOT NULL UNIQUE,
    role varchar(10) NOT NULL CHECK (role IN ('ADMIN','USER')),
    status varchar(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','SUSPENDED','CLOSED')),
    plan_code varchar(32) NOT NULL DEFAULT 'STANDARD',
    locale varchar(16) NOT NULL DEFAULT 'pt-BR',
    timezone varchar(64) NOT NULL DEFAULT 'America/Sao_Paulo',
    onboarding_status varchar(24) NOT NULL DEFAULT 'READY',
    UNIQUE (id, tenant_owner),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant) REFERENCES accounts(id) DEFERRABLE INITIALLY DEFERRED
);
ALTER TABLE whitelabels ADD CONSTRAINT whitelabel_platform_account_fk
    FOREIGN KEY (tenant) REFERENCES accounts(id) DEFERRABLE INITIALLY DEFERRED;

INSERT INTO whitelabels (id, tenant, tenant_owner, name, slug, primary_domain, verified_domain, logo_url, primary_color)
VALUES ('019aa000-0000-7000-8000-000000000001','019aa000-0000-7000-8000-000000000002',
        '019aa000-0000-7000-8000-000000000001','HourTech','almach','almach.local',true,
        '/brand/icon.webp','#1283E2');
INSERT INTO accounts (id, tenant, tenant_owner, name, slug, role, plan_code)
VALUES ('019aa000-0000-7000-8000-000000000002','019aa000-0000-7000-8000-000000000002',
        '019aa000-0000-7000-8000-000000000001','HourTech Platform','almach-platform','ADMIN','PLATFORM');

-- Resolve the circular seed references before applying table policies.
SET CONSTRAINTS ALL IMMEDIATE;

CREATE TABLE users (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    full_name varchar(160) NOT NULL,
    display_name varchar(160),
    legal_name varchar(160),
    trade_name varchar(160),
    person_type varchar(16) CHECK (person_type IN ('INDIVIDUAL','LEGAL_ENTITY')),
    document varchar(50),
    document_type varchar(30),
    document_country char(2),
    birth_date date,
    email varchar(254) NOT NULL,
    normalized_email varchar(254) NOT NULL UNIQUE CHECK (normalized_email = lower(btrim(email))),
    phone_number varchar(32),
    phone_country_code varchar(6),
    country char(2),
    state varchar(100),
    city varchar(120),
    postal_code varchar(24),
    street varchar(160),
    street_number varchar(24),
    neighborhood varchar(120),
    address_complement varchar(160),
    avatar_url varchar(500),
    locale varchar(16) NOT NULL DEFAULT 'pt-BR',
    timezone varchar(64) NOT NULL DEFAULT 'America/Sao_Paulo',
    theme varchar(8) NOT NULL DEFAULT 'system' CHECK (theme IN ('light','dark','system')),
    password_hash varchar(128) NOT NULL,
    email_verified_at timestamptz,
    password_changed_at timestamptz,
    password_reset_token_hash varchar(64) UNIQUE,
    password_reset_expires_at timestamptz,
    email_verification_token_hash varchar(64) UNIQUE,
    email_verification_expires_at timestamptz,
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    last_login_at timestamptz,
    session_version integer NOT NULL DEFAULT 0,
    CHECK ((document IS NULL) = (document_type IS NULL)),
    CHECK ((password_reset_token_hash IS NULL) = (password_reset_expires_at IS NULL)),
    CHECK ((email_verification_token_hash IS NULL) = (email_verification_expires_at IS NULL))
);
CREATE TABLE workspaces (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    legal_name varchar(160) NOT NULL,
    trade_name varchar(160),
    description text,
    person_type varchar(16) CHECK (person_type IN ('INDIVIDUAL','LEGAL_ENTITY')),
    document_type varchar(30),
    document varchar(50),
    document_country char(2),
    email varchar(254),
    phone_number varchar(32),
    phone_country_code varchar(6),
    website varchar(500),
    country char(2),
    state varchar(100),
    city varchar(120),
    postal_code varchar(24),
    street varchar(160),
    street_number varchar(24),
    neighborhood varchar(120),
    address_complement varchar(160),
    logo_url varchar(500),
    locale varchar(16) NOT NULL DEFAULT 'pt-BR',
    currency char(3) NOT NULL DEFAULT 'BRL',
    timezone varchar(64) NOT NULL DEFAULT 'America/Sao_Paulo',
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE')),
    is_primary boolean NOT NULL DEFAULT false,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    CHECK ((document IS NULL) = (document_type IS NULL))
);
CREATE UNIQUE INDEX workspaces_primary_uq ON workspaces(tenant) WHERE is_primary;
CREATE TABLE accounts_users (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    account_id uuid NOT NULL CHECK (account_id = tenant),
    user_id uuid NOT NULL,
    membership_role varchar(32) NOT NULL CHECK (membership_role IN ('OWNER', 'ADMIN', 'MEMBER', 'VIEWER')),
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    is_owner boolean NOT NULL DEFAULT false,
    invited_at timestamptz,
    joined_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (account_id, tenant, tenant_owner) REFERENCES accounts(id, tenant, tenant_owner),
    FOREIGN KEY (user_id) REFERENCES users(id),
    UNIQUE (tenant, user_id)
);
CREATE TABLE workspace_members (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    workspace_role varchar(32) NOT NULL CHECK (workspace_role IN ('OWNER', 'ADMIN', 'FINANCE', 'SALES', 'VIEWER')),
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (tenant, user_id) REFERENCES accounts_users(tenant, user_id),
    UNIQUE (tenant, user_id, workspace_id)
);
CREATE INDEX workspace_members_workspace_idx ON workspace_members(tenant,workspace_id,user_id);
CREATE TABLE features (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    feature_key varchar(64) NOT NULL UNIQUE,
    description text NOT NULL,
    category varchar(48) NOT NULL DEFAULT 'PRODUCT',
    default_enabled boolean NOT NULL DEFAULT true,
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'INACTIVE')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id)
);
INSERT INTO features (tenant,tenant_owner,feature_key,description)
SELECT '019aa000-0000-7000-8000-000000000002','019aa000-0000-7000-8000-000000000001',key,description
FROM (VALUES ('FINANCIAL_CORE','Financeiro'),('BUDGETS','Orçamentos'),('SALES','Vendas'),
 ('ADVANCED_REPORTS','Relatórios'),('WORKFLOWS','Automações'),('MULTI_WORKSPACE','Múltiplas empresas'),
 ('CUSTOM_BRANDING','Identidade visual')) AS definitions(key,description);
CREATE TABLE account_features (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    account_id uuid NOT NULL CHECK (account_id = tenant),
    feature_id uuid NOT NULL REFERENCES features(id),
    enabled boolean NOT NULL,
    limits_json jsonb NOT NULL DEFAULT '{}',
    expires_at timestamptz,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE(tenant, feature_id)
);
CREATE TABLE invitations (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    account_id uuid NOT NULL CHECK (account_id = tenant),
    workspace_id uuid NOT NULL,
    email varchar(254) NOT NULL,
    role varchar(32) NOT NULL CHECK (role IN ('ADMIN', 'FINANCE', 'SALES', 'VIEWER')),
    token_hash char(64) NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    accepted_at timestamptz,
    revoked_at timestamptz,
    invited_by uuid NOT NULL,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (tenant, invited_by) REFERENCES accounts_users(tenant, user_id)
);
CREATE INDEX invitations_workspace_idx ON invitations(tenant,workspace_id,email);
CREATE TABLE refresh_sessions (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL,
    token_hash char(64) NOT NULL UNIQUE,
    family_id uuid NOT NULL,
    expires_at timestamptz NOT NULL,
    rotated_at timestamptz,
    revoked_at timestamptz,
    user_agent_hash char(64),
    credential_version integer NOT NULL,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (tenant, user_id) REFERENCES accounts_users(tenant, user_id)
);
CREATE INDEX refresh_sessions_family_idx ON refresh_sessions(tenant,family_id);
CREATE INDEX refresh_sessions_user_idx ON refresh_sessions(tenant,user_id);
CREATE TABLE audit_logs (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    actor_user_id uuid,
    action varchar(80) NOT NULL,
    entity_type varchar(80) NOT NULL,
    entity_id uuid,
    workspace_id uuid,
    before_json jsonb,
    after_json jsonb,
    ip_hash char(64),
    correlation_id varchar(80),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (tenant, actor_user_id) REFERENCES accounts_users(tenant, user_id)
);
CREATE TABLE idempotency_keys (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    key varchar(180) NOT NULL,
    actor_user_id uuid NOT NULL,
    endpoint varchar(220) NOT NULL,
    payload_hash char(64) NOT NULL,
    response_status integer,
    response_json jsonb,
    expires_at timestamptz NOT NULL DEFAULT now() + interval '1 day',
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (tenant, actor_user_id) REFERENCES accounts_users(tenant, user_id),
    UNIQUE (tenant, actor_user_id, endpoint, key)
);
CREATE UNIQUE INDEX registration_idempotency_uq ON idempotency_keys(tenant_owner,key) WHERE endpoint='REGISTER';

CREATE TABLE outbox_events (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    aggregate_type varchar(60) NOT NULL,
    aggregate_id uuid NOT NULL,
    event_type varchar(60) NOT NULL,
    payload_json jsonb NOT NULL,
    published_at timestamptz,
    available_at timestamptz NOT NULL DEFAULT now(),
    attempts integer NOT NULL DEFAULT 0,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id)
);
CREATE INDEX outbox_pending_idx ON outbox_events(available_at) WHERE published_at IS NULL;
CREATE TABLE notification_events (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL,
    type varchar(60) NOT NULL,
    payload_json jsonb NOT NULL,
    read_at timestamptz,
    status varchar(32) NOT NULL DEFAULT 'UNREAD' CHECK (status IN ('UNREAD', 'READ')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (tenant, user_id) REFERENCES accounts_users(tenant, user_id)
);

-- Núcleo financeiro
CREATE TABLE financial_accounts (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    name varchar(160) NOT NULL,
    type varchar(32) NOT NULL CHECK (type IN ('BANK', 'CHECKING', 'SAVINGS', 'CASH', 'WALLET', 'CREDIT', 'CREDIT_CARD', 'INVESTMENT', 'OTHER')),
    currency char(3) NOT NULL DEFAULT 'BRL',
    institution varchar(160),
    initial_balance numeric(19,4) NOT NULL DEFAULT 0,
    opening_date date NOT NULL,
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner)
);
CREATE TABLE financial_categories (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    parent_id uuid,
    name varchar(120) NOT NULL,
    kind varchar(32) NOT NULL CHECK (kind IN ('INCOME', 'EXPENSE')),
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (parent_id, tenant, tenant_owner, workspace_id) REFERENCES financial_categories(id, tenant, tenant_owner, workspace_id),
    UNIQUE (workspace_id,kind,name),
    CHECK (parent_id IS DISTINCT FROM id)
);
CREATE TABLE financial_transactions (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    category_id uuid,
    financial_account_id uuid,
    type varchar(32) NOT NULL CHECK (type IN ('INCOME', 'EXPENSE', 'TRANSFER', 'ADJUSTMENT')),
    description varchar(240) NOT NULL,
    amount numeric(19,4) NOT NULL CHECK (amount > 0),
    currency char(3) NOT NULL DEFAULT 'BRL',
    effective_date date NOT NULL,
    status varchar(32) NOT NULL DEFAULT 'SCHEDULED' CHECK (status IN ('DRAFT', 'SCHEDULED', 'CONFIRMED', 'CANCELED', 'REVERSED')),
    reference_type varchar(32),
    reference_id uuid,
    reversed_transaction_id uuid,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (category_id, tenant, tenant_owner, workspace_id) REFERENCES financial_categories(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (financial_account_id, tenant, tenant_owner, workspace_id) REFERENCES financial_accounts(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (reversed_transaction_id, tenant, tenant_owner, workspace_id) REFERENCES financial_transactions(id, tenant, tenant_owner, workspace_id),
    UNIQUE(reversed_transaction_id)
);
CREATE TABLE financial_movements (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    transaction_id uuid NOT NULL,
    financial_account_id uuid NOT NULL,
    amount_signed numeric(19,4) NOT NULL CHECK (amount_signed <> 0),
    currency char(3) NOT NULL DEFAULT 'BRL',
    posted_at timestamptz NOT NULL,
    movement_type varchar(32) NOT NULL CHECK (movement_type IN ('INCOME', 'EXPENSE', 'TRANSFER', 'ADJUSTMENT', 'OPENING', 'REVERSAL')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (transaction_id, tenant, tenant_owner, workspace_id) REFERENCES financial_transactions(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (financial_account_id, tenant, tenant_owner, workspace_id) REFERENCES financial_accounts(id, tenant, tenant_owner, workspace_id),
    UNIQUE(transaction_id, financial_account_id)
);
CREATE TABLE transfers (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    transaction_id uuid NOT NULL UNIQUE,
    source_account_id uuid NOT NULL,
    destination_account_id uuid NOT NULL,
    amount numeric(19,4) NOT NULL CHECK (amount > 0),
    effective_date date NOT NULL,
    status varchar(32) NOT NULL DEFAULT 'CONFIRMED' CHECK (status IN ('CONFIRMED', 'REVERSED')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (transaction_id, tenant, tenant_owner, workspace_id) REFERENCES financial_transactions(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (source_account_id, tenant, tenant_owner, workspace_id) REFERENCES financial_accounts(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (destination_account_id, tenant, tenant_owner, workspace_id) REFERENCES financial_accounts(id, tenant, tenant_owner, workspace_id),
    CHECK (source_account_id <> destination_account_id)
);
CREATE TABLE payables (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    supplier_name varchar(160),
    description varchar(240) NOT NULL,
    original_amount numeric(19,4) NOT NULL CHECK (original_amount > 0),
    outstanding_amount numeric(19,4) NOT NULL CHECK (outstanding_amount >= 0),
    due_date date NOT NULL,
    status varchar(32) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'PARTIAL', 'PAID', 'CANCELED')),
    category_id uuid,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (category_id, tenant, tenant_owner, workspace_id) REFERENCES financial_categories(id, tenant, tenant_owner, workspace_id),
    CHECK (outstanding_amount <= original_amount)
);
CREATE TABLE receivables (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    customer_id uuid,
    sale_id uuid,
    installment_number integer CHECK (installment_number > 0),
    description varchar(240) NOT NULL,
    original_amount numeric(19,4) NOT NULL CHECK (original_amount > 0),
    outstanding_amount numeric(19,4) NOT NULL CHECK (outstanding_amount >= 0),
    due_date date NOT NULL,
    status varchar(32) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'PARTIAL', 'PAID', 'CANCELED')),
    category_id uuid,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (category_id, tenant, tenant_owner, workspace_id) REFERENCES financial_categories(id, tenant, tenant_owner, workspace_id),
    CHECK (outstanding_amount <= original_amount),
    UNIQUE (sale_id, installment_number)
);
CREATE TABLE payments (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    payable_id uuid,
    receivable_id uuid,
    financial_account_id uuid NOT NULL,
    amount numeric(19,4) NOT NULL CHECK (amount > 0),
    paid_at timestamptz NOT NULL,
    transaction_id uuid NOT NULL UNIQUE,
    status varchar(32) NOT NULL DEFAULT 'CONFIRMED' CHECK (status IN ('CONFIRMED', 'REVERSED')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (payable_id, tenant, tenant_owner, workspace_id) REFERENCES payables(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (receivable_id, tenant, tenant_owner, workspace_id) REFERENCES receivables(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (financial_account_id, tenant, tenant_owner, workspace_id) REFERENCES financial_accounts(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (transaction_id, tenant, tenant_owner, workspace_id) REFERENCES financial_transactions(id, tenant, tenant_owner, workspace_id),
    CHECK (num_nonnulls(payable_id,receivable_id)=1)
);

CREATE INDEX financial_movements_balance_idx ON financial_movements(tenant, workspace_id, financial_account_id, posted_at) INCLUDE (amount_signed);
CREATE INDEX financial_movements_period_idx ON financial_movements(tenant, workspace_id, posted_at);
CREATE INDEX financial_transactions_period_idx ON financial_transactions(tenant, workspace_id, effective_date DESC, id);
CREATE INDEX payables_due_idx ON payables(tenant, workspace_id, due_date, status);
CREATE INDEX receivables_due_idx ON receivables(tenant, workspace_id, due_date, status);
CREATE INDEX payments_payable_idx ON payments(tenant,workspace_id,payable_id);
CREATE INDEX payments_receivable_idx ON payments(tenant,workspace_id,receivable_id);

-- Vendas e orçamentos
CREATE TABLE customers (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    name varchar(160) NOT NULL,
    document_type varchar(16),
    document_number varchar(32),
    email varchar(254),
    phone varchar(40),
    address varchar(500),
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    UNIQUE(workspace_id,document_number)
);
CREATE TABLE catalog_items (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    sku varchar(60),
    name varchar(160) NOT NULL,
    kind varchar(32) NOT NULL CHECK (kind IN ('PRODUCT', 'SERVICE')),
    unit varchar(24) NOT NULL DEFAULT 'UN',
    base_price numeric(19,4) NOT NULL CHECK (base_price >= 0),
    currency char(3) NOT NULL DEFAULT 'BRL',
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    UNIQUE(workspace_id,sku)
);
CREATE TABLE sales (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    customer_id uuid NOT NULL,
    sale_number varchar(40) NOT NULL,
    sale_date date NOT NULL,
    status varchar(32) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'CONFIRMED', 'CANCELED')),
    subtotal numeric(19,4) NOT NULL CHECK (subtotal >= 0),
    discount_total numeric(19,4) NOT NULL DEFAULT 0 CHECK (discount_total >= 0),
    tax_total numeric(19,4) NOT NULL DEFAULT 0 CHECK (tax_total >= 0),
    total numeric(19,4) NOT NULL CHECK (total > 0),
    currency char(3) NOT NULL DEFAULT 'BRL',
    confirmed_at timestamptz,
    version integer NOT NULL DEFAULT 0,
    installment_count integer NOT NULL CHECK (installment_count BETWEEN 1 AND 36),
    first_due_date date NOT NULL,
    interval_days integer NOT NULL DEFAULT 30 CHECK (interval_days BETWEEN 1 AND 365),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id) REFERENCES customers(id, tenant, tenant_owner, workspace_id),
    UNIQUE(workspace_id,sale_number)
);
CREATE TABLE sale_items (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    sale_id uuid NOT NULL,
    catalog_item_id uuid,
    description_snapshot varchar(240) NOT NULL,
    unit_snapshot varchar(24) NOT NULL,
    quantity numeric(18,4) NOT NULL CHECK (quantity > 0),
    unit_price numeric(19,4) NOT NULL CHECK (unit_price >= 0),
    discount_amount numeric(19,4) NOT NULL DEFAULT 0 CHECK (discount_amount >= 0),
    line_total numeric(19,4) NOT NULL CHECK (line_total >= 0),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (sale_id, tenant, tenant_owner, workspace_id) REFERENCES sales(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (catalog_item_id, tenant, tenant_owner, workspace_id) REFERENCES catalog_items(id, tenant, tenant_owner, workspace_id)
);
CREATE TABLE sale_installments (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    sale_id uuid NOT NULL,
    sequence integer NOT NULL CHECK (sequence > 0),
    due_date date NOT NULL,
    amount numeric(19,4) NOT NULL CHECK (amount > 0),
    receivable_id uuid NOT NULL UNIQUE,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (sale_id, tenant, tenant_owner, workspace_id) REFERENCES sales(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (receivable_id, tenant, tenant_owner, workspace_id) REFERENCES receivables(id, tenant, tenant_owner, workspace_id),
    UNIQUE(sale_id, sequence)
);
ALTER TABLE receivables ADD FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id) REFERENCES customers(id, tenant, tenant_owner, workspace_id), ADD FOREIGN KEY (sale_id, tenant, tenant_owner, workspace_id) REFERENCES sales(id, tenant, tenant_owner, workspace_id);
CREATE TABLE budgets (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    name varchar(160) NOT NULL,
    period_start date NOT NULL,
    period_end date NOT NULL,
    status varchar(32) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'SUBMITTED', 'APPROVED', 'REJECTED', 'ACTIVE', 'CLOSED', 'ARCHIVED')),
    submitted_by uuid,
    approved_by uuid,
    approved_at timestamptz,
    version integer NOT NULL DEFAULT 0,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (tenant, submitted_by) REFERENCES accounts_users(tenant, user_id),
    FOREIGN KEY (tenant, approved_by) REFERENCES accounts_users(tenant, user_id),
    CHECK(period_end >= period_start)
);
CREATE TABLE budget_lines (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    budget_id uuid NOT NULL,
    category_id uuid NOT NULL,
    limit_amount numeric(19,4) NOT NULL CHECK (limit_amount >= 0),
    alert_percentage numeric(5,2) NOT NULL DEFAULT 80 CHECK (alert_percentage BETWEEN 0 AND 100),
    notes varchar(500),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (budget_id, tenant, tenant_owner, workspace_id) REFERENCES budgets(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (category_id, tenant, tenant_owner, workspace_id) REFERENCES financial_categories(id, tenant, tenant_owner, workspace_id),
    UNIQUE (budget_id,category_id)
);
CREATE TABLE budget_approvals (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    budget_id uuid NOT NULL,
    user_id uuid NOT NULL,
    decision varchar(32) NOT NULL CHECK (decision IN ('APPROVED', 'REJECTED')),
    comment varchar(500),
    decided_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces(id, tenant, tenant_owner),
    FOREIGN KEY (budget_id, tenant, tenant_owner, workspace_id) REFERENCES budgets(id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (tenant, user_id) REFERENCES accounts_users(tenant, user_id)
);

CREATE INDEX sales_period_idx ON sales(tenant, workspace_id, confirmed_at);
CREATE INDEX sale_items_sale_idx ON sale_items(tenant, workspace_id, sale_id);
CREATE INDEX budgets_period_idx ON budgets(tenant, workspace_id, period_start, period_end);
CREATE INDEX budget_approvals_budget_idx ON budget_approvals(tenant, workspace_id, budget_id);

-- Automações
CREATE TABLE workflows (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    name varchar(120) NOT NULL,
    status varchar(16) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','PUBLISHED','PAUSED')),
    published_version integer,
    definition_json jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 0,
    UNIQUE(id,tenant,tenant_owner,workspace_id),
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (workspace_id,tenant,tenant_owner) REFERENCES workspaces(id,tenant,tenant_owner)
);
CREATE INDEX workflows_workspace_idx ON workflows(tenant,workspace_id,created_at DESC,id);
CREATE INDEX workflows_published_idx ON workflows(id) WHERE status='PUBLISHED';

CREATE TABLE workflow_versions (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workflow_id uuid NOT NULL,
    version_number integer NOT NULL CHECK (version_number>0),
    definition_json jsonb NOT NULL,
    published_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(id,tenant,tenant_owner,workspace_id),
    UNIQUE(workflow_id,version_number),
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (workspace_id,tenant,tenant_owner) REFERENCES workspaces(id,tenant,tenant_owner),
    FOREIGN KEY (workflow_id,tenant,tenant_owner,workspace_id) REFERENCES workflows(id,tenant,tenant_owner,workspace_id)
);

CREATE TABLE workflow_runs (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workflow_version_id uuid NOT NULL,
    trigger_kind varchar(32) NOT NULL,
    event_id uuid NOT NULL,
    source_id uuid NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('PENDING','COMPLETED','SKIPPED','FAILED')),
    started_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    error_code varchar(60),
    attempts integer NOT NULL DEFAULT 0,
    UNIQUE(workflow_version_id,event_id),
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (workspace_id,tenant,tenant_owner) REFERENCES workspaces(id,tenant,tenant_owner),
    FOREIGN KEY (workflow_version_id,tenant,tenant_owner,workspace_id) REFERENCES workflow_versions(id,tenant,tenant_owner,workspace_id)
);
CREATE INDEX workflow_run_history_idx ON workflow_runs(workflow_version_id,started_at DESC,id);

CREATE TABLE workflow_source_events (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    kind varchar(32) NOT NULL CHECK (kind IN ('BUDGET_SUBMITTED','EXPENSE_CONFIRMED')),
    source_id uuid NOT NULL,
    amount numeric(19,4) NOT NULL,
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (workspace_id,tenant,tenant_owner) REFERENCES workspaces(id,tenant,tenant_owner)
);
CREATE INDEX workflow_source_events_idx ON workflow_source_events(tenant,workspace_id,kind,created_at,id);

CREATE FUNCTION almach_workflow_expense_event() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,public AS $$
BEGIN
    IF NEW.type='EXPENSE' AND NEW.status='CONFIRMED'
       AND NEW.reversed_transaction_id IS NULL
       AND (TG_OP='INSERT' OR OLD.status IS DISTINCT FROM NEW.status) THEN
        INSERT INTO public.workflow_source_events(tenant,tenant_owner,workspace_id,kind,source_id,amount)
        VALUES(NEW.tenant,NEW.tenant_owner,NEW.workspace_id,'EXPENSE_CONFIRMED',NEW.id,NEW.amount);
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER workflow_expense_confirmed AFTER INSERT OR UPDATE OF status ON financial_transactions
FOR EACH ROW EXECUTE FUNCTION almach_workflow_expense_event();

CREATE FUNCTION almach_workflow_budget_event() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,public AS $$
BEGIN
    IF NEW.status='SUBMITTED' AND OLD.status IS DISTINCT FROM NEW.status THEN
        INSERT INTO public.workflow_source_events(tenant,tenant_owner,workspace_id,kind,source_id,amount)
        SELECT NEW.tenant,NEW.tenant_owner,NEW.workspace_id,'BUDGET_SUBMITTED',NEW.id,coalesce(sum(limit_amount),0)
        FROM public.budget_lines WHERE tenant=NEW.tenant AND workspace_id=NEW.workspace_id AND budget_id=NEW.id;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER workflow_budget_submitted AFTER UPDATE OF status ON budgets
FOR EACH ROW EXECUTE FUNCTION almach_workflow_budget_event();

CREATE INDEX notification_workspaces_idx ON notification_events(tenant,user_id,(payload_json->>'workspaceId'),created_at DESC,id);

CREATE FUNCTION almach_workflow_targets(after_id uuid)
RETURNS TABLE(id uuid, tenant uuid, tenant_owner uuid, workspace_id uuid, timezone varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path=pg_catalog,public AS $$
    SELECT w.id,w.tenant,w.tenant_owner,w.workspace_id,c.timezone
    FROM public.workflows w
    JOIN public.accounts a ON a.id=w.tenant AND a.tenant_owner=w.tenant_owner AND a.status='ACTIVE'
    JOIN public.whitelabels wl ON wl.id=w.tenant_owner AND wl.status='ACTIVE'
    JOIN public.workspaces c ON c.id=w.workspace_id AND c.tenant=w.tenant AND c.status='ACTIVE'
    JOIN public.features f ON f.feature_key='WORKFLOWS' AND f.status='ACTIVE'
    LEFT JOIN public.account_features e ON e.account_id=w.tenant AND e.feature_id=f.id
    WHERE w.status='PUBLISHED' AND w.published_version IS NOT NULL
      AND (e.id IS NULL AND f.default_enabled OR e.enabled AND (e.expires_at IS NULL OR e.expires_at>now()))
      AND (after_id IS NULL OR w.id>after_id)
    ORDER BY w.id LIMIT 32
$$;
REVOKE ALL ON FUNCTION almach_workflow_targets(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION almach_workflow_targets(uuid) TO "hourtech-app";

-- Isolamento e imutabilidade
DO $$
DECLARE relation text;
DECLARE rule text;
DECLARE workspace_tables text[] := ARRAY[
    'financial_accounts','financial_categories','financial_transactions','financial_movements','transfers',
    'payables','receivables','payments','customers','catalog_items','sales','sale_items','sale_installments',
    'budgets','budget_lines','budget_approvals','workflows','workflow_versions','workflow_runs','workflow_source_events'
];
DECLARE scoped_tables text[] := workspace_tables || ARRAY[
    'accounts','workspaces','accounts_users','workspace_members','account_features',
    'invitations','refresh_sessions','audit_logs',
    'idempotency_keys','outbox_events','notification_events','whitelabels','features'
];
BEGIN
  FOREACH relation IN ARRAY scoped_tables LOOP
    IF to_regclass('public.' || relation) IS NULL THEN CONTINUE; END IF;
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', relation);
    EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY', relation);
    rule := 'tenant = nullif(current_setting(''app.tenant_id'', true), '''')::uuid'
         || ' AND tenant_owner = nullif(current_setting(''app.tenant_owner_id'', true), '''')::uuid';
    IF relation = ANY(workspace_tables) THEN
      rule := rule || ' AND workspace_id = nullif(current_setting(''app.workspace_id'', true), '''')::uuid';
    END IF;
    IF relation NOT IN ('whitelabels','features') THEN
      EXECUTE format('CREATE POLICY runtime_scope ON public.%I TO "hourtech-app" USING (%s) WITH CHECK (%s)', relation, rule, rule);
      EXECUTE format('GRANT SELECT, INSERT, UPDATE ON public.%I TO "hourtech-app"', relation);
    END IF;
    IF relation IN ('whitelabels','features','accounts','outbox_events','idempotency_keys','workflows','account_features','workspaces') THEN
      EXECUTE format('CREATE POLICY scoped_catalog_reader ON public.%I FOR SELECT TO %I USING (true)', relation, current_user);
    END IF;
  END LOOP;
END $$;

REVOKE UPDATE ON financial_movements, audit_logs, budget_approvals FROM "hourtech-app";
GRANT DELETE ON sale_items, budget_lines, workspaces, workspace_members, financial_categories TO "hourtech-app";

CREATE FUNCTION almach_brand(host text, use_default boolean)
RETURNS TABLE(id uuid, name varchar, slug varchar, logo_url text, primary_color varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT w.id,w.name,w.slug,w.logo_url,w.primary_color
    FROM public.whitelabels w
    WHERE w.status='ACTIVE' AND w.verified_domain
      AND (w.primary_domain=host OR (use_default AND w.slug='almach'))
    ORDER BY (w.primary_domain=host) DESC LIMIT 1
$$;

CREATE FUNCTION almach_account(account_slug text, owner_id uuid)
RETURNS TABLE(id uuid, tenant_owner uuid, slug varchar, name varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT a.id,a.tenant_owner,a.slug,a.name
    FROM public.accounts a
    WHERE a.slug=account_slug AND a.tenant_owner=owner_id AND a.status='ACTIVE' AND a.plan_code<>'PLATFORM'
$$;

CREATE FUNCTION almach_feature_catalog()
RETURNS TABLE(id uuid, feature_key varchar, default_enabled boolean)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT f.id,f.feature_key,f.default_enabled FROM public.features f WHERE f.status='ACTIVE'
$$;

CREATE FUNCTION almach_outbox_scopes()
RETURNS TABLE(tenant uuid, tenant_owner uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT pending.tenant,pending.tenant_owner FROM public.outbox_events pending
    WHERE pending.available_at<=now() AND pending.published_at IS NULL AND pending.event_type='EMAIL'
    GROUP BY pending.tenant,pending.tenant_owner ORDER BY min(pending.available_at) LIMIT 32
$$;

REVOKE ALL ON FUNCTION almach_brand(text,boolean), almach_account(text,uuid), almach_feature_catalog(), almach_outbox_scopes() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION almach_brand(text,boolean), almach_account(text,uuid), almach_feature_catalog(), almach_outbox_scopes() TO "hourtech-app";

CREATE FUNCTION almach_slug_taken(candidate text)
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT EXISTS (SELECT 1 FROM public.accounts a WHERE a.slug=candidate)
$$;

CREATE FUNCTION almach_registration(owner_id uuid, registration_key text)
RETURNS TABLE(id uuid, slug varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT a.id,a.slug FROM public.idempotency_keys k JOIN public.accounts a ON a.id=k.tenant
    WHERE k.tenant_owner=owner_id AND k.endpoint='REGISTER' AND k.key=registration_key
      AND a.status='ACTIVE'
$$;

REVOKE ALL ON FUNCTION almach_slug_taken(text), almach_registration(uuid,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION almach_slug_taken(text), almach_registration(uuid,text) TO "hourtech-app";

-- Console da plataforma
CREATE TABLE whitelabel_domains (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL REFERENCES accounts(id),
    tenant_owner uuid NOT NULL REFERENCES whitelabels(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    hostname varchar(253) NOT NULL UNIQUE,
    challenge varchar(64),
    verified_at timestamptz
);
INSERT INTO whitelabel_domains(tenant,tenant_owner,hostname,verified_at)
SELECT tenant,id,primary_domain,now() FROM whitelabels WHERE verified_domain;
ALTER TABLE whitelabel_domains ENABLE ROW LEVEL SECURITY;
ALTER TABLE whitelabel_domains FORCE ROW LEVEL SECURITY;
GRANT SELECT,INSERT,UPDATE ON whitelabel_domains TO "hourtech-app";
DO $$ BEGIN
    EXECUTE format('CREATE POLICY verified_domain_lookup ON whitelabel_domains FOR SELECT TO %I USING (verified_at IS NOT NULL)',current_user);
END $$;

CREATE FUNCTION almach_platform_enabled() RETURNS boolean
LANGUAGE sql STABLE SET search_path=pg_catalog,public AS $$
    SELECT coalesce(current_setting('app.platform_access',true)='true'
       AND current_setting('app.tenant_id',true)='019aa000-0000-7000-8000-000000000002'
       AND current_setting('app.tenant_owner_id',true)='019aa000-0000-7000-8000-000000000001',false)
$$;

CREATE POLICY platform_brands ON whitelabels TO "hourtech-app" USING (almach_platform_enabled())
WITH CHECK (almach_platform_enabled() AND tenant='019aa000-0000-7000-8000-000000000002');
GRANT SELECT,INSERT,UPDATE ON whitelabels TO "hourtech-app";
CREATE POLICY platform_domains ON whitelabel_domains TO "hourtech-app" USING (almach_platform_enabled())
WITH CHECK (almach_platform_enabled() AND tenant='019aa000-0000-7000-8000-000000000002');
CREATE POLICY platform_accounts_read ON accounts FOR SELECT TO "hourtech-app" USING (almach_platform_enabled());
CREATE POLICY platform_accounts_change ON accounts FOR UPDATE TO "hourtech-app"
    USING (almach_platform_enabled() AND plan_code<>'PLATFORM') WITH CHECK (almach_platform_enabled() AND plan_code<>'PLATFORM');
CREATE POLICY platform_entitlements ON account_features TO "hourtech-app"
    USING (almach_platform_enabled()) WITH CHECK (almach_platform_enabled());

CREATE OR REPLACE FUNCTION almach_brand(host text, use_default boolean)
RETURNS TABLE(id uuid, name varchar, slug varchar, logo_url text, primary_color varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path=pg_catalog,public AS $$
    SELECT w.id,w.name,w.slug,w.logo_url,w.primary_color
    FROM public.whitelabels w
    LEFT JOIN public.whitelabel_domains d ON d.tenant_owner=w.id AND d.hostname=host AND d.verified_at IS NOT NULL
    WHERE w.status='ACTIVE' AND (d.id IS NOT NULL OR (use_default AND w.id='019aa000-0000-7000-8000-000000000001'))
    ORDER BY (d.id IS NOT NULL) DESC LIMIT 1
$$;

CREATE OR REPLACE FUNCTION almach_account(account_slug text, owner_id uuid)
RETURNS TABLE(id uuid, tenant_owner uuid, slug varchar, name varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path=pg_catalog,public AS $$
    SELECT a.id,a.tenant_owner,a.slug,a.name FROM public.accounts a
    WHERE a.slug=account_slug AND a.tenant_owner=owner_id AND a.status='ACTIVE'
      AND (a.plan_code<>'PLATFORM' OR (a.id='019aa000-0000-7000-8000-000000000002'
         AND owner_id='019aa000-0000-7000-8000-000000000001'))
$$;

CREATE TABLE platform_mfa_state (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL UNIQUE,
    last_tick bigint NOT NULL DEFAULT -1,
    attempts integer NOT NULL DEFAULT 0,
    window_start timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (tenant, user_id) REFERENCES accounts_users(tenant, user_id),
    CHECK(tenant='019aa000-0000-7000-8000-000000000002')
);
CREATE TABLE platform_grants (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL,
    family_id uuid NOT NULL,
    token_hash char(64) NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL DEFAULT now()+interval '10 minutes',
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (tenant, user_id) REFERENCES accounts_users(tenant, user_id),
    CHECK(tenant='019aa000-0000-7000-8000-000000000002')
);
CREATE INDEX platform_grants_user_idx ON platform_grants(user_id,expires_at);
DO $$
DECLARE relation text;
DECLARE rule text := 'tenant=nullif(current_setting(''app.tenant_id'',true),'''')::uuid AND tenant_owner=nullif(current_setting(''app.tenant_owner_id'',true),'''')::uuid';
BEGIN
    FOREACH relation IN ARRAY ARRAY['platform_mfa_state','platform_grants'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',relation);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',relation);
        EXECUTE format('CREATE POLICY runtime_platform ON %I TO "hourtech-app" USING (%s) WITH CHECK (%s)',relation,rule,rule);
        EXECUTE format('GRANT SELECT,INSERT,UPDATE,DELETE ON %I TO "hourtech-app"',relation);
    END LOOP;
END $$;

-- Registro restrito de contas
DO $$
BEGIN
    EXECUTE format('CREATE POLICY registration_insert ON public.accounts FOR INSERT TO %I WITH CHECK (
        tenant = nullif(current_setting(''app.tenant_id'', true), '''')::uuid
        AND tenant_owner = nullif(current_setting(''app.tenant_owner_id'', true), '''')::uuid
        AND plan_code = ''STANDARD'' AND role = ''ADMIN'')', current_user);
END $$;

REVOKE INSERT ON public.accounts FROM "hourtech-app";

CREATE FUNCTION public.almach_provision_account(workspace_id uuid, brand_id uuid, workspace_name text, account_slug text)
RETURNS void LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    INSERT INTO public.accounts (id,tenant,tenant_owner,name,slug,role)
    SELECT workspace_id,workspace_id,w.id,workspace_name,account_slug,'ADMIN'
    FROM public.whitelabels w
    WHERE w.id=brand_id AND w.status='ACTIVE' AND (w.verified_domain OR EXISTS (
      SELECT 1 FROM public.whitelabel_domains d WHERE d.tenant_owner=w.id AND d.verified_at IS NOT NULL
    ))
$$;

REVOKE ALL ON FUNCTION public.almach_provision_account(uuid,uuid,text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.almach_provision_account(uuid,uuid,text,text) TO "hourtech-app";

-- Global credentials: authentication can see only the identified credential, while
-- tenant reads can see the users linked to the selected account.
ALTER TABLE public.users ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.users FORCE ROW LEVEL SECURITY;
CREATE POLICY user_read ON public.users FOR SELECT TO "hourtech-app" USING (
    id = nullif(current_setting('app.auth_user_id', true), '')::uuid
    OR normalized_email = nullif(current_setting('app.auth_email', true), '')
    OR password_reset_token_hash = nullif(current_setting('app.auth_token', true), '')
    OR email_verification_token_hash = nullif(current_setting('app.auth_token', true), '')
    OR EXISTS (SELECT 1 FROM public.accounts_users m WHERE m.user_id = users.id
        AND m.tenant = nullif(current_setting('app.tenant_id', true), '')::uuid)
);
CREATE POLICY user_create ON public.users FOR INSERT TO "hourtech-app" WITH CHECK (
    normalized_email = nullif(current_setting('app.auth_email', true), '')
);
CREATE POLICY user_write ON public.users FOR UPDATE TO "hourtech-app" USING (
    id = nullif(current_setting('app.auth_user_id', true), '')::uuid
) WITH CHECK (id = nullif(current_setting('app.auth_user_id', true), '')::uuid);
GRANT SELECT, INSERT, UPDATE ON public.users TO "hourtech-app";

CREATE TABLE public.login_account_choices (
    tenant_owner uuid NOT NULL REFERENCES public.whitelabels(id),
    user_id uuid NOT NULL REFERENCES public.users(id),
    credential_version integer NOT NULL,
    token_hash varchar(64) NOT NULL UNIQUE,
    account_ids jsonb NOT NULL,
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_owner, user_id)
);
ALTER TABLE public.login_account_choices ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.login_account_choices FORCE ROW LEVEL SECURITY;
CREATE POLICY choice_brand_scope ON public.login_account_choices TO "hourtech-app"
    USING (tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid);
GRANT SELECT, INSERT, UPDATE, DELETE ON public.login_account_choices TO "hourtech-app";

CREATE FUNCTION public.almach_user_accounts(owner_id uuid, actor_id uuid)
RETURNS TABLE(id uuid, name varchar, slug varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT a.id, a.name, a.slug
    FROM public.accounts_users m
    JOIN public.accounts a ON a.id = m.tenant AND a.tenant_owner = m.tenant_owner
    JOIN public.users u ON u.id = m.user_id
    WHERE m.tenant_owner = owner_id AND m.user_id = actor_id
      AND u.status = 'ACTIVE' AND m.status = 'ACTIVE' AND a.status = 'ACTIVE'
    ORDER BY a.name, a.id
$$;
REVOKE ALL ON FUNCTION public.almach_user_accounts(uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.almach_user_accounts(uuid, uuid) TO "hourtech-app";
