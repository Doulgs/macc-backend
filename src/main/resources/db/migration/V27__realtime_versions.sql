-- Events and refreshed lists can reach a screen in any order. The version tells which state is newer.
ALTER TABLE conversations ADD COLUMN version bigint NOT NULL DEFAULT 1;
ALTER TABLE messages ADD COLUMN version bigint NOT NULL DEFAULT 1;
CREATE FUNCTION almach_next_version() RETURNS trigger LANGUAGE plpgsql SET search_path = pg_catalog AS $$
BEGIN
    NEW.version := OLD.version + 1;
    RETURN NEW;
END $$;
CREATE TRIGGER conversations_version BEFORE UPDATE ON conversations FOR EACH ROW EXECUTE FUNCTION almach_next_version();
CREATE TRIGGER messages_version BEFORE UPDATE ON messages FOR EACH ROW EXECUTE FUNCTION almach_next_version();
