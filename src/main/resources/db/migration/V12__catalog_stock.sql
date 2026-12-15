CREATE TABLE catalog_stock_entries (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    catalog_item_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    initial_quantity numeric(18,4) NOT NULL CHECK (initial_quantity > 0),
    remaining_quantity numeric(18,4) NOT NULL CHECK (remaining_quantity BETWEEN 0 AND initial_quantity),
    unit_cost numeric(19,4) NOT NULL CHECK (unit_cost >= 0),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (catalog_item_id, tenant, tenant_owner, workspace_id)
        REFERENCES catalog_items (id, tenant, tenant_owner, workspace_id)
);

CREATE INDEX catalog_stock_entries_item_idx
    ON catalog_stock_entries (tenant, workspace_id, catalog_item_id, created_at DESC, id DESC);

CREATE TABLE sale_stock_allocations (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    sale_item_id uuid NOT NULL,
    stock_entry_id uuid NOT NULL,
    quantity numeric(18,4) NOT NULL CHECK (quantity > 0),
    reversed_at timestamptz,
    UNIQUE (sale_item_id, stock_entry_id),
    FOREIGN KEY (sale_item_id, tenant, tenant_owner, workspace_id)
        REFERENCES sale_items (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (stock_entry_id, tenant, tenant_owner, workspace_id)
        REFERENCES catalog_stock_entries (id, tenant, tenant_owner, workspace_id)
);

DO $$
DECLARE table_name text;
BEGIN
    FOREACH table_name IN ARRAY ARRAY['catalog_stock_entries', 'sale_stock_allocations'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', table_name);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', table_name);
        EXECUTE format('CREATE POLICY stock_scope ON %I TO "hourtech-app" USING (
            tenant = nullif(current_setting(''app.tenant_id'', true), '''')::uuid
            AND tenant_owner = nullif(current_setting(''app.tenant_owner_id'', true), '''')::uuid
            AND workspace_id = nullif(current_setting(''app.workspace_id'', true), '''')::uuid
        )', table_name);
        EXECUTE format('GRANT SELECT, INSERT, UPDATE ON %I TO "hourtech-app"', table_name);
    END LOOP;
END
$$;
