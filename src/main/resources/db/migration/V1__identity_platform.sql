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
        '019aa000-0000-7000-8000-000000000001','MACC','macc','macc.local',true,
        '/brand/icon.webp','#1283E2');
INSERT INTO accounts (id, tenant, tenant_owner, name, slug, role, plan_code)
VALUES ('019aa000-0000-7000-8000-000000000002','019aa000-0000-7000-8000-000000000002',
        '019aa000-0000-7000-8000-000000000001','MACC Platform','macc-platform','ADMIN','PLATFORM');

CREATE TABLE users (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    full_name varchar(160) NOT NULL,
    email varchar(254) NOT NULL,
    normalized_email varchar(254) NOT NULL,
    password_hash varchar(128) NOT NULL,
    email_verified_at timestamptz,
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    last_login_at timestamptz,
    session_version integer NOT NULL DEFAULT 0,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (tenant, normalized_email)
);
CREATE TABLE companies (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    legal_name varchar(160) NOT NULL,
    trade_name varchar(160),
    document_type varchar(16),
    document_number varchar(32),
    currency char(3) NOT NULL DEFAULT 'BRL',
    timezone varchar(64) NOT NULL DEFAULT 'America/Sao_Paulo',
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    is_primary boolean NOT NULL DEFAULT false,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    UNIQUE (tenant, document_number)
);
CREATE UNIQUE INDEX companies_primary_uq ON companies(tenant) WHERE is_primary;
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
    FOREIGN KEY (user_id, tenant, tenant_owner) REFERENCES users(id, tenant, tenant_owner),
    UNIQUE (tenant, user_id)
);
CREATE TABLE users_companies (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL,
    company_id uuid NOT NULL,
    company_role varchar(32) NOT NULL CHECK (company_role IN ('ADMIN', 'FINANCE', 'SALES', 'VIEWER')),
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (company_id, tenant, tenant_owner) REFERENCES companies(id, tenant, tenant_owner),
    FOREIGN KEY (user_id, tenant, tenant_owner) REFERENCES users(id, tenant, tenant_owner),
    UNIQUE (tenant, user_id, company_id)
);
CREATE INDEX users_companies_company_idx ON users_companies(tenant,company_id,user_id);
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
 ('ADVANCED_REPORTS','Relatórios'),('WORKFLOWS','Automações'),('MULTI_COMPANY','Múltiplas empresas'),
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
    company_id uuid NOT NULL,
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
    FOREIGN KEY (company_id, tenant, tenant_owner) REFERENCES companies(id, tenant, tenant_owner),
    FOREIGN KEY (invited_by, tenant, tenant_owner) REFERENCES users(id, tenant, tenant_owner)
);
CREATE INDEX invitations_company_idx ON invitations(tenant,company_id,email);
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
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (user_id, tenant, tenant_owner) REFERENCES users(id, tenant, tenant_owner)
);
CREATE INDEX refresh_sessions_family_idx ON refresh_sessions(tenant,family_id);
CREATE INDEX refresh_sessions_user_idx ON refresh_sessions(tenant,user_id);
CREATE TABLE password_reset_tokens (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL,
    token_hash char(64) NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    used_at timestamptz,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (user_id, tenant, tenant_owner) REFERENCES users(id, tenant, tenant_owner)
);
CREATE TABLE email_verification_tokens (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text, 15, 1) = '7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL,
    token_hash char(64) NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    used_at timestamptz,
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (user_id, tenant, tenant_owner) REFERENCES users(id, tenant, tenant_owner)
);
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
    company_id uuid,
    before_json jsonb,
    after_json jsonb,
    ip_hash char(64),
    correlation_id varchar(80),
    UNIQUE (id, tenant, tenant_owner),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (actor_user_id, tenant, tenant_owner) REFERENCES users(id, tenant, tenant_owner),
    FOREIGN KEY (company_id, tenant, tenant_owner) REFERENCES companies(id, tenant, tenant_owner)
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
    FOREIGN KEY (actor_user_id, tenant, tenant_owner) REFERENCES users(id, tenant, tenant_owner),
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
    FOREIGN KEY (user_id, tenant, tenant_owner) REFERENCES users(id, tenant, tenant_owner)
);
