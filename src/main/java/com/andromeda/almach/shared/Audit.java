package com.andromeda.almach.shared;

import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class Audit {
    private final SqlStore store;

    public Audit(SqlStore store) {
        this.store = store;
    }

    public void record(Scope.Context context, String action, String entityType, UUID entityId) {
        store.update("""
                        insert into audit_logs (tenant,tenant_owner,workspace_id,actor_user_id,action,entity_type,entity_id,correlation_id)
                        values (?,?,?,?,?,?,?,?)
                        """, context.tenant(), context.owner(), context.workspaceId(), context.userId(),
                action, entityType, entityId, MDC.get("traceId"));
    }
}
