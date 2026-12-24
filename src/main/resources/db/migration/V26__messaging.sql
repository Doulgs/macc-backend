INSERT INTO features (tenant,tenant_owner,feature_key,description)
VALUES ('019aa000-0000-7000-8000-000000000002','019aa000-0000-7000-8000-000000000001','MESSAGING','Comunicação');
-- Every plan includes it. Remove a row here to sell it only in the higher plans.
INSERT INTO plan_features (plan_code,feature_key) SELECT code,'MESSAGING' FROM plans;
ALTER TABLE account_features NO FORCE ROW LEVEL SECURITY;
INSERT INTO account_features (tenant,tenant_owner,account_id,feature_id,enabled)
SELECT a.id,a.tenant_owner,a.id,f.id,true FROM accounts a CROSS JOIN features f
WHERE f.feature_key='MESSAGING' AND a.plan_code<>'PLATFORM' ON CONFLICT DO NOTHING;
ALTER TABLE account_features FORCE ROW LEVEL SECURITY;

-- A number or profile of the company in an outside messaging service.
CREATE TABLE message_channels (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    provider varchar(16) NOT NULL CHECK (provider IN ('WHATSAPP')),
    external_id varchar(64) NOT NULL,
    external_account_id varchar(64) NOT NULL,
    display_name varchar(160) NOT NULL DEFAULT '',
    display_address varchar(40) NOT NULL DEFAULT '',
    status varchar(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','ERROR','DISCONNECTED')),
    status_detail varchar(300),
    shared_with_app boolean NOT NULL DEFAULT false,
    -- Encrypted by the application; removed when the channel is disconnected.
    access_token text,
    token_expires_at timestamptz,
    connected_by uuid,
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    CHECK ((status = 'DISCONNECTED') = (access_token IS NULL)),
    FOREIGN KEY (workspace_id, tenant, tenant_owner) REFERENCES workspaces (id, tenant, tenant_owner)
);
-- One company answers each number at a time, so an event always has a single destination.
CREATE UNIQUE INDEX message_channels_external_uq ON message_channels (provider, external_id) WHERE status <> 'DISCONNECTED';
CREATE INDEX message_channels_workspace_idx ON message_channels (tenant, workspace_id);

CREATE TABLE conversations (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    channel_id uuid NOT NULL,
    customer_id uuid,
    contact_name varchar(160) NOT NULL DEFAULT '',
    contact_username varchar(64),
    -- WhatsApp may hide the phone of people with a username; contact_user_id is always sent.
    contact_phone varchar(20) CHECK (contact_phone ~ '^[0-9]{6,20}$'),
    contact_user_id varchar(160),
    status varchar(16) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
    assigned_user_id uuid,
    unread_count integer NOT NULL DEFAULT 0 CHECK (unread_count >= 0),
    last_message_at timestamptz NOT NULL DEFAULT now(),
    last_message_preview varchar(160) NOT NULL DEFAULT '',
    last_message_direction varchar(3) CHECK (last_message_direction IN ('IN','OUT')),
    -- Start of the 24 hours in which free messages are allowed.
    last_inbound_at timestamptz,
    UNIQUE (id, tenant, tenant_owner, workspace_id),
    UNIQUE (channel_id, contact_phone),
    UNIQUE (channel_id, contact_user_id),
    CHECK (contact_phone IS NOT NULL OR contact_user_id IS NOT NULL),
    FOREIGN KEY (channel_id, tenant, tenant_owner, workspace_id) REFERENCES message_channels (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (customer_id, tenant, tenant_owner, workspace_id) REFERENCES customers (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (tenant, assigned_user_id, workspace_id) REFERENCES workspace_members (tenant, user_id, workspace_id)
);
CREATE INDEX conversations_inbox_idx ON conversations (tenant, workspace_id, status, last_message_at DESC, id DESC);
CREATE INDEX conversations_customer_idx ON conversations (tenant, workspace_id, customer_id) WHERE customer_id IS NOT NULL;
CREATE INDEX conversations_unread_idx ON conversations (tenant, workspace_id) WHERE unread_count > 0;

CREATE TABLE messages (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    channel_id uuid NOT NULL,
    conversation_id uuid NOT NULL,
    direction varchar(3) NOT NULL CHECK (direction IN ('IN','OUT')),
    kind varchar(16) NOT NULL CHECK (kind IN ('TEXT','IMAGE','AUDIO','VIDEO','DOCUMENT','STICKER','LOCATION','CONTACTS',
        'REACTION','TEMPLATE','UNSUPPORTED')),
    body text NOT NULL DEFAULT '',
    -- UNCONFIRMED: the provider did not answer, so the message may or may not have been sent.
    status varchar(16) NOT NULL CHECK (status IN ('RECEIVED','PENDING','UNCONFIRMED','SENT','DELIVERED','READ','FAILED')),
    error_detail varchar(300),
    external_id varchar(255),
    reply_to_external_id varchar(255),
    client_key varchar(128),
    sent_by uuid,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    media_id varchar(128),
    media_type varchar(128),
    media_name varchar(240),
    media_key varchar(300),
    media_status varchar(16) CHECK (media_status IN ('WAITING','STORED','FAILED')),
    media_attempts integer NOT NULL DEFAULT 0,
    CHECK ((direction = 'IN') = (status = 'RECEIVED')),
    UNIQUE (channel_id, external_id),
    UNIQUE (conversation_id, client_key),
    FOREIGN KEY (conversation_id, tenant, tenant_owner, workspace_id) REFERENCES conversations (id, tenant, tenant_owner, workspace_id),
    FOREIGN KEY (channel_id, tenant, tenant_owner, workspace_id) REFERENCES message_channels (id, tenant, tenant_owner, workspace_id)
);
CREATE INDEX messages_thread_idx ON messages (conversation_id, occurred_at DESC, id DESC);
CREATE INDEX messages_media_idx ON messages (created_at) WHERE media_status = 'WAITING';

-- Events are stored before they are processed: the provider has no way to ask for them again. Processed rows are deleted.
CREATE TABLE message_events (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant uuid NOT NULL,
    tenant_owner uuid NOT NULL,
    workspace_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    channel_id uuid NOT NULL,
    field varchar(64) NOT NULL,
    payload jsonb NOT NULL,
    attempts integer NOT NULL DEFAULT 0,
    available_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (channel_id, tenant, tenant_owner, workspace_id) REFERENCES message_channels (id, tenant, tenant_owner, workspace_id)
);
CREATE INDEX message_events_pending_idx ON message_events (available_at) WHERE attempts < 12;

DO $$
DECLARE relation text;
DECLARE rule text := 'tenant = nullif(current_setting(''app.tenant_id'', true), '''')::uuid
    AND tenant_owner = nullif(current_setting(''app.tenant_owner_id'', true), '''')::uuid
    AND workspace_id = nullif(current_setting(''app.workspace_id'', true), '''')::uuid';
BEGIN
    FOREACH relation IN ARRAY ARRAY['message_channels','conversations','messages','message_events'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', relation);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', relation);
        EXECUTE format('CREATE POLICY workspace_scope ON %I TO "hourtech-app" USING (%s) WITH CHECK (%s)', relation, rule, rule);
        EXECUTE format('CREATE POLICY worker_lookup ON %I FOR SELECT TO %I USING (true)', relation, current_user);
    END LOOP;
    EXECUTE format('CREATE POLICY expired_purge ON message_events FOR DELETE TO %I USING (created_at < now() - interval ''30 days'')', current_user);
END $$;
GRANT SELECT, INSERT, UPDATE ON message_channels, messages TO "hourtech-app";
GRANT SELECT, INSERT, UPDATE, DELETE ON conversations, message_events TO "hourtech-app";

-- The webhook knows only the number. These functions return where it belongs, never its content.
CREATE FUNCTION almach_message_channel(channel_provider text, channel_external_id text)
RETURNS TABLE(id uuid, tenant uuid, tenant_owner uuid, workspace_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT c.id,c.tenant,c.tenant_owner,c.workspace_id FROM public.message_channels c
    WHERE c.provider=channel_provider AND c.external_id=channel_external_id AND c.status<>'DISCONNECTED'
$$;
CREATE FUNCTION almach_message_account_in_use(channel_provider text, account_id text) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT EXISTS (SELECT 1 FROM public.message_channels c
        WHERE c.provider=channel_provider AND c.external_account_id=account_id AND c.status<>'DISCONNECTED')
$$;
CREATE FUNCTION almach_message_event_targets()
RETURNS TABLE(id uuid, tenant uuid, tenant_owner uuid, workspace_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT e.id,e.tenant,e.tenant_owner,e.workspace_id FROM public.message_events e
    WHERE e.available_at<=now() AND e.attempts<12 ORDER BY e.available_at LIMIT 100
$$;
CREATE FUNCTION almach_message_media_targets()
RETURNS TABLE(id uuid, tenant uuid, tenant_owner uuid, workspace_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT m.id,m.tenant,m.tenant_owner,m.workspace_id FROM public.messages m
    WHERE m.media_status='WAITING' AND m.updated_at<now()-make_interval(secs => m.media_attempts*60) ORDER BY m.created_at LIMIT 20
$$;
CREATE FUNCTION almach_purge_message_events() RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    DELETE FROM public.message_events WHERE created_at < now() - interval '30 days'
$$;
REVOKE ALL ON FUNCTION almach_message_channel(text,text), almach_message_account_in_use(text,text), almach_message_event_targets(),
    almach_message_media_targets(), almach_purge_message_events() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION almach_message_channel(text,text), almach_message_account_in_use(text,text), almach_message_event_targets(),
    almach_message_media_targets(), almach_purge_message_events() TO "hourtech-app";
