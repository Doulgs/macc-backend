ALTER TABLE customers
    ADD COLUMN code text GENERATED ALWAYS AS ('CLI-' || upper(replace(id::text, '-', ''))) STORED,
    ADD COLUMN person_type varchar(16) CHECK (person_type IN ('INDIVIDUAL', 'COMPANY')),
    ADD COLUMN trade_name varchar(160),
    ADD COLUMN identity_document varchar(32),
    ADD COLUMN state_registration varchar(32),
    ADD COLUMN municipal_registration varchar(32),
    ADD COLUMN birth_date date,
    ADD COLUMN foundation_date date,
    ADD COLUMN avatar_url varchar(2048),
    ADD COLUMN notes varchar(4000),
    ADD COLUMN billing_email varchar(254),
    ADD COLUMN mobile_phone varchar(40),
    ADD COLUMN whatsapp varchar(40),
    ADD COLUMN website varchar(2048),
    ADD COLUMN preferred_contact_channel varchar(40),
    ADD COLUMN source varchar(80),
    ADD COLUMN segment varchar(160),
    ADD COLUMN category_id uuid,
    ADD COLUMN assigned_user_id uuid,
    ADD COLUMN classification varchar(80),
    ADD COLUMN lifecycle_stage varchar(80),
    ADD COLUMN inactive_reason varchar(500),
    ADD COLUMN marketing_opt_in boolean NOT NULL DEFAULT false,
    ADD FOREIGN KEY (category_id, tenant, tenant_owner, workspace_id)
        REFERENCES categories (id, tenant, tenant_owner, workspace_id),
    ADD FOREIGN KEY (tenant, assigned_user_id, workspace_id)
        REFERENCES workspace_members (tenant, user_id, workspace_id);

CREATE UNIQUE INDEX customers_tenant_document_idx ON customers (tenant, document_number)
    WHERE document_number IS NOT NULL;

UPDATE customers SET person_type = CASE document_type WHEN 'CPF' THEN 'INDIVIDUAL' WHEN 'CNPJ' THEN 'COMPANY' END
WHERE document_type IN ('CPF', 'CNPJ');

CREATE TABLE customer_contacts (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    customer_id uuid NOT NULL,
    name varchar(160) NOT NULL,
    role varchar(100),
    email varchar(254),
    phone varchar(40),
    whatsapp varchar(40),
    decision_role varchar(80),
    influence varchar(16),
    sentiment varchar(16),
    sponsor boolean NOT NULL DEFAULT false,
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
CREATE INDEX customer_contacts_customer_idx ON customer_contacts (tenant, workspace_id, customer_id);
ALTER TABLE customer_contacts ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_contacts FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_contacts_scope ON customer_contacts TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_contacts TO "hourtech-app";

CREATE TABLE customer_addresses (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    customer_id uuid NOT NULL,
    label varchar(100) NOT NULL,
    type varchar(32) NOT NULL CHECK (type IN ('RESIDENTIAL', 'BUSINESS', 'BILLING', 'SHIPPING', 'SERVICE')),
    zip_code varchar(20),
    street varchar(200),
    number varchar(24),
    complement varchar(120),
    neighborhood varchar(120),
    city varchar(120),
    state varchar(80),
    country varchar(80),
    latitude numeric(9,6) CHECK (latitude BETWEEN -90 AND 90),
    longitude numeric(9,6) CHECK (longitude BETWEEN -180 AND 180),
    is_primary boolean NOT NULL DEFAULT false,
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
CREATE INDEX customer_addresses_customer_idx ON customer_addresses (tenant, workspace_id, customer_id);
ALTER TABLE customer_addresses ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_addresses FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_addresses_scope ON customer_addresses TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_addresses TO "hourtech-app";

CREATE TABLE customer_financials (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    customer_id uuid NOT NULL,
    credit_limit numeric(19,4) CHECK (credit_limit >= 0),
    default_discount numeric(7,4) CHECK (default_discount BETWEEN 0 AND 100),
    preferred_payment_method varchar(40),
    payment_term varchar(120),
    preferred_due_day smallint CHECK (preferred_due_day BETWEEN 1 AND 31),
    allow_credit boolean NOT NULL DEFAULT false,
    financial_blocked boolean NOT NULL DEFAULT false,
    financial_notes varchar(4000),
    UNIQUE (customer_id),
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
ALTER TABLE customer_financials ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_financials FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_financials_scope ON customer_financials TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_financials TO "hourtech-app";

CREATE TABLE customer_attachments (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    customer_id uuid NOT NULL,
    name varchar(160) NOT NULL,
    url varchar(2048) NOT NULL,
    description varchar(500),
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
CREATE INDEX customer_attachments_customer_idx ON customer_attachments (tenant, workspace_id, customer_id);
ALTER TABLE customer_attachments ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_attachments FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_attachments_scope ON customer_attachments TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_attachments TO "hourtech-app";

CREATE TABLE customer_interactions (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    customer_id uuid NOT NULL,
    occurred_at date NOT NULL,
    channel varchar(40) NOT NULL,
    description varchar(4000) NOT NULL,
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
CREATE INDEX customer_interactions_customer_idx ON customer_interactions (tenant, workspace_id, customer_id);
ALTER TABLE customer_interactions ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_interactions FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_interactions_scope ON customer_interactions TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_interactions TO "hourtech-app";

CREATE TABLE tags (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    name varchar(80) NOT NULL,
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    UNIQUE (tenant, workspace_id, name),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces (id, tenant, tenant_owner)
);
ALTER TABLE tags ENABLE ROW LEVEL SECURITY;
ALTER TABLE tags FORCE ROW LEVEL SECURITY;
CREATE POLICY tags_scope ON tags TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON tags TO "hourtech-app";

CREATE TABLE customer_tags (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    customer_id uuid NOT NULL,
    tag_id uuid NOT NULL,
    UNIQUE (customer_id, tag_id),
    FOREIGN KEY (tag_id, tenant, tenant_owner, workspace_id)
        REFERENCES tags (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
ALTER TABLE customer_tags ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_tags FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_tags_scope ON customer_tags TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_tags TO "hourtech-app";

CREATE UNIQUE INDEX customer_addresses_primary_idx ON customer_addresses (customer_id) WHERE is_primary;
