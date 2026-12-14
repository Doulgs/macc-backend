-- Personal dashboard layouts: one per user, workspace and dashboard.
-- The layout stores only widget structure (ids, positions, sizes, visibility), never rendered content or data.
CREATE TABLE dashboard_layouts (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL,
    dashboard_key varchar(100) NOT NULL CHECK (dashboard_key ~ '^[a-z0-9][a-z0-9-]{0,99}$'),
    layout jsonb NOT NULL CHECK (jsonb_typeof(layout) = 'object' AND octet_length(layout::text) <= 65536),
    version integer NOT NULL DEFAULT 1 CHECK (version > 0),
    UNIQUE (tenant, workspace_id, user_id, dashboard_key),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces (id, tenant, tenant_owner) ON DELETE CASCADE,
    FOREIGN KEY (tenant, user_id, workspace_id) REFERENCES workspace_members (tenant, user_id, workspace_id) ON DELETE CASCADE
);
ALTER TABLE dashboard_layouts ENABLE ROW LEVEL SECURITY;
ALTER TABLE dashboard_layouts FORCE ROW LEVEL SECURITY;
-- Layouts are personal: besides the workspace scope, a user only sees and writes their own rows.
CREATE POLICY dashboard_layouts_scope ON dashboard_layouts TO "hourtech-app" USING (
    tenant = nullif(current_setting('app.tenant_id', true), '')::uuid
    AND tenant_owner = nullif(current_setting('app.tenant_owner_id', true), '')::uuid
    AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
    AND user_id = nullif(current_setting('app.auth_user_id', true), '')::uuid
);
GRANT SELECT, INSERT, UPDATE, DELETE ON dashboard_layouts TO "hourtech-app";
