-- Commercial catalog. It is global reference data: the runtime role can only read it.
CREATE TABLE plans (
    code varchar(32) PRIMARY KEY CHECK (code ~ '^[A-Z][A-Z_]*$'),
    name varchar(80) NOT NULL,
    monthly_price numeric(12,2) NOT NULL CHECK (monthly_price > 0),
    max_workspaces integer NOT NULL CHECK (max_workspaces > 0),
    max_seats integer NOT NULL CHECK (max_seats > 0),
    position integer NOT NULL UNIQUE,
    status varchar(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INACTIVE'))
);
CREATE TABLE plan_features (
    plan_code varchar(32) NOT NULL REFERENCES plans(code),
    feature_key varchar(64) NOT NULL REFERENCES features(feature_key),
    PRIMARY KEY (plan_code, feature_key)
);
INSERT INTO plans (code,name,monthly_price,max_workspaces,max_seats,position) VALUES
    ('ESSENTIAL','Essencial',59.00,1,3,1),
    ('PROFESSIONAL','Profissional',149.00,3,10,2),
    ('ENTERPRISE','Empresa',349.00,10,30,3);
INSERT INTO plan_features (plan_code,feature_key) VALUES
    ('ESSENTIAL','FINANCIAL_CORE'),('ESSENTIAL','BUDGETS'),('ESSENTIAL','SALES'),
    ('PROFESSIONAL','FINANCIAL_CORE'),('PROFESSIONAL','BUDGETS'),('PROFESSIONAL','SALES'),
    ('PROFESSIONAL','ADVANCED_REPORTS'),('PROFESSIONAL','WORKFLOWS'),('PROFESSIONAL','MULTI_WORKSPACE'),
    ('ENTERPRISE','FINANCIAL_CORE'),('ENTERPRISE','BUDGETS'),('ENTERPRISE','SALES'),
    ('ENTERPRISE','ADVANCED_REPORTS'),('ENTERPRISE','WORKFLOWS'),('ENTERPRISE','MULTI_WORKSPACE');
GRANT SELECT ON plans, plan_features TO "hourtech-app";

-- One subscription per account. EXEMPT accounts are not billed and are only subject to account_features.
CREATE TABLE subscriptions (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1) = '7'),
    tenant uuid NOT NULL UNIQUE,
    tenant_owner uuid NOT NULL REFERENCES whitelabels(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    plan_code varchar(32) REFERENCES plans(code),
    status varchar(16) NOT NULL CHECK (status IN ('EXEMPT','TRIALING','ACTIVE','PAST_DUE','CANCELED')),
    trial_ends_at timestamptz,
    current_period_end timestamptz,
    cancel_at_period_end boolean NOT NULL DEFAULT false,
    stripe_customer_id varchar(255) UNIQUE,
    stripe_subscription_id varchar(255) UNIQUE,
    checkout_session_id varchar(255),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts(id, tenant_owner),
    CHECK (status = 'EXEMPT' OR plan_code IS NOT NULL),
    CHECK (status <> 'TRIALING' OR trial_ends_at IS NOT NULL)
);
-- Accounts created before billing existed keep the access they already have.
INSERT INTO subscriptions (tenant,tenant_owner,status) SELECT id,tenant_owner,'EXEMPT' FROM accounts;

ALTER TABLE subscriptions ENABLE ROW LEVEL SECURITY;
ALTER TABLE subscriptions FORCE ROW LEVEL SECURITY;
CREATE POLICY runtime_scope ON subscriptions TO "hourtech-app"
    USING (tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
        AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid)
    WITH CHECK (tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
        AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid);
CREATE POLICY platform_subscriptions_read ON subscriptions FOR SELECT TO "hourtech-app" USING (almach_platform_enabled());
GRANT SELECT, INSERT, UPDATE ON subscriptions TO "hourtech-app";
DO $$
BEGIN
    EXECUTE format('CREATE POLICY scoped_catalog_reader ON subscriptions FOR SELECT TO %I USING (true)', current_user);
END $$;

-- Automations write on their own, so they stop with the plan or the payment as well.
CREATE OR REPLACE FUNCTION almach_workflow_targets(after_id uuid)
RETURNS TABLE(id uuid, tenant uuid, tenant_owner uuid, workspace_id uuid, timezone varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path=pg_catalog,public AS $$
    SELECT w.id,w.tenant,w.tenant_owner,w.workspace_id,c.timezone
    FROM public.workflows w
    JOIN public.accounts a ON a.id=w.tenant AND a.tenant_owner=w.tenant_owner AND a.status='ACTIVE'
    JOIN public.whitelabels wl ON wl.id=w.tenant_owner AND wl.status='ACTIVE'
    JOIN public.workspaces c ON c.id=w.workspace_id AND c.tenant=w.tenant AND c.status='ACTIVE'
    JOIN public.features f ON f.feature_key='WORKFLOWS' AND f.status='ACTIVE'
    JOIN public.subscriptions s ON s.tenant=w.tenant
    LEFT JOIN public.account_features e ON e.account_id=w.tenant AND e.feature_id=f.id
    WHERE w.status='PUBLISHED' AND w.published_version IS NOT NULL
      AND (e.id IS NULL AND f.default_enabled OR e.enabled AND (e.expires_at IS NULL OR e.expires_at>now()))
      AND (s.status='EXEMPT' OR (s.status='ACTIVE' OR s.status='TRIALING' AND s.trial_ends_at>now())
        AND EXISTS (SELECT 1 FROM public.plan_features p WHERE p.plan_code=s.plan_code AND p.feature_key='WORKFLOWS'))
      AND (after_id IS NULL OR w.id>after_id)
    ORDER BY w.id LIMIT 32
$$;
