ALTER TABLE catalog_stock_entries
    ADD COLUMN invoice_key varchar(44),
    ADD COLUMN invoice_line integer,
    ADD CONSTRAINT catalog_stock_invoice_reference CHECK (
        (invoice_key IS NULL AND invoice_line IS NULL) OR
        (invoice_key IS NOT NULL AND invoice_key ~ '^[0-9]{44}$'
            AND invoice_line IS NOT NULL AND invoice_line > 0)
    );

CREATE UNIQUE INDEX catalog_stock_invoice_line_unique
    ON catalog_stock_entries (tenant, workspace_id, invoice_key, invoice_line)
    WHERE invoice_key IS NOT NULL;
