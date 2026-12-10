CREATE TABLE public.login_identities (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_owner uuid NOT NULL REFERENCES public.whitelabels(id),
    normalized_email varchar(254) NOT NULL,
    password_hash varchar(128) NOT NULL,
    credential_version integer NOT NULL DEFAULT 0,
    UNIQUE (tenant_owner, normalized_email),
    UNIQUE (id, tenant_owner),
    UNIQUE (id, tenant_owner, normalized_email)
);

ALTER TABLE public.users ADD COLUMN login_identity_id uuid,
    ADD FOREIGN KEY (login_identity_id, tenant_owner, normalized_email)
        REFERENCES public.login_identities(id, tenant_owner, normalized_email);

ALTER TABLE public.refresh_sessions ADD COLUMN credential_version integer NOT NULL DEFAULT 0;
ALTER TABLE public.password_reset_tokens ADD COLUMN credential_version integer NOT NULL DEFAULT 0;

-- Only seed identities from unambiguous legacy credentials. Platform operators stay separate.
WITH candidates AS (
    SELECT u.*, count(*) OVER (PARTITION BY u.tenant_owner, u.normalized_email) AS matches
    FROM public.users u
)
INSERT INTO public.login_identities (tenant_owner, normalized_email, password_hash)
SELECT tenant_owner, normalized_email, password_hash
FROM candidates
WHERE matches = 1 AND status = 'ACTIVE'
  AND tenant <> '019aa000-0000-7000-8000-000000000002';

UPDATE public.users u
SET login_identity_id = i.id
FROM public.login_identities i
WHERE i.tenant_owner = u.tenant_owner AND i.normalized_email = u.normalized_email
  AND u.tenant <> '019aa000-0000-7000-8000-000000000002';

CREATE INDEX users_login_identity_idx ON public.users (login_identity_id)
    WHERE status = 'ACTIVE' AND login_identity_id IS NOT NULL;

CREATE TABLE public.login_account_choices (
    tenant_owner uuid NOT NULL,
    login_identity_id uuid NOT NULL,
    credential_version integer NOT NULL,
    token_hash varchar(64) NOT NULL UNIQUE,
    account_ids jsonb NOT NULL,
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_owner, login_identity_id),
    FOREIGN KEY (login_identity_id, tenant_owner)
        REFERENCES public.login_identities(id, tenant_owner) ON DELETE CASCADE
);

ALTER TABLE public.login_identities ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.login_identities FORCE ROW LEVEL SECURITY;
ALTER TABLE public.login_account_choices ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.login_account_choices FORCE ROW LEVEL SECURITY;

CREATE POLICY identity_brand_scope ON public.login_identities TO "hourtech-app"
    USING (tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid);
CREATE POLICY choice_brand_scope ON public.login_account_choices TO "hourtech-app"
    USING (tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid);

GRANT SELECT, INSERT, UPDATE ON public.login_identities TO "hourtech-app";
GRANT SELECT, INSERT, UPDATE, DELETE ON public.login_account_choices TO "hourtech-app";

CREATE FUNCTION public.almach_identity_accounts(owner_id uuid, identity_id uuid)
RETURNS TABLE(id uuid, name varchar, slug varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT a.id, a.name, a.slug
    FROM public.users u
    JOIN public.accounts_users m ON m.tenant = u.tenant AND m.user_id = u.id
    JOIN public.accounts a ON a.id = u.tenant AND a.tenant_owner = u.tenant_owner
    WHERE u.tenant_owner = owner_id AND u.login_identity_id = identity_id
      AND u.status = 'ACTIVE' AND m.status = 'ACTIVE' AND a.status = 'ACTIVE'
      AND a.plan_code <> 'PLATFORM'
    ORDER BY a.name, a.id
$$;

REVOKE ALL ON FUNCTION public.almach_identity_accounts(uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.almach_identity_accounts(uuid, uuid) TO "hourtech-app";
