package com.andromeda.almach.identity;

import com.andromeda.almach.shared.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

@Service
class WorkspaceService {
    private final Scope scope;
    private final SqlStore store;
    private final Audit audit;

    WorkspaceService(Scope scope, SqlStore store, Audit audit) {
        this.scope = scope;
        this.store = store;
        this.audit = audit;
    }

    private static String zone(String value) {
        if (value == null) return "America/Sao_Paulo";
        try {
            return ZoneId.of(value).getId();
        } catch (DateTimeException error) {
            throw ApiError.bad("Fuso horário inválido.");
        }
    }

    private static String document(DocumentType type, String value) {
        if ((type == null) != (clean(value) == null)) {
            throw ApiError.bad("Informe o tipo e o número do documento.");
        }
        return type == null ? null : type.normalize(value);
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    @Transactional(readOnly = true)
    PageResponse<Map<String, Object>> list(int page, int size) {
        long offset = PageResponse.offset(page, size);
        var all = scope.workspaces(scope.account());
        return PageResponse.of(all.stream().skip(offset).limit(size).toList(), page, size, all.size());
    }

    @Transactional
    Map<String, Object> create(IdentityRequests.WorkspaceInput input) {
        var context = scope.account();
        if (!scope.accountAdmin(context) || !scope.features(context).contains("MULTI_WORKSPACE"))
            throw ApiError.forbidden();
        store.require("select id from accounts where id=? for update", context.tenant());
        verifyLimit(context, "MULTI_WORKSPACE", "maxWorkspaces",
                "select count(*) from workspaces where tenant=? and status='ACTIVE'");
        var workspace = create(context.tenant(), context.owner(), context.userId(), input, false);
        audit.record(context, "CREATE", "WORKSPACE", (UUID) workspace.get("id"));
        return workspace;
    }

    @Transactional
    Map<String, Object> update(UUID id, IdentityRequests.WorkspacePatch patch) {
        var context = scope.account();
        if (!scope.accountAdmin(context)) throw ApiError.forbidden();
        scope.workspace(context, id, "workspaces.read", null);
        if (patch.legalName() != null && patch.legalName().isBlank())
            throw ApiError.bad("Nome do workspace obrigatório.");
        store.require("""
                        update workspaces set legal_name=coalesce(?,legal_name),trade_name=coalesce(?,trade_name),
                            document_type=coalesce(?,document_type),document=coalesce(?,document),
                            timezone=coalesce(?,timezone),decimal_places=coalesce(?,decimal_places),updated_at=now()
                        where tenant=? and id=? and status='ACTIVE' returning id
                        """, clean(patch.legalName()), clean(patch.tradeName()), patch.documentType() == null ? null : patch.documentType().name(), document(patch.documentType(), patch.documentNumber()),
                patch.timezone() == null ? null : zone(patch.timezone()), patch.decimalPlaces(), context.tenant(), id);
        audit.record(context, "UPDATE", "WORKSPACE", id);
        return scope.workspaces(context).stream().filter(item -> id.equals(item.get("id"))).findFirst().orElseThrow(ApiError::missing);
    }

    @Transactional
    void delete(UUID id) {
        var context = scope.account();
        if (!scope.accountAdmin(context)) throw ApiError.forbidden();
        store.require("select id from accounts where id=? for update", context.tenant());
        scope.workspace(context, id, "workspaces.read", null);
        var workspace = store.require("select is_primary from workspaces where tenant=? and id=? for update", context.tenant(), id);
        if (Boolean.TRUE.equals(workspace.get("isPrimary"))) {
            throw ApiError.conflict("O workspace principal não pode ser excluído.");
        }
        try {
            store.update("delete from customers where tenant=? and workspace_id=? and is_default_consumer", context.tenant(), id);
            store.update("delete from categories where tenant=? and workspace_id=?", context.tenant(), id);
            store.update("delete from workspace_members where tenant=? and workspace_id=?", context.tenant(), id);
            store.update("delete from workspaces where tenant=? and id=?", context.tenant(), id);
        } catch (org.springframework.dao.DataIntegrityViolationException error) {
            throw ApiError.conflict("O workspace possui registros vinculados.");
        }
        audit.record(context, "DELETE", "WORKSPACE", id);
    }

    Map<String, Object> create(UUID tenant, UUID owner, UUID userId, IdentityRequests.WorkspaceInput input, boolean primary) {
        var workspace = store.insert("workspaces", tenant, owner, null, "legal_name", input.legalName().strip(),
                "trade_name", clean(input.tradeName()), "document_type", input.documentType() == null ? null : input.documentType().name(),
                "document", document(input.documentType(), input.documentNumber()), "currency", "BRL",
                "timezone", zone(input.timezone()), "is_primary", primary);
        UUID id = (UUID) workspace.get("id");
        store.insert("workspace_members", tenant, owner, id, "user_id", userId, "workspace_role", "OWNER");
        scope.bind(tenant, owner, id);
        var consumer = store.insert("customers", tenant, owner, id, "name", "Consumidor",
                "person_type", "INDIVIDUAL", "is_default_consumer", true);
        audit.record(new Scope.Context(tenant, owner, userId, id, "OWNER", "OWNER"),
                "CREATE", "CUSTOMER", (UUID) consumer.get("id"));
        store.update("""
                insert into categories (tenant,tenant_owner,workspace_id,name,kind)
                values (?,?,?,'Vendas','INCOME'), (?,?,?,'Serviços','INCOME'), (?,?,?,'Operacional','EXPENSE'),
                       (?,?,?,'Pessoal','EXPENSE'), (?,?,?,'Tributos','EXPENSE')
                """, tenant, owner, id, tenant, owner, id, tenant, owner, id, tenant, owner, id, tenant, owner, id);
        workspace.keySet().removeAll(java.util.List.of("tenant", "tenantOwner", "createdAt", "updatedAt"));
        workspace.put("documentNumber", workspace.remove("document"));
        workspace.put("role", "OWNER");
        return workspace;
    }

    void verifyLimit(Scope.Context context, String feature, String key, String countSql) {
        var limit = store.row("""
                select limits_json ->> ? as cap from account_features a join almach_feature_catalog() f on f.id=a.feature_id
                where a.tenant=? and f.feature_key=?
                """, key, context.tenant(), feature);
        if (limit == null || limit.get("cap") == null) return;
        long max;
        try {
            max = Long.parseLong(limit.get("cap").toString());
        } catch (NumberFormatException error) {
            throw ApiError.conflict("Limite do plano inválido.");
        }
        if (store.scalar(countSql, Long.class, context.tenant()) >= max) {
            throw ApiError.conflict("Limite do plano atingido.");
        }
    }
}
