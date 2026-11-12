CREATE TABLE workflows (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    company_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    name varchar(120) NOT NULL,
    status varchar(16) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','PUBLISHED','PAUSED')),
    published_version integer,
    definition_json jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 0,
    UNIQUE(id,tenant,tenant_owner,company_id),
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (company_id,tenant,tenant_owner) REFERENCES companies(id,tenant,tenant_owner)
);
CREATE INDEX workflows_company_idx ON workflows(tenant,company_id,created_at DESC,id);
CREATE INDEX workflows_published_idx ON workflows(id) WHERE status='PUBLISHED';

CREATE TABLE workflow_versions (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    company_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workflow_id uuid NOT NULL,
    version_number integer NOT NULL CHECK (version_number>0),
    definition_json jsonb NOT NULL,
    published_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(id,tenant,tenant_owner,company_id),
    UNIQUE(workflow_id,version_number),
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (company_id,tenant,tenant_owner) REFERENCES companies(id,tenant,tenant_owner),
    FOREIGN KEY (workflow_id,tenant,tenant_owner,company_id) REFERENCES workflows(id,tenant,tenant_owner,company_id)
);

CREATE TABLE workflow_runs (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    company_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    workflow_version_id uuid NOT NULL,
    trigger_kind varchar(32) NOT NULL,
    event_id uuid NOT NULL,
    source_id uuid NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('PENDING','COMPLETED','SKIPPED','FAILED')),
    started_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    error_code varchar(60),
    attempts integer NOT NULL DEFAULT 0,
    UNIQUE(workflow_version_id,event_id),
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (company_id,tenant,tenant_owner) REFERENCES companies(id,tenant,tenant_owner),
    FOREIGN KEY (workflow_version_id,tenant,tenant_owner,company_id) REFERENCES workflow_versions(id,tenant,tenant_owner,company_id)
);
CREATE INDEX workflow_run_history_idx ON workflow_runs(workflow_version_id,started_at DESC,id);

CREATE TABLE workflow_source_events (
    id uuid PRIMARY KEY DEFAULT uuidv7() CHECK (substring(id::text,15,1)='7'),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    company_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    kind varchar(32) NOT NULL CHECK (kind IN ('BUDGET_SUBMITTED','EXPENSE_CONFIRMED')),
    source_id uuid NOT NULL,
    amount numeric(19,4) NOT NULL,
    FOREIGN KEY (tenant,tenant_owner) REFERENCES accounts(id,tenant_owner),
    FOREIGN KEY (tenant_owner) REFERENCES whitelabels(id),
    FOREIGN KEY (company_id,tenant,tenant_owner) REFERENCES companies(id,tenant,tenant_owner)
);
CREATE INDEX workflow_source_events_idx ON workflow_source_events(tenant,company_id,kind,created_at,id);

CREATE FUNCTION macc_workflow_expense_event() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,public AS $$
BEGIN
    IF NEW.type='EXPENSE' AND NEW.status='CONFIRMED'
       AND NEW.reversed_transaction_id IS NULL
       AND (TG_OP='INSERT' OR OLD.status IS DISTINCT FROM NEW.status) THEN
        INSERT INTO public.workflow_source_events(tenant,tenant_owner,company_id,kind,source_id,amount)
        VALUES(NEW.tenant,NEW.tenant_owner,NEW.company_id,'EXPENSE_CONFIRMED',NEW.id,NEW.amount);
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER workflow_expense_confirmed AFTER INSERT OR UPDATE OF status ON financial_transactions
FOR EACH ROW EXECUTE FUNCTION macc_workflow_expense_event();

CREATE FUNCTION macc_workflow_budget_event() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,public AS $$
BEGIN
    IF NEW.status='SUBMITTED' AND OLD.status IS DISTINCT FROM NEW.status THEN
        INSERT INTO public.workflow_source_events(tenant,tenant_owner,company_id,kind,source_id,amount)
        SELECT NEW.tenant,NEW.tenant_owner,NEW.company_id,'BUDGET_SUBMITTED',NEW.id,coalesce(sum(limit_amount),0)
        FROM public.budget_lines WHERE tenant=NEW.tenant AND company_id=NEW.company_id AND budget_id=NEW.id;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER workflow_budget_submitted AFTER UPDATE OF status ON budgets
FOR EACH ROW EXECUTE FUNCTION macc_workflow_budget_event();

CREATE INDEX notification_workspaces_idx ON notification_events(tenant,user_id,(payload_json->>'companyId'),created_at DESC,id);

CREATE FUNCTION macc_workflow_targets(after_id uuid)
RETURNS TABLE(id uuid, tenant uuid, tenant_owner uuid, company_id uuid, timezone varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path=pg_catalog,public AS $$
    SELECT w.id,w.tenant,w.tenant_owner,w.company_id,c.timezone
    FROM public.workflows w
    JOIN public.accounts a ON a.id=w.tenant AND a.tenant_owner=w.tenant_owner AND a.status='ACTIVE'
    JOIN public.whitelabels wl ON wl.id=w.tenant_owner AND wl.status='ACTIVE'
    JOIN public.companies c ON c.id=w.company_id AND c.tenant=w.tenant AND c.status='ACTIVE'
    JOIN public.features f ON f.feature_key='WORKFLOWS' AND f.status='ACTIVE'
    LEFT JOIN public.account_features e ON e.account_id=w.tenant AND e.feature_id=f.id
    WHERE w.status='PUBLISHED' AND w.published_version IS NOT NULL
      AND (e.id IS NULL AND f.default_enabled OR e.enabled AND (e.expires_at IS NULL OR e.expires_at>now()))
      AND (after_id IS NULL OR w.id>after_id)
    ORDER BY w.id LIMIT 32
$$;
REVOKE ALL ON FUNCTION macc_workflow_targets(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION macc_workflow_targets(uuid) TO finance_app;
