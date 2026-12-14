CREATE TABLE customer_payment_terms (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    name varchar(120) NOT NULL,
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    UNIQUE (tenant, workspace_id, name),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces (id, tenant, tenant_owner)
);

ALTER TABLE customer_financials ADD COLUMN payment_term_id uuid;
INSERT INTO customer_payment_terms (tenant, tenant_owner, workspace_id, name)
SELECT DISTINCT tenant, tenant_owner, workspace_id, payment_term
FROM customer_financials WHERE payment_term IS NOT NULL;

UPDATE customer_financials f SET payment_term_id = t.id
FROM customer_payment_terms t
WHERE f.tenant = t.tenant AND f.tenant_owner = t.tenant_owner
  AND f.workspace_id = t.workspace_id AND f.payment_term = t.name;

ALTER TABLE customer_financials
    DROP COLUMN payment_term,
    ADD FOREIGN KEY (payment_term_id, tenant, tenant_owner, workspace_id)
    REFERENCES customer_payment_terms (id, tenant, tenant_owner, workspace_id);

ALTER TABLE customer_payment_terms ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_payment_terms FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_payment_terms_scope ON customer_payment_terms TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE ON customer_payment_terms TO "hourtech-app";
