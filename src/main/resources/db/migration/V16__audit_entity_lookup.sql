CREATE INDEX audit_logs_workspace_entity_action_idx
    ON audit_logs (tenant, workspace_id, entity_type, entity_id, action, created_at DESC, id DESC);
