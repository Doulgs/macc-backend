-- Point-of-sale closing: order-level adjustments, per-item surcharge and the tenders received at the counter.
-- sales.total = sum(sale_items.line_total) - order_discount + order_surcharge + freight_amount + other_charges.
ALTER TABLE sale_items
    ADD COLUMN surcharge_amount numeric(19,4) NOT NULL DEFAULT 0 CHECK (surcharge_amount >= 0);

ALTER TABLE sales
    ADD COLUMN surcharge_total numeric(19,4) NOT NULL DEFAULT 0 CHECK (surcharge_total >= 0),
    ADD COLUMN order_discount numeric(19,4) NOT NULL DEFAULT 0 CHECK (order_discount >= 0),
    ADD COLUMN order_surcharge numeric(19,4) NOT NULL DEFAULT 0 CHECK (order_surcharge >= 0),
    ADD COLUMN freight_amount numeric(19,4) NOT NULL DEFAULT 0 CHECK (freight_amount >= 0),
    ADD COLUMN other_charges numeric(19,4) NOT NULL DEFAULT 0 CHECK (other_charges >= 0),
    ADD COLUMN paid_total numeric(19,4) NOT NULL DEFAULT 0 CHECK (paid_total >= 0),
    ADD COLUMN change_amount numeric(19,4) NOT NULL DEFAULT 0 CHECK (change_amount >= 0);

CREATE TABLE sale_payments (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    workspace_id uuid NOT NULL,
    sale_id uuid NOT NULL,
    sequence integer NOT NULL CHECK (sequence BETWEEN 1 AND 20),
    method varchar(32) NOT NULL CHECK (method IN (
        'CREDIT_CARD', 'DEBIT_CARD', 'CASH', 'STORE_CREDIT', 'PIX', 'COUPON', 'COURTESY', 'OTHER'
    )),
    amount numeric(19,4) NOT NULL CHECK (amount > 0),
    UNIQUE (sale_id, sequence),
    FOREIGN KEY (sale_id, tenant, tenant_owner, workspace_id)
        REFERENCES sales (id, tenant, tenant_owner, workspace_id)
);

CREATE INDEX sale_payments_sale_idx ON sale_payments (tenant, workspace_id, sale_id);

ALTER TABLE sale_payments ENABLE ROW LEVEL SECURITY;
ALTER TABLE sale_payments FORCE ROW LEVEL SECURITY;
CREATE POLICY sale_payments_scope ON sale_payments TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
-- Draft edits replace the tenders, so the app may delete them.
GRANT SELECT, INSERT, DELETE ON sale_payments TO "hourtech-app";
