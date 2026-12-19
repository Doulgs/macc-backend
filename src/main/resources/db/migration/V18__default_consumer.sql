ALTER TABLE customers
    ADD COLUMN is_default_consumer boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT customers_default_consumer_identity CHECK (
        NOT is_default_consumer OR (
            name = 'Consumidor' AND status = 'ACTIVE' AND person_type IS NOT DISTINCT FROM 'INDIVIDUAL'
            AND document_type IS NULL AND document_number IS NULL
            AND state_registration IS NULL AND identity_document IS NULL
        )
    );

CREATE UNIQUE INDEX customers_default_consumer_workspace_idx
    ON customers (tenant, workspace_id) WHERE is_default_consumer;

-- Seed existing workspaces with an anonymous final consumer, without a fictitious fiscal document.
ALTER TABLE customers NO FORCE ROW LEVEL SECURITY;
ALTER TABLE workspaces NO FORCE ROW LEVEL SECURITY;

INSERT INTO customers (tenant, tenant_owner, workspace_id, name, person_type, is_default_consumer)
SELECT tenant, tenant_owner, id, 'Consumidor', 'INDIVIDUAL', true
FROM workspaces
WHERE status = 'ACTIVE'
ON CONFLICT (tenant, workspace_id) WHERE is_default_consumer DO NOTHING;

ALTER TABLE workspaces FORCE ROW LEVEL SECURITY;
ALTER TABLE customers FORCE ROW LEVEL SECURITY;

-- Workspace deletion may remove an unused system customer. Existing scope policy still applies.
GRANT DELETE ON customers TO "hourtech-app";
CREATE POLICY default_consumer_delete ON customers AS RESTRICTIVE FOR DELETE TO "hourtech-app"
    USING (is_default_consumer);
