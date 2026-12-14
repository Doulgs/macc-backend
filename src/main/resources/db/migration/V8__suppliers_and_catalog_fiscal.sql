-- Suppliers of the workspace and the purchase/fiscal data of catalog items,
-- used by the catalog import (spreadsheet, CSV or NF-e XML).
CREATE TABLE suppliers (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    name varchar(160) NOT NULL,
    trade_name varchar(160),
    document_type varchar(8) CHECK (document_type IN ('CPF', 'CNPJ')),
    document_number varchar(32),
    state_registration varchar(32),
    email varchar(254),
    phone varchar(40),
    zip_code varchar(16),
    street varchar(160),
    number varchar(20),
    complement varchar(80),
    neighborhood varchar(80),
    city varchar(80),
    state varchar(2),
    notes varchar(2000),
    status varchar(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces (id, tenant, tenant_owner)
);
CREATE UNIQUE INDEX suppliers_document_idx ON suppliers (tenant, workspace_id, document_number)
    WHERE document_number IS NOT NULL;
CREATE INDEX suppliers_name_idx ON suppliers (tenant, workspace_id, name);
ALTER TABLE suppliers ENABLE ROW LEVEL SECURITY;
ALTER TABLE suppliers FORCE ROW LEVEL SECURITY;
CREATE POLICY suppliers_scope ON suppliers TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON suppliers TO "hourtech-app";

-- Rates are percentages (0 to 100). Fiscal codes follow the NF-e layout:
-- NCM 8 digits, CEST 7 digits, CFOP 4 digits, origin 0-8.
ALTER TABLE catalog_items
    ADD COLUMN cost_price numeric(19,4) CHECK (cost_price >= 0),
    ADD COLUMN margin_percent numeric(9,4) CHECK (margin_percent >= -100 AND margin_percent <= 10000),
    ADD COLUMN barcode varchar(14) CHECK (barcode ~ '^[0-9]{8,14}$'),
    ADD COLUMN ncm varchar(8) CHECK (ncm ~ '^[0-9]{8}$'),
    ADD COLUMN cest varchar(7) CHECK (cest ~ '^[0-9]{7}$'),
    ADD COLUMN cfop varchar(4) CHECK (cfop ~ '^[1-7][0-9]{3}$'),
    ADD COLUMN origin smallint CHECK (origin BETWEEN 0 AND 8),
    ADD COLUMN icms_rate numeric(7,4) CHECK (icms_rate BETWEEN 0 AND 100),
    ADD COLUMN ipi_rate numeric(7,4) CHECK (ipi_rate BETWEEN 0 AND 100),
    ADD COLUMN pis_rate numeric(7,4) CHECK (pis_rate BETWEEN 0 AND 100),
    ADD COLUMN cofins_rate numeric(7,4) CHECK (cofins_rate BETWEEN 0 AND 100),
    ADD COLUMN iss_rate numeric(7,4) CHECK (iss_rate BETWEEN 0 AND 100),
    ADD COLUMN supplier_id uuid,
    ADD COLUMN supplier_code varchar(60),
    ADD FOREIGN KEY (supplier_id, tenant, tenant_owner, workspace_id)
        REFERENCES suppliers (id, tenant, tenant_owner, workspace_id);
CREATE INDEX catalog_items_supplier_idx ON catalog_items (tenant, workspace_id, supplier_id, supplier_code)
    WHERE supplier_id IS NOT NULL;
CREATE INDEX catalog_items_barcode_idx ON catalog_items (tenant, workspace_id, barcode) WHERE barcode IS NOT NULL;
