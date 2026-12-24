-- Counter sales: where the money of each payment method lands. No row means the default account is used;
-- a row without an account keeps the amount as a receivable, as with cards settled later by the acquirer.
CREATE TABLE sale_payment_accounts (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    method varchar(32) NOT NULL CHECK (method IN ('CASH', 'PIX', 'DEBIT_CARD', 'CREDIT_CARD', 'OTHER')),
    financial_account_id uuid,
    UNIQUE (tenant, workspace_id, method),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces (id, tenant, tenant_owner) ON DELETE CASCADE,
    FOREIGN KEY (financial_account_id, tenant, tenant_owner, workspace_id)
        REFERENCES financial_accounts (id, tenant, tenant_owner, workspace_id)
);
ALTER TABLE sale_payment_accounts ENABLE ROW LEVEL SECURITY;
ALTER TABLE sale_payment_accounts FORCE ROW LEVEL SECURITY;
CREATE POLICY sale_payment_accounts_scope ON sale_payment_accounts TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE ON sale_payment_accounts TO "hourtech-app";

-- Payments made by the confirmation of a sale are undone by its cancellation.
ALTER TABLE payments ADD COLUMN origin varchar(16) NOT NULL DEFAULT 'MANUAL' CHECK (origin IN ('MANUAL', 'SALE'));

-- Personal events and tasks of each member, in one company.
CREATE TABLE agenda_items (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    user_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    kind varchar(16) NOT NULL CHECK (kind IN ('EVENT', 'TASK')),
    title varchar(160) NOT NULL CHECK (btrim(title) <> ''),
    item_date date,
    status varchar(16) NOT NULL,
    all_day boolean NOT NULL DEFAULT false,
    start_time varchar(5) CHECK (start_time ~ '^([01][0-9]|2[0-3]):[0-5][0-9]$'),
    end_time varchar(5) CHECK (end_time ~ '^([01][0-9]|2[0-3]):[0-5][0-9]$'),
    location varchar(200) NOT NULL DEFAULT '',
    CHECK (CASE kind
        WHEN 'EVENT' THEN status IN ('CONFIRMED', 'BUSY', 'DECLINED') AND item_date IS NOT NULL
            AND start_time IS NOT NULL AND end_time IS NOT NULL AND (all_day OR end_time > start_time)
        ELSE status IN ('TODO', 'IN_PROGRESS', 'DONE') END),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces (id, tenant, tenant_owner) ON DELETE CASCADE,
    FOREIGN KEY (tenant, user_id, workspace_id) REFERENCES workspace_members (tenant, user_id, workspace_id) ON DELETE CASCADE
);
CREATE INDEX agenda_items_member_idx ON agenda_items (tenant, workspace_id, user_id, item_date);
ALTER TABLE agenda_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE agenda_items FORCE ROW LEVEL SECURITY;
CREATE POLICY agenda_items_scope ON agenda_items TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
    AND user_id = nullif(current_setting('app.auth_user_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON agenda_items TO "hourtech-app";

-- Evidence of which version of the terms each person accepted. The runtime role cannot change or delete it.
CREATE TABLE terms_acceptances (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    user_id uuid NOT NULL,
    version varchar(10) NOT NULL CHECK (version ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$'),
    accepted_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant, user_id, version),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts (id, tenant_owner),
    FOREIGN KEY (tenant, user_id) REFERENCES accounts_users (tenant, user_id)
);
ALTER TABLE terms_acceptances ENABLE ROW LEVEL SECURITY;
ALTER TABLE terms_acceptances FORCE ROW LEVEL SECURITY;
CREATE POLICY terms_acceptances_scope ON terms_acceptances TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
);
GRANT SELECT, INSERT ON terms_acceptances TO "hourtech-app";

-- Last trial notice sent to the account: ENDING two days before the end, ENDED after it.
ALTER TABLE subscriptions ADD COLUMN trial_notice varchar(8) CHECK (trial_notice IN ('ENDING', 'ENDED'));
CREATE INDEX subscriptions_trial_idx ON subscriptions (trial_ends_at) WHERE status = 'TRIALING';

CREATE FUNCTION almach_trial_notices() RETURNS TABLE(tenant uuid, tenant_owner uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT s.tenant, s.tenant_owner FROM public.subscriptions s
    JOIN public.accounts a ON a.id = s.tenant AND a.status = 'ACTIVE'
    WHERE s.status = 'TRIALING' AND (
        (s.trial_notice IS NULL AND s.trial_ends_at <= now() + interval '2 days')
        OR (s.trial_notice = 'ENDING' AND s.trial_ends_at <= now()))
    ORDER BY s.trial_ends_at LIMIT 100
$$;
REVOKE ALL ON FUNCTION almach_trial_notices() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION almach_trial_notices() TO "hourtech-app";
