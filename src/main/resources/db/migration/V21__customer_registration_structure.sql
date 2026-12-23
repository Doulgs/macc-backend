-- Fiscal identification belongs to the customer, but has its own lifecycle and workspace scope.
ALTER TABLE customers NO FORCE ROW LEVEL SECURITY;
ALTER TABLE customers ADD CONSTRAINT customers_document_owner_key
    UNIQUE (id, tenant, tenant_owner, workspace_id, is_default_consumer);

CREATE TABLE customer_documents (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    customer_id uuid NOT NULL UNIQUE,
    customer_is_default_consumer boolean NOT NULL DEFAULT false CHECK (NOT customer_is_default_consumer),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    document_type varchar(16),
    document_number varchar(32),
    identity_document varchar(32),
    state_registration varchar(32),
    municipal_registration varchar(32),
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id, customer_is_default_consumer)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id, is_default_consumer) ON DELETE CASCADE,
    UNIQUE (tenant, workspace_id, document_number)
);

INSERT INTO customer_documents (tenant, tenant_owner, workspace_id, customer_id, document_type,
    document_number, identity_document, state_registration, municipal_registration)
SELECT tenant, tenant_owner, workspace_id, id, document_type, document_number, identity_document,
    state_registration, municipal_registration
FROM customers
WHERE NOT is_default_consumer AND (document_type IS NOT NULL OR document_number IS NOT NULL
    OR identity_document IS NOT NULL OR state_registration IS NOT NULL OR municipal_registration IS NOT NULL);

ALTER TABLE customers DROP CONSTRAINT customers_default_consumer_identity;
ALTER TABLE customers DROP COLUMN document_type, DROP COLUMN document_number,
    DROP COLUMN identity_document, DROP COLUMN state_registration, DROP COLUMN municipal_registration;
ALTER TABLE customers ADD CONSTRAINT customers_default_consumer_identity CHECK (
    NOT is_default_consumer OR (name = 'Consumidor' AND status = 'ACTIVE'
        AND person_type IS NOT DISTINCT FROM 'INDIVIDUAL')
);
ALTER TABLE customers FORCE ROW LEVEL SECURITY;

ALTER TABLE customer_documents ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_documents FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_documents_scope ON customer_documents TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_documents TO "hourtech-app";

ALTER TABLE customer_financials RENAME TO customer_financial_settings;
ALTER POLICY customer_financials_scope ON customer_financial_settings RENAME TO customer_financial_settings_scope;

-- Keep the public customer response unchanged and enforce the underlying RLS policies.
CREATE VIEW customer_details WITH (security_invoker = true) AS
SELECT c.*, d.document_type, d.document_number, d.identity_document,
    d.state_registration, d.municipal_registration
FROM customers c LEFT JOIN customer_documents d
    ON d.customer_id = c.id AND d.tenant = c.tenant AND d.tenant_owner = c.tenant_owner
    AND d.workspace_id = c.workspace_id;
GRANT SELECT ON customer_details TO "hourtech-app";
