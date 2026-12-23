package com.andromeda.almach.shared;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class WorkspaceRecords {
    private final SqlStore store;

    public WorkspaceRecords(SqlStore store) {
        this.store = store;
    }

    public Map<String, Object> find(String table, Scope.Context context, UUID id, boolean lock) {
        return store.require("select * from " + table + " where tenant=? and workspace_id=? and id=?" + (lock ? " for update" : ""),
                context.tenant(), context.workspaceId(), id);
    }

    public Map<String, Object> active(String table, Scope.Context context, UUID id) {
        var result = find(table, context, id, false);
        if (!"ACTIVE".equals(result.get("status"))) {
            throw ApiError.conflict("catalog_items".equals(table) && "PRODUCT".equals(result.get("kind"))
                    ? "O produto está desativado." : "O registro está arquivado.");
        }
        return result;
    }

    public ZoneId timezone(Scope.Context context) {
        return ZoneId.of(store.scalar("select timezone from workspaces where tenant=? and id=?",
                String.class, context.tenant(), context.workspaceId()));
    }

    public PageResponse<Map<String, Object>> list(Scope.Context context, Filter filter, String table,
                                                  String select, String searchField, String dateField) {
        long offset = PageResponse.offset(filter.page(), filter.size());
        StringBuilder where = new StringBuilder(" where r.tenant=? and r.workspace_id=?");
        List<Object> args = new ArrayList<>(List.of(context.tenant(), context.workspaceId()));
        if (filter.q() != null && !filter.q().isBlank()) {
            if (filter.q().length() > 160) throw ApiError.bad("Busca muito longa.");
            String term = filter.q().strip();
            String digits = term.replaceAll("\\D", "");
            if (table.equals("customer_details") && !digits.isEmpty()) {
                // The counter finds a customer by name, CPF/CNPJ or phone, whatever punctuation was typed or stored.
                where.append(" and (r.").append(searchField).append(" ilike ?")
                        .append(" or regexp_replace(coalesce(r.document_number,''),'\\D','','g') like ?")
                        .append(" or regexp_replace(coalesce(r.phone,''),'\\D','','g') like ?)");
                args.add("%" + term + "%");
                args.add("%" + digits + "%");
                args.add("%" + digits + "%");
            } else {
                where.append(" and r.").append(searchField).append(" ilike ?");
                args.add("%" + term + "%");
            }
        }
        if (filter.status() != null && !filter.status().isBlank()) {
            if (filter.status().equals("OVERDUE") && List.of("payables", "receivables").contains(table)) {
                where.append(" and r.status in ('OPEN','PARTIAL') and r.due_date<?");
                args.add(LocalDate.now(timezone(context)));
            } else {
                where.append(" and r.status=?");
                args.add(filter.status());
            }
        }
        if (filter.type() != null && List.of("financial_transactions", "financial_accounts").contains(table)) {
            where.append(" and r.type=?");
            args.add(filter.type());
        }
        if (filter.kind() != null && List.of("categories", "financial_categories", "catalog_items").contains(table)) {
            where.append(" and r.kind=?");
            args.add(filter.kind());
        }
        if (filter.startDate() != null && filter.endDate() != null && filter.endDate().isBefore(filter.startDate())) {
            throw ApiError.bad("Período inválido.");
        }
        if (dateField != null && filter.startDate() != null) {
            where.append(" and r.").append(dateField).append(">=?");
            args.add(filter.startDate());
        }
        if (dateField != null && filter.endDate() != null) {
            where.append(" and r.").append(dateField).append("<=?");
            args.add(filter.endDate());
        }
        if (filter.financialAccountId() != null) {
            if (table.equals("transfers")) {
                where.append(" and (r.source_account_id=? or r.destination_account_id=?)");
                args.add(filter.financialAccountId());
                args.add(filter.financialAccountId());
            } else if (table.equals("financial_transactions")) {
                where.append("""
                          and (r.financial_account_id=? or exists (
                            select 1 from financial_movements m where m.tenant=r.tenant and m.workspace_id=r.workspace_id
                            and m.transaction_id=r.id and m.financial_account_id=?))
                        """);
                args.add(filter.financialAccountId());
                args.add(filter.financialAccountId());
            }
        }
        if (filter.categoryId() != null && List.of("financial_transactions", "payables", "receivables").contains(table)) {
            where.append(" and r.category_id=?");
            args.add(filter.categoryId());
        }
        String from = " from " + table + " r" + where;
        long count = store.scalar("select count(*)" + from, Long.class, args.toArray());
        args.add(filter.size());
        args.add(offset);
        String defaultOrder = dateField == null ? "created_at" : dateField;
        String order = order(filter.sort(), searchField, defaultOrder);
        var items = store.rows("select " + select + from + " order by " + order + ", r.id limit ? offset ?", args.toArray());
        return PageResponse.of(items, filter.page(), filter.size(), count);
    }

    private String order(String requested, String searchField, String defaultOrder) {
        if (requested == null || requested.isBlank()) return "r." + defaultOrder + " desc";
        String[] parts = requested.split(",", -1);
        String field = switch (parts[0]) {
            case "name", "description", "saleNumber" -> searchField;
            case "createdAt" -> "created_at";
            case "updatedAt" -> "updated_at";
            case "effectiveDate", "dueDate", "periodStart" -> defaultOrder;
            default -> throw ApiError.bad("Campo de ordenação inválido.");
        };
        if (parts.length == 1) return "r." + field + " asc";
        if (parts.length != 2 || !parts[1].matches("(?i)asc|desc")) throw ApiError.bad("Ordenação inválida.");
        return "r." + field + " " + parts[1];
    }

    public record Filter(int page, int size, String q, String status, LocalDate startDate, LocalDate endDate,
                         String sort, UUID financialAccountId, UUID categoryId, String type, String kind) {
    }
}
