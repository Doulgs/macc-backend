package com.andromeda.almach.budgeting;

import com.andromeda.almach.shared.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional
class BudgetService {
    private static final String FEATURE = "BUDGETS";

    private final Scope scope;
    private final SqlStore store;
    private final WorkspaceRecords records;
    private final Audit audit;

    BudgetService(Scope scope, SqlStore store, WorkspaceRecords records, Audit audit) {
        this.scope = scope;
        this.store = store;
        this.records = records;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    Object list(WorkspaceRecords.Filter filter) {
        return records.list(scope.workspace("budget.read", FEATURE), filter, "budgets", "r.*", "name", "period_start");
    }

    @Transactional(readOnly = true)
    Object get(UUID id) {
        var context = scope.workspace("budget.read", FEATURE);
        return detail(context, records.find("budgets", context, id, false));
    }

    Map<String, Object> create(BudgetController.Write input) {
        var context = scope.workspace("budget.write", FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        period(input);
        var budget = store.insert("budgets", context, "name", input.name().strip(),
                "period_start", input.periodStart(), "period_end", input.periodEnd());
        UUID id = (UUID) budget.get("id");
        createLines(context, id, input.lines());
        audit.record(context, "CREATE", "BUDGET", id);
        return detail(context, budget);
    }

    Map<String, Object> patch(UUID id, BudgetController.Write input) {
        var context = scope.workspace("budget.write", FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        period(input);
        var budget = records.find("budgets", context, id, true);
        verifyVersion(budget, input.version(), true);
        if (!List.of("DRAFT", "REJECTED").contains(budget.get("status"))) {
            throw ApiError.conflict("Somente rascunhos e orçamentos rejeitados podem ser editados.");
        }
        var updated = store.require("""
                update budgets set name=?,period_start=?,period_end=?,version=version+1,updated_at=now()
                where tenant=? and workspace_id=? and id=? and version=? returning *
                """, input.name().strip(), input.periodStart(), input.periodEnd(), context.tenant(), context.workspaceId(), id, input.version());
        store.update("delete from budget_lines where tenant=? and workspace_id=? and budget_id=?",
                context.tenant(), context.workspaceId(), id);
        createLines(context, id, input.lines());
        audit.record(context, "UPDATE", "BUDGET", id);
        return detail(context, updated);
    }

    Map<String, Object> command(UUID id, String action, BudgetController.Command input) {
        var context = scope.workspace(action.equals("submit") ? "budget.submit" : "budget.approve", FEATURE);
        var budget = records.find("budgets", context, id, true);
        verifyVersion(budget, input == null ? null : input.version(), false);
        String state = (String) budget.get("status");
        String next = switch (action) {
            case "submit" -> transition(state, "SUBMITTED", "DRAFT", "REJECTED");
            case "approve" -> transition(state, "APPROVED", "SUBMITTED");
            case "reject" -> transition(state, "REJECTED", "SUBMITTED");
            case "activate" -> transition(state, "ACTIVE", "APPROVED");
            case "close" -> transition(state, "CLOSED", "ACTIVE");
            case "archive" -> transition(state, "ARCHIVED", "CLOSED", "REJECTED");
            default -> throw ApiError.missing();
        };
        String comment = input == null ? null : input.comment();
        if (next.equals("REJECTED") && (comment == null || comment.isBlank()))
            throw ApiError.bad("Informe a justificativa.");
        if (List.of("APPROVED", "REJECTED").contains(next)) {
            store.insert("budget_approvals", context, "budget_id", id, "user_id", context.userId(),
                    "decision", next, "comment", comment);
        }
        var updated = store.require("""
                update budgets set status=?,version=version+1,updated_at=now(),
                    submitted_by=case when ?='SUBMITTED' then ? else submitted_by end,
                    approved_by=case when ?='APPROVED' then ? else approved_by end,
                    approved_at=case when ?='APPROVED' then now() else approved_at end
                where tenant=? and workspace_id=? and id=? returning *
                """, next, next, context.userId(), next, context.userId(), next, context.tenant(), context.workspaceId(), id);
        audit.record(context, action.toUpperCase(java.util.Locale.ROOT), "BUDGET", id);
        return detail(context, updated);
    }

    private void createLines(Scope.Context context, UUID budget, List<BudgetController.Line> input) {
        var categories = new HashSet<UUID>();
        for (var line : input) {
            if (!categories.add(line.categoryId())) {
                throw ApiError.invalid(line.categoryId() == null
                        ? "Só é permitido um limite para despesas sem categoria."
                        : "A categoria está repetida no orçamento.");
            }
            if (line.categoryId() != null) {
                var category = records.active("categories", context, line.categoryId());
                if (!"EXPENSE".equals(category.get("kind")))
                    throw ApiError.invalid("Orçamentos exigem categorias de despesa.");
            }
            BigDecimal threshold = line.alertPercentage() == null ? new BigDecimal("80") : Money.amount(line.alertPercentage(), true);
            if (threshold.compareTo(new BigDecimal("100")) > 0)
                throw ApiError.invalid("Alerta deve estar entre 0% e 100%.");
            store.insert("budget_lines", context, "budget_id", budget, "category_id", line.categoryId(),
                    "limit_amount", Money.amount(line.limitAmount(), true), "alert_percentage", threshold, "notes", line.notes());
        }
    }

    private Map<String, Object> detail(Scope.Context context, Map<String, Object> budget) {
        var lines = store.rows("""
                        with realized as (
                            select coalesce(original.category_id,t.category_id) as category_id, -sum(m.amount_signed) as actual
                            from financial_movements m join financial_transactions t on t.id=m.transaction_id
                            left join financial_transactions original on original.id=t.reversed_transaction_id
                            where m.tenant=? and m.workspace_id=? and coalesce(original.type,t.type)='EXPENSE'
                                and t.effective_date between ? and ?
                            group by coalesce(original.category_id,t.category_id)
                        )
                        select b.*,coalesce(c.name,'Despesas sem categoria') as category_name,coalesce(r.actual,0) as realized_amount
                        from budget_lines b left join categories c on c.id=b.category_id
                        left join realized r on r.category_id is not distinct from b.category_id
                        where b.tenant=? and b.workspace_id=? and b.budget_id=? order by c.name,b.id
                        """, context.tenant(), context.workspaceId(), budget.get("periodStart"), budget.get("periodEnd"),
                context.tenant(), context.workspaceId(), budget.get("id"));
        BigDecimal totalLimit = BigDecimal.ZERO;
        BigDecimal totalRealized = BigDecimal.ZERO;
        for (var line : lines) {
            BigDecimal limit = SqlStore.decimal(line, "limitAmount");
            BigDecimal actual = SqlStore.decimal(line, "realizedAmount");
            totalLimit = totalLimit.add(limit);
            totalRealized = totalRealized.add(actual);
            BigDecimal percentage = limit.signum() == 0 ? null : actual.movePointRight(2).divide(limit, 2, RoundingMode.HALF_UP);
            line.put("realized", actual.toPlainString());
            line.put("remainingAmount", limit.subtract(actual).toPlainString());
            line.put("usedPercentage", percentage == null ? null : percentage.toPlainString());
            line.put("alert", actual.signum() > 0 && (percentage == null
                    || percentage.compareTo(SqlStore.decimal(line, "alertPercentage")) >= 0));
        }
        budget.put("lines", lines);
        budget.put("totalLimit", totalLimit.toPlainString());
        budget.put("totalRealized", totalRealized.toPlainString());
        budget.put("totalRemaining", totalLimit.subtract(totalRealized).toPlainString());
        budget.put("approvals", store.rows("""
                select a.id,a.user_id,u.full_name as actor_name,a.decision,a.comment,a.decided_at
                from budget_approvals a join users u on u.id=a.user_id
                where a.tenant=? and a.workspace_id=? and a.budget_id=? order by a.decided_at,a.id
                """, context.tenant(), context.workspaceId(), budget.get("id")));
        return budget;
    }

    private void verifyVersion(Map<String, Object> budget, Integer version, boolean required) {
        if (version == null && required) throw ApiError.bad("Informe a versão do orçamento.");
        if (version != null && !version.equals(budget.get("version"))) {
            throw ApiError.conflict("O orçamento mudou. Atualize a página antes de continuar.");
        }
    }

    private void period(BudgetController.Write input) {
        LocalDate from = input.periodStart();
        LocalDate until = input.periodEnd();
        if (until.isBefore(from) || from.getYear() < 1900 || until.getYear() > 2200)
            throw ApiError.bad("Período inválido.");
    }

    private String transition(String current, String target, String... allowed) {
        if (!List.of(allowed).contains(current)) throw ApiError.conflict("A ação não está disponível no estado atual.");
        return target;
    }
}
