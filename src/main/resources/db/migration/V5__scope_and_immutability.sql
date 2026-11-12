DO $$
DECLARE relation text;
DECLARE rule text;
DECLARE company_tables text[] := ARRAY[
    'financial_accounts','financial_categories','financial_transactions','financial_movements','transfers',
    'payables','receivables','payments','customers','catalog_items','sales','sale_items','sale_installments',
    'budgets','budget_lines','budget_approvals','workflows','workflow_versions','workflow_runs','workflow_source_events'
];
DECLARE scoped_tables text[] := company_tables || ARRAY[
    'accounts','users','companies','accounts_users','users_companies','account_features',
    'invitations','refresh_sessions','password_reset_tokens','email_verification_tokens','audit_logs',
    'idempotency_keys','outbox_events','notification_events','whitelabels','features'
];
BEGIN
  FOREACH relation IN ARRAY scoped_tables LOOP
    IF to_regclass('public.' || relation) IS NULL THEN CONTINUE; END IF;
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', relation);
    EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY', relation);
    rule := 'tenant = nullif(current_setting(''app.tenant_id'', true), '''')::uuid'
         || ' AND tenant_owner = nullif(current_setting(''app.tenant_owner_id'', true), '''')::uuid';
    IF relation = ANY(company_tables) THEN
      rule := rule || ' AND company_id = nullif(current_setting(''app.company_id'', true), '''')::uuid';
    END IF;
    IF relation NOT IN ('whitelabels','features') THEN
      EXECUTE format('CREATE POLICY runtime_scope ON public.%I TO finance_app USING (%s) WITH CHECK (%s)', relation, rule, rule);
      EXECUTE format('GRANT SELECT, INSERT, UPDATE ON public.%I TO finance_app', relation);
    END IF;
    IF relation IN ('whitelabels','features','accounts','outbox_events','idempotency_keys','workflows','account_features','companies') THEN
      EXECUTE format('CREATE POLICY scoped_catalog_reader ON public.%I FOR SELECT TO %I USING (true)', relation, current_user);
    END IF;
  END LOOP;
END $$;

REVOKE UPDATE ON financial_movements, audit_logs, budget_approvals FROM finance_app;
GRANT DELETE ON sale_items, budget_lines TO finance_app;

CREATE FUNCTION macc_brand(host text, use_default boolean)
RETURNS TABLE(id uuid, name varchar, slug varchar, logo_url text, primary_color varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT w.id,w.name,w.slug,w.logo_url,w.primary_color
    FROM public.whitelabels w
    WHERE w.status='ACTIVE' AND w.verified_domain
      AND (w.primary_domain=host OR (use_default AND w.slug='macc'))
    ORDER BY (w.primary_domain=host) DESC LIMIT 1
$$;

CREATE FUNCTION macc_workspace(workspace_slug text, owner_id uuid)
RETURNS TABLE(id uuid, tenant_owner uuid, slug varchar, name varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT a.id,a.tenant_owner,a.slug,a.name
    FROM public.accounts a
    WHERE a.slug=workspace_slug AND a.tenant_owner=owner_id AND a.status='ACTIVE' AND a.plan_code<>'PLATFORM'
$$;

CREATE FUNCTION macc_feature_catalog()
RETURNS TABLE(id uuid, feature_key varchar, default_enabled boolean)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT f.id,f.feature_key,f.default_enabled FROM public.features f WHERE f.status='ACTIVE'
$$;

CREATE FUNCTION macc_outbox_scopes()
RETURNS TABLE(tenant uuid, tenant_owner uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT pending.tenant,pending.tenant_owner FROM public.outbox_events pending
    WHERE pending.available_at<=now() AND pending.published_at IS NULL AND pending.event_type='EMAIL'
    GROUP BY pending.tenant,pending.tenant_owner ORDER BY min(pending.available_at) LIMIT 32
$$;

REVOKE ALL ON FUNCTION macc_brand(text,boolean), macc_workspace(text,uuid), macc_feature_catalog(), macc_outbox_scopes() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION macc_brand(text,boolean), macc_workspace(text,uuid), macc_feature_catalog(), macc_outbox_scopes() TO finance_app;

CREATE FUNCTION macc_slug_taken(candidate text)
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT EXISTS (SELECT 1 FROM public.accounts a WHERE a.slug=candidate)
$$;

CREATE FUNCTION macc_registration(owner_id uuid, registration_key text)
RETURNS TABLE(id uuid, slug varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT a.id,a.slug FROM public.idempotency_keys k JOIN public.accounts a ON a.id=k.tenant
    WHERE k.tenant_owner=owner_id AND k.endpoint='REGISTER' AND k.key=registration_key
      AND a.status='ACTIVE'
$$;

REVOKE ALL ON FUNCTION macc_slug_taken(text), macc_registration(uuid,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION macc_slug_taken(text), macc_registration(uuid,text) TO finance_app;
