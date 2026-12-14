ALTER TABLE workspaces
    ADD COLUMN decimal_places smallint NOT NULL DEFAULT 2
        CHECK (decimal_places BETWEEN 0 AND 4);
