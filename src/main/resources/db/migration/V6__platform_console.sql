CREATE TABLE whitelabel_domains (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL REFERENCES accounts(id),
    tenant_owner uuid NOT NULL REFERENCES whitelabels(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    hostname varchar(253) NOT NULL UNIQUE,
    challenge varchar(64),
    verified_at timestamptz
);
INSERT INTO whitelabel_domains(tenant,tenant_owner,hostname,verified_at)
SELECT tenant,id,primary_domain,now() FROM whitelabels WHERE verified_domain;
ALTER TABLE whitelabel_domains ENABLE ROW LEVEL SECURITY;
ALTER TABLE whitelabel_domains FORCE ROW LEVEL SECURITY;
GRANT SELECT,INSERT,UPDATE ON whitelabel_domains TO finance_app;
DO $$ BEGIN
    EXECUTE format('CREATE POLICY verified_domain_lookup ON whitelabel_domains FOR SELECT TO %I USING (verified_at IS NOT NULL)',current_user);
END $$;

CREATE FUNCTION macc_platform_enabled() RETURNS boolean
LANGUAGE sql STABLE SET search_path=pg_catalog,public AS $$
    SELECT coalesce(current_setting('app.platform_access',true)='true'
       AND current_setting('app.tenant_id',true)='019aa000-0000-7000-8000-000000000002'
       AND current_setting('app.tenant_owner_id',true)='019aa000-0000-7000-8000-000000000001',false)
$$;

CREATE POLICY platform_brands ON whitelabels TO finance_app USING (macc_platform_enabled())
WITH CHECK (macc_platform_enabled() AND tenant='019aa000-0000-7000-8000-000000000002');
GRANT SELECT,INSERT,UPDATE ON whitelabels TO finance_app;
CREATE POLICY platform_domains ON whitelabel_domains TO finance_app USING (macc_platform_enabled())
WITH CHECK (macc_platform_enabled() AND tenant='019aa000-0000-7000-8000-000000000002');
CREATE POLICY platform_accounts_read ON accounts FOR SELECT TO finance_app USING (macc_platform_enabled());
CREATE POLICY platform_accounts_change ON accounts FOR UPDATE TO finance_app
    USING (macc_platform_enabled() AND plan_code<>'PLATFORM') WITH CHECK (macc_platform_enabled() AND plan_code<>'PLATFORM');
CREATE POLICY platform_entitlements ON account_features TO finance_app
    USING (macc_platform_enabled()) WITH CHECK (macc_platform_enabled());

CREATE OR REPLACE FUNCTION macc_brand(host text, use_default boolean)
RETURNS TABLE(id uuid, name varchar, slug varchar, logo_url text, primary_color varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path=pg_catalog,public AS $$
    SELECT w.id,w.name,w.slug,w.logo_url,w.primary_color
    FROM public.whitelabels w
    LEFT JOIN public.whitelabel_domains d ON d.tenant_owner=w.id AND d.hostname=host AND d.verified_at IS NOT NULL
    WHERE w.status='ACTIVE' AND (d.id IS NOT NULL OR (use_default AND w.slug='macc'))
    ORDER BY (d.id IS NOT NULL) DESC LIMIT 1
$$;

CREATE OR REPLACE FUNCTION macc_workspace(workspace_slug text, owner_id uuid)
RETURNS TABLE(id uuid, tenant_owner uuid, slug varchar, name varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path=pg_catalog,public AS $$
    SELECT a.id,a.tenant_owner,a.slug,a.name FROM public.accounts a
    WHERE a.slug=workspace_slug AND a.tenant_owner=owner_id AND a.status='ACTIVE'
      AND (a.plan_code<>'PLATFORM' OR (a.id='019aa000-0000-7000-8000-000000000002'
         AND owner_id='019aa000-0000-7000-8000-000000000001'))
$$;

CREATE TABLE platform_mfa_state (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL UNIQUE,
    last_tick bigint NOT NULL DEFAULT -1,
    attempts integer NOT NULL DEFAULT 0,
    window_start timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (user_id,tenant,tenant_owner) REFERENCES users(id,tenant,tenant_owner),
    CHECK(tenant='019aa000-0000-7000-8000-000000000002')
);
CREATE TABLE platform_grants (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL,
    family_id uuid NOT NULL,
    token_hash char(64) NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL DEFAULT now()+interval '10 minutes',
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (user_id,tenant,tenant_owner) REFERENCES users(id,tenant,tenant_owner),
    CHECK(tenant='019aa000-0000-7000-8000-000000000002')
);
CREATE INDEX platform_grants_user_idx ON platform_grants(user_id,expires_at);
DO $$
DECLARE relation text;
DECLARE rule text := 'tenant=nullif(current_setting(''app.tenant_id'',true),'''')::uuid AND tenant_owner=nullif(current_setting(''app.tenant_owner_id'',true),'''')::uuid';
BEGIN
    FOREACH relation IN ARRAY ARRAY['platform_mfa_state','platform_grants'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',relation);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',relation);
        EXECUTE format('CREATE POLICY runtime_platform ON %I TO finance_app USING (%s) WITH CHECK (%s)',relation,rule,rule);
        EXECUTE format('GRANT SELECT,INSERT,UPDATE,DELETE ON %I TO finance_app',relation);
    END LOOP;
END $$;
