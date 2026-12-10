CREATE INDEX users_active_login_email_idx
    ON public.users (tenant_owner, normalized_email)
    WHERE status = 'ACTIVE';

CREATE FUNCTION public.almach_login_workspace(login_email text, owner_id uuid)
RETURNS varchar
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT CASE WHEN count(*) = 1 THEN min(candidate.slug) END
    FROM (
        SELECT workspace.slug
        FROM public.users u
        JOIN public.accounts_users m
          ON m.tenant = u.tenant AND m.user_id = u.id AND m.status = 'ACTIVE'
        JOIN public.accounts a
          ON a.id = u.tenant AND a.tenant_owner = u.tenant_owner
        CROSS JOIN LATERAL public.almach_workspace(a.slug, owner_id) workspace
        WHERE u.tenant_owner = owner_id AND u.normalized_email = login_email
          AND u.status = 'ACTIVE' AND workspace.id = a.id
        LIMIT 2
    ) candidate
$$;

REVOKE ALL ON FUNCTION public.almach_login_workspace(text, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.almach_login_workspace(text, uuid) TO "hourtech-app";
