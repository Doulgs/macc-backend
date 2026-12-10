package com.andromeda.almach.finance;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import com.andromeda.almach.shared.WorkspaceRecords;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/categories/links/{type}/{id}")
class CategoryLinks {
    private record Target(String table, String permission, String feature) {}

    private static final Map<String, Target> TARGETS = Map.of(
            "financial-accounts", new Target("financial_accounts", "financial", "FINANCIAL_CORE"),
            "transactions", new Target("financial_transactions", "financial", "FINANCIAL_CORE"),
            "transfers", new Target("transfers", "financial", "FINANCIAL_CORE"),
            "payables", new Target("payables", "financial", "FINANCIAL_CORE"),
            "receivables", new Target("receivables", "financial", "FINANCIAL_CORE"),
            "sales", new Target("sales", "sales", "SALES"),
            "customers", new Target("customers", "customer", "SALES"),
            "catalog-items", new Target("catalog_items", "catalog", "SALES"),
            "budgets", new Target("budgets", "budget", "BUDGETS"),
            "workflows", new Target("workflows", "workflows", "WORKFLOWS"));

    private final Scope scope;
    private final SqlStore store;
    private final WorkspaceRecords records;

    CategoryLinks(Scope scope, SqlStore store, WorkspaceRecords records) {
        this.scope = scope;
        this.store = store;
        this.records = records;
    }

    record Links(@NotNull @Size(max = 50) List<@NotNull UUID> categoryIds) {}

    @GetMapping
    @Transactional(readOnly = true)
    Map<String, Object> list(@PathVariable String type, @PathVariable UUID id) {
        var target = target(type);
        var context = scope.workspace(target.permission() + ".read", target.feature());
        records.find(target.table(), context, id, false);
        var choices = store.rows("""
                select c.id,c.name,c.icon,c.color,c.kind,c.status, (l.id is not null) as selected
                from categories c left join categories_link l
                    on l.category_id=c.id and l.record_type=? and l.record_id=?
                where c.tenant=? and c.workspace_id=? and (c.status='ACTIVE' or l.id is not null)
                order by c.name,c.id
                """, type, id, context.tenant(), context.workspaceId());
        return Map.of("items", choices);
    }

    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void replace(@PathVariable String type, @PathVariable UUID id, @Valid @RequestBody Links input) {
        var target = target(type);
        var context = scope.workspace(target.permission() + ".write", target.feature());
        records.find(target.table(), context, id, true);
        var requested = input.categoryIds().stream().distinct().sorted().toList();
        for (UUID categoryId : requested) {
            if (store.row("""
                    select id from categories where tenant=? and workspace_id=? and id=? and status='ACTIVE' for share
                    """, context.tenant(), context.workspaceId(), categoryId) == null
                    && store.row("""
                       select id from categories_link where tenant=? and workspace_id=? and record_type=?
                           and record_id=? and category_id=?
                       """, context.tenant(), context.workspaceId(), type, id, categoryId) == null) {
                throw ApiError.bad("Categoria indisponível neste workspace.");
            }
        }
        store.update("""
                delete from categories_link where tenant=? and workspace_id=? and record_type=? and record_id=?
                """, context.tenant(), context.workspaceId(), type, id);
        for (UUID categoryId : requested) {
            store.update("""
                    insert into categories_link (tenant,tenant_owner,workspace_id,category_id,record_type,record_id)
                    values (?,?,?,?,?,?)
                    """, context.tenant(), context.owner(), context.workspaceId(), categoryId, type, id);
        }
    }

    private static Target target(String type) {
        var target = TARGETS.get(type);
        if (target == null) throw ApiError.missing();
        return target;
    }
}
