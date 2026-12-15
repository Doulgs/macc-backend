ALTER TABLE catalog_stock_entries ADD COLUMN entry_date date;

-- The migration owner needs access to backfill all workspaces in this transaction.
ALTER TABLE catalog_stock_entries NO FORCE ROW LEVEL SECURITY;
ALTER TABLE workspaces NO FORCE ROW LEVEL SECURITY;

UPDATE catalog_stock_entries e
SET entry_date = (e.created_at AT TIME ZONE w.timezone)::date
FROM workspaces w
WHERE w.id = e.workspace_id AND w.tenant = e.tenant;

ALTER TABLE catalog_stock_entries ALTER COLUMN entry_date SET NOT NULL;
ALTER TABLE workspaces FORCE ROW LEVEL SECURITY;
ALTER TABLE catalog_stock_entries FORCE ROW LEVEL SECURITY;

DROP INDEX catalog_stock_entries_item_idx;
CREATE INDEX catalog_stock_entries_item_idx
    ON catalog_stock_entries (tenant, workspace_id, catalog_item_id, entry_date DESC, created_at DESC, id DESC);
