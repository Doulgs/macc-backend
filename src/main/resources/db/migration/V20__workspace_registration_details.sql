ALTER TABLE workspaces
    ADD COLUMN state_registration varchar(32),
    ADD COLUMN municipal_registration varchar(32),
    ADD COLUMN cnae varchar(16);
