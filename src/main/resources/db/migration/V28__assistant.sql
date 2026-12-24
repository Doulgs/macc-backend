INSERT INTO features (tenant,tenant_owner,feature_key,description)
VALUES ('019aa000-0000-7000-8000-000000000002','019aa000-0000-7000-8000-000000000001','ASSISTANT','Hour.IA');
INSERT INTO plan_features (plan_code,feature_key) SELECT code,'ASSISTANT' FROM plans;
ALTER TABLE account_features NO FORCE ROW LEVEL SECURITY;
INSERT INTO account_features (tenant,tenant_owner,account_id,feature_id,enabled)
SELECT a.id,a.tenant_owner,a.id,f.id,true FROM accounts a CROSS JOIN features f
WHERE f.feature_key='ASSISTANT' AND a.plan_code<>'PLATFORM' ON CONFLICT DO NOTHING;
ALTER TABLE account_features FORCE ROW LEVEL SECURITY;

-- One credit is US$ 0.001 of what the provider charges. Change the values here to change the margin.
ALTER TABLE plans ADD COLUMN monthly_credits integer NOT NULL DEFAULT 0 CHECK (monthly_credits >= 0);
UPDATE plans SET monthly_credits = CASE code WHEN 'ESSENTIAL' THEN 2000 WHEN 'PROFESSIONAL' THEN 6000 WHEN 'ENTERPRISE' THEN 15000 ELSE 0 END;

-- Models offered with the keys of the platform. Prices in US$ per million tokens, checked on 2026-12-23.
CREATE TABLE ai_models (
    provider varchar(16) NOT NULL,
    model varchar(80) NOT NULL,
    name varchar(80) NOT NULL,
    input_price numeric(10,4) NOT NULL CHECK (input_price > 0),
    cached_price numeric(10,4) NOT NULL CHECK (cached_price >= 0),
    output_price numeric(10,4) NOT NULL CHECK (output_price > 0),
    position integer NOT NULL,
    status varchar(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INACTIVE')),
    PRIMARY KEY (provider, model)
);
INSERT INTO ai_models (provider,model,name,input_price,cached_price,output_price,position) VALUES
    ('ANTHROPIC','claude-opus-5-6','Claude Opus 5.6',4,0.2,20,1),
    ('ANTHROPIC','claude-sonnet-5-6','Claude Sonnet 5.6',2,0.1,10,2),
    ('ANTHROPIC','claude-haiku-5-5','Claude Haiku 5.5',0.1,0.01,0.5,3),
    ('OPENAI','gpt-6.2-sol','GPT-6.2 Sol',2,0.1,10,4),
    ('OPENAI','gpt-6-luna','GPT-6 Luna',0.1,0.01,0.5,5),
    ('GEMINI','gemini-4-hydrogen','Gemini 4 Hydrogen',1.5,0.075,7.5,6),
    ('GEMINI','gemini-3.8-flash','Gemini 3.8 Flash',1.5,0.15,7.5,7),
    ('DEEPSEEK','deepseek-v4-pro','DeepSeek V4 Pro',1.32,0.044,3.96,8),
    ('DEEPSEEK','deepseek-flash','DeepSeek Flash',0.3,0.006,1.2,9);
GRANT SELECT ON ai_models TO "hourtech-app";

CREATE TABLE assistant_settings (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    provider varchar(16) NOT NULL,
    model varchar(120) NOT NULL,
    own_key boolean NOT NULL DEFAULT false,
    instructions varchar(2000) NOT NULL DEFAULT '',
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces (id, tenant, tenant_owner)
);
CREATE TABLE assistant_credentials (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    provider varchar(16) NOT NULL,
    -- Encrypted by the application. The hint has only the last characters.
    api_key text NOT NULL,
    key_hint varchar(8) NOT NULL,
    UNIQUE (workspace_id, provider),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces (id, tenant, tenant_owner)
);

-- Conversations with the assistant are private to each person.
CREATE TABLE assistant_conversations (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    user_id uuid NOT NULL,
    title varchar(80) NOT NULL,
    last_message_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, tenant, tenant_owner, workspace_id, user_id),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces (id, tenant, tenant_owner)
);
CREATE INDEX assistant_conversations_person_idx ON assistant_conversations (tenant, workspace_id, user_id, last_message_at DESC, id DESC);

-- Plain text per message: embeddings can later be added in a table of their own, with this id.
CREATE TABLE assistant_messages (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    user_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    conversation_id uuid NOT NULL,
    role varchar(9) NOT NULL CHECK (role IN ('USER','ASSISTANT')),
    body text NOT NULL DEFAULT '',
    -- WAITING: an action needs the approval of the person.
    status varchar(8) NOT NULL DEFAULT 'DONE' CHECK (status IN ('RUNNING','WAITING','DONE','FAILED','STOPPED')),
    steps jsonb NOT NULL DEFAULT '[]',
    pending jsonb,
    -- What the provider needs to continue after an approval, as text because the order of the fields matters. Removed at the end.
    state text,
    provider varchar(16),
    model varchar(120),
    own_key boolean NOT NULL DEFAULT false,
    credits integer NOT NULL DEFAULT 0,
    client_key varchar(180),
    version bigint NOT NULL DEFAULT 1,
    UNIQUE (user_id, workspace_id, client_key),
    FOREIGN KEY (conversation_id, tenant, tenant_owner, workspace_id, user_id)
        REFERENCES assistant_conversations (id, tenant, tenant_owner, workspace_id, user_id) ON DELETE CASCADE
);
CREATE INDEX assistant_messages_thread_idx ON assistant_messages (conversation_id, id DESC);
CREATE UNIQUE INDEX assistant_messages_running_uq ON assistant_messages (conversation_id) WHERE status = 'RUNNING';

-- Credits belong to the account and are renewed every month.
CREATE TABLE credit_balances (
    tenant uuid PRIMARY KEY,
    tenant_owner uuid NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    balance integer NOT NULL DEFAULT 0,
    granted integer NOT NULL DEFAULT 0,
    period_start date NOT NULL,
    version bigint NOT NULL DEFAULT 1,
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts (id, tenant_owner)
);
-- Every change of the balance, never edited. The sum of the entries is the balance.
CREATE TABLE credit_entries (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    kind varchar(8) NOT NULL CHECK (kind IN ('GRANT','EXPIRE','USAGE')),
    credits integer NOT NULL CHECK (credits <> 0),
    balance_after integer NOT NULL,
    workspace_id uuid,
    user_id uuid,
    -- Kept after the conversation is deleted: the consumption still happened.
    message_id uuid,
    step integer,
    provider varchar(16),
    model varchar(120),
    own_key boolean,
    input_tokens integer,
    cached_tokens integer,
    output_tokens integer,
    UNIQUE (message_id, step),
    CHECK ((kind = 'USAGE') = (message_id IS NOT NULL)),
    FOREIGN KEY (tenant, tenant_owner) REFERENCES accounts (id, tenant_owner)
);
CREATE INDEX credit_entries_account_idx ON credit_entries (tenant, id DESC);

DO $$
DECLARE relation text;
DECLARE account_rule text := 'tenant = nullif(current_setting(''app.tenant_id'', true), '''')::uuid
    AND tenant_owner = nullif(current_setting(''app.tenant_owner_id'', true), '''')::uuid';
DECLARE workspace_rule text := account_rule || ' AND workspace_id = nullif(current_setting(''app.workspace_id'', true), '''')::uuid';
DECLARE person_rule text := workspace_rule || ' AND user_id = nullif(current_setting(''app.auth_user_id'', true), '''')::uuid';
BEGIN
    FOREACH relation IN ARRAY ARRAY['credit_balances','credit_entries','assistant_settings','assistant_credentials',
        'assistant_conversations','assistant_messages'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', relation);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', relation);
        EXECUTE format('CREATE POLICY runtime_scope ON %I TO "hourtech-app" USING (%s) WITH CHECK (%s)', relation,
            CASE WHEN relation LIKE 'credit%' THEN account_rule WHEN relation IN ('assistant_settings','assistant_credentials') THEN workspace_rule ELSE person_rule END,
            CASE WHEN relation LIKE 'credit%' THEN account_rule WHEN relation IN ('assistant_settings','assistant_credentials') THEN workspace_rule ELSE person_rule END);
    END LOOP;
    -- The cascade of a deleted conversation runs as the owner of the tables.
    EXECUTE format('CREATE POLICY cascade_delete ON assistant_messages TO %I USING (true)', current_user);
    EXECUTE format('CREATE POLICY cascade_lookup ON assistant_conversations TO %I USING (true)', current_user);
END $$;
GRANT SELECT, INSERT, UPDATE ON assistant_settings, credit_balances, assistant_messages TO "hourtech-app";
GRANT SELECT, INSERT ON credit_entries TO "hourtech-app";
GRANT SELECT, INSERT, UPDATE, DELETE ON assistant_credentials, assistant_conversations TO "hourtech-app";
