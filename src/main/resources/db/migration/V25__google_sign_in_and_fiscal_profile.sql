-- Sign-in with external providers. The subject is the stable identifier of the person at the provider.
CREATE TABLE user_identities (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    user_id uuid NOT NULL REFERENCES users (id),
    provider varchar(16) NOT NULL CHECK (provider IN ('GOOGLE')),
    subject varchar(255) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (provider, subject),
    UNIQUE (user_id, provider)
);
ALTER TABLE user_identities ENABLE ROW LEVEL SECURITY;
ALTER TABLE user_identities FORCE ROW LEVEL SECURITY;
CREATE POLICY user_identities_scope ON user_identities TO "hourtech-app" USING (
    subject = nullif(current_setting('app.auth_subject', true), '')
) WITH CHECK (
    subject = nullif(current_setting('app.auth_subject', true), '')
    AND user_id = nullif(current_setting('app.auth_user_id', true), '')::uuid
);
GRANT SELECT, INSERT ON user_identities TO "hourtech-app";

-- What an invoice needs from its issuer, besides the registration and the address that already exist.
-- tax_regime follows the CRT codes of the NF-e: 1 Simples Nacional, 2 Simples above the sublimit, 3 regular, 4 MEI.
ALTER TABLE workspaces
    ADD COLUMN tax_regime varchar(24) CHECK (tax_regime IN ('SIMPLES_NACIONAL', 'SIMPLES_EXCESS', 'REGULAR', 'MEI')),
    ADD COLUMN city_code varchar(7) CHECK (city_code ~ '^[1-5][0-9]{6}$');
