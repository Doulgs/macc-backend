DO $$
BEGIN
    EXECUTE format('CREATE POLICY registration_insert ON public.accounts FOR INSERT TO %I WITH CHECK (
        tenant = nullif(current_setting(''app.tenant_id'', true), '''')::uuid
        AND tenant_owner = nullif(current_setting(''app.tenant_owner_id'', true), '''')::uuid
        AND plan_code = ''STANDARD'' AND role = ''ADMIN'')', current_user);
END $$;

REVOKE INSERT ON public.accounts FROM finance_app;

CREATE FUNCTION public.macc_provision_account(workspace_id uuid, brand_id uuid, workspace_name text, workspace_slug text)
RETURNS void LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    INSERT INTO public.accounts (id,tenant,tenant_owner,name,slug,role)
    SELECT workspace_id,workspace_id,w.id,workspace_name,workspace_slug,'ADMIN'
    FROM public.whitelabels w
    WHERE w.id=brand_id AND w.status='ACTIVE' AND (w.verified_domain OR EXISTS (
      SELECT 1 FROM public.whitelabel_domains d WHERE d.tenant_owner=w.id AND d.verified_at IS NOT NULL
    ))
$$;

REVOKE ALL ON FUNCTION public.macc_provision_account(uuid,uuid,text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.macc_provision_account(uuid,uuid,text,text) TO finance_app;
