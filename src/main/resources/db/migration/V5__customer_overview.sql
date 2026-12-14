ALTER TABLE customers
    ADD COLUMN contact_cadence_days smallint NOT NULL DEFAULT 7 CHECK (contact_cadence_days BETWEEN 1 AND 365),
    ADD COLUMN relationship_points smallint CHECK (relationship_points BETWEEN 0 AND 15),
    ADD COLUMN risk_points smallint CHECK (risk_points BETWEEN 0 AND 20);

ALTER TABLE customer_financials
    ADD COLUMN minimum_mrr numeric(19,4) CHECK (minimum_mrr >= 0);

CREATE TABLE customer_mrr_entries (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    customer_id uuid NOT NULL,
    period_start date NOT NULL CHECK (extract(day from period_start) = 1),
    amount numeric(19,4) NOT NULL CHECK (amount >= 0),
    billed_amount numeric(19,4) CHECK (billed_amount >= 0),
    UNIQUE (customer_id, period_start),
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
CREATE INDEX customer_mrr_entries_customer_idx ON customer_mrr_entries (tenant, workspace_id, customer_id);
ALTER TABLE customer_mrr_entries ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_mrr_entries FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_mrr_entries_scope ON customer_mrr_entries TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_mrr_entries TO "hourtech-app";

CREATE TABLE customer_objectives (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    customer_id uuid NOT NULL,
    name varchar(160) NOT NULL,
    due_date date NOT NULL,
    completed boolean NOT NULL DEFAULT false,
    UNIQUE (id, tenant, tenant_owner, workspace_id, customer_id),
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
CREATE INDEX customer_objectives_customer_idx ON customer_objectives (tenant, workspace_id, customer_id);
ALTER TABLE customer_objectives ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_objectives FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_objectives_scope ON customer_objectives TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_objectives TO "hourtech-app";

CREATE TABLE customer_milestones (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    customer_id uuid NOT NULL,
    name varchar(160) NOT NULL,
    due_date date NOT NULL,
    completed boolean NOT NULL DEFAULT false,
    objective_id uuid,
    FOREIGN KEY (objective_id, tenant, tenant_owner, workspace_id, customer_id)
        REFERENCES customer_objectives (id, tenant, tenant_owner, workspace_id, customer_id),
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
CREATE INDEX customer_milestones_customer_idx ON customer_milestones (tenant, workspace_id, customer_id);
ALTER TABLE customer_milestones ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_milestones FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_milestones_scope ON customer_milestones TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_milestones TO "hourtech-app";

CREATE TABLE customer_opportunities (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    customer_id uuid NOT NULL,
    name varchar(160) NOT NULL,
    amount numeric(19,4) CHECK (amount >= 0),
    status varchar(32) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'WON', 'LOST')),
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id)
        REFERENCES customers (id, tenant, tenant_owner, workspace_id) ON DELETE CASCADE
);
CREATE INDEX customer_opportunities_customer_idx ON customer_opportunities (tenant, workspace_id, customer_id);
ALTER TABLE customer_opportunities ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_opportunities FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_opportunities_scope ON customer_opportunities TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON customer_opportunities TO "hourtech-app";

