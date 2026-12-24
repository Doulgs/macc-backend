-- NF-e access keys carry the issuer CNPJ, whose first 12 characters may be letters since July 2026.
ALTER TABLE catalog_stock_entries DROP CONSTRAINT catalog_stock_invoice_reference;
ALTER TABLE catalog_stock_entries ADD CONSTRAINT catalog_stock_invoice_reference CHECK (
    (invoice_key IS NULL AND invoice_line IS NULL) OR
    (invoice_key IS NOT NULL AND invoice_key ~ '^[0-9]{6}[0-9A-Z]{12}[0-9]{26}$'
        AND invoice_line IS NOT NULL AND invoice_line > 0)
);

-- Idempotency replies and ended sessions are operational data. They are removed once they can no longer be used.
CREATE INDEX idempotency_keys_expiry_idx ON idempotency_keys (expires_at);
CREATE INDEX refresh_sessions_expiry_idx ON refresh_sessions (expires_at);

-- RLS is forced for the owner too, so the function needs its own policies when the owner is not a superuser.
DO $$
BEGIN
    EXECUTE format('CREATE POLICY expired_purge ON idempotency_keys FOR DELETE TO %I USING (expires_at < now())', current_user);
    EXECUTE format('CREATE POLICY expired_purge_read ON refresh_sessions FOR SELECT TO %I USING (expires_at < now())', current_user);
    EXECUTE format('CREATE POLICY expired_purge ON refresh_sessions FOR DELETE TO %I USING (expires_at < now())', current_user);
END $$;

CREATE FUNCTION almach_purge_expired(batch integer) RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
DECLARE removed integer;
DECLARE total integer := 0;
BEGIN
    DELETE FROM public.idempotency_keys WHERE id IN (
        SELECT id FROM public.idempotency_keys WHERE expires_at < now() ORDER BY expires_at LIMIT batch);
    GET DIAGNOSTICS removed = ROW_COUNT;
    total := total + removed;
    -- Ended sessions stay for 30 days to support incident analysis.
    DELETE FROM public.refresh_sessions WHERE id IN (
        SELECT id FROM public.refresh_sessions WHERE expires_at < now() - interval '30 days' ORDER BY expires_at LIMIT batch);
    GET DIAGNOSTICS removed = ROW_COUNT;
    RETURN total + removed;
END $$;
REVOKE ALL ON FUNCTION almach_purge_expired(integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION almach_purge_expired(integer) TO "hourtech-app";
