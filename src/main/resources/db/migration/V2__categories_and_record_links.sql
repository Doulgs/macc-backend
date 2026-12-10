ALTER TABLE financial_categories RENAME TO categories;
ALTER TABLE categories DROP CONSTRAINT financial_categories_kind_check;
ALTER TABLE categories
    ADD CONSTRAINT categories_kind_check CHECK (kind IN ('INCOME', 'EXPENSE', 'GENERAL')),
    ADD COLUMN description varchar(500),
    ADD COLUMN icon varchar(64) CHECK (icon ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    ADD COLUMN color varchar(7) CHECK (color ~ '^#[0-9A-Fa-f]{6}$');

CREATE VIEW financial_categories WITH (security_invoker = true) AS
SELECT id,
       tenant,
       tenant_owner,
       created_at,
       updated_at,
       workspace_id,
       parent_id,
       name,
       kind,
       status
FROM categories
WHERE kind IN ('INCOME', 'EXPENSE') WITH LOCAL CHECK
OPTION;
GRANT SELECT, INSERT, UPDATE, DELETE ON financial_categories TO "hourtech-app";

CREATE TABLE categories_link
(
    id           uuid PRIMARY KEY     DEFAULT uuidv7(),
    tenant       uuid        NOT NULL,
    tenant_owner uuid        NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid        NOT NULL,
    category_id  uuid        NOT NULL,
    record_type  varchar(32) NOT NULL CHECK (record_type IN
                                             ('financial-accounts', 'transactions', 'transfers', 'payables',
                                              'receivables',
                                              'sales', 'customers', 'catalog-items', 'budgets', 'workflows')),
    record_id    uuid        NOT NULL,
    UNIQUE (tenant, workspace_id, record_type, record_id, category_id),
    FOREIGN KEY (category_id, tenant, tenant_owner, workspace_id)
        REFERENCES categories (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
CREATE INDEX categories_link_category_idx ON categories_link (category_id);
ALTER TABLE categories_link ENABLE ROW LEVEL SECURITY;
ALTER TABLE categories_link FORCE ROW LEVEL SECURITY;
CREATE
POLICY categories_link_scope ON categories_link TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, DELETE ON categories_link TO "hourtech-app";

ALTER TABLE financial_accounts
    ADD COLUMN icon varchar(64) CHECK (icon ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    ADD COLUMN color varchar (7) CHECK (color ~ '^#[0-9A-Fa-f]{6}$');

ALTER TABLE catalog_items
    ADD COLUMN icon varchar(64) CHECK (icon ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    ADD COLUMN color varchar (7) CHECK (color ~ '^#[0-9A-Fa-f]{6}$');
