GRANT DELETE ON catalog_stock_entries TO "hourtech-app";

CREATE INDEX sale_stock_allocations_stock_entry_idx
    ON sale_stock_allocations (stock_entry_id);
