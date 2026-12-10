package com.andromeda.almach.finance;

import com.andromeda.almach.shared.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.andromeda.almach.finance.Ledger.*;

@Service
@Transactional
class FinanceService {
    static final String FEATURE = "FINANCIAL_CORE";
    private static final String BALANCE = """
            r.*, coalesce((select sum(m.amount_signed) from financial_movements m
            where m.tenant=r.tenant and m.workspace_id=r.workspace_id and m.financial_account_id=r.id),0) as balance
            """;

    private static final String ENTRY_VIEW = """
            r.*, (select a.name from financial_accounts a where a.id=r.financial_account_id) as financial_account_name,
                 (select c.name from categories c where c.id=r.category_id) as category_name
            """;

    private final Scope scope;
    private final SqlStore store;
    private final WorkspaceRecords records;
    private final Ledger ledger;
    private final Audit audit;
    private final Idempotency idempotency;

    FinanceService(Scope scope, SqlStore store, WorkspaceRecords records, Ledger ledger, Audit audit, Idempotency idempotency) {
        this.scope = scope;
        this.store = store;
        this.records = records;
        this.ledger = ledger;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    static void requireNonBlank(String value, String detail) {
        if (value != null && value.isBlank()) throw ApiError.bad(detail);
    }

    @Transactional(readOnly = true)
    Object list(String resource, WorkspaceRecords.Filter filter) {
        var context = scope.workspace("financial.read", FEATURE);
        return switch (resource) {
            case "financial-accounts" -> records.list(context, filter, ACCOUNTS, BALANCE, "name", "opening_date");
            case "financial-categories" -> records.list(context, filter, "financial_categories", "r.*", "name", null);
            case "categories" -> records.list(context, filter, CATEGORIES, "r.*", "name", null);
            case "transactions" -> records.list(context, filter, ENTRIES, ENTRY_VIEW, "description", "effective_date");
            case "transfers" -> records.list(context, filter, "transfers",
                    "r.*, (select t.description from financial_transactions t where t.id=r.transaction_id) as description",
                    "status", "effective_date");
            default -> throw ApiError.missing();
        };
    }

    @Transactional(readOnly = true)
    Map<String, Object> get(String resource, UUID id) {
        var context = scope.workspace("financial.read", FEATURE);
        return switch (resource) {
            case "financial-accounts" -> {
                var account = accountView(context, id);
                account.put("movements", store.rows("""
                        select m.*,t.description,t.effective_date from financial_movements m join financial_transactions t on t.id=m.transaction_id
                        where m.tenant=? and m.workspace_id=? and m.financial_account_id=? order by m.posted_at desc,m.id limit 50
                        """, context.tenant(), context.workspaceId(), id));
                yield account;
            }
            case "financial-categories", "categories" -> records.find(CATEGORIES, context, id, false);
            case "transactions" -> {
                var entry = store.require("select " + ENTRY_VIEW + " from financial_transactions r where r.tenant=? and r.workspace_id=? and r.id=?",
                        context.tenant(), context.workspaceId(), id);
                entry.put("movements", store.rows("""
                        select m.*,a.name as account_name from financial_movements m join financial_accounts a on a.id=m.financial_account_id
                        where m.tenant=? and m.workspace_id=? and m.transaction_id=? order by m.id
                        """, context.tenant(), context.workspaceId(), id));
                entry.put("audit", store.rows("""
                        select a.id,a.action,a.created_at,u.full_name as actor_name from audit_logs a left join users u on u.id=a.actor_user_id
                        where a.tenant=? and a.workspace_id=? and a.entity_type='TRANSACTION' and a.entity_id=?
                        order by a.created_at desc,a.id limit 50
                        """, context.tenant(), context.workspaceId(), id));
                yield entry;
            }
            case "transfers" -> records.find("transfers", context, id, false);
            default -> throw ApiError.missing();
        };
    }

    Map<String, Object> createAccount(FinanceRequests.Account input) {
        var context = scope.workspace("financial.write", FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        LocalDate date = input.openingDate() == null ? LocalDate.now(records.timezone(context)) : input.openingDate();
        ledger.checkDate(context, date);
        BigDecimal amount = input.initialBalance() == null ? BigDecimal.ZERO : Money.signed(input.initialBalance());
        var account = store.insert(ACCOUNTS, context, "name", input.name().strip(), "type", input.type(),
                "institution", input.institution(), "initial_balance", amount, "opening_date", date,
                "icon", blankToNull(input.icon()), "color", blankToNull(input.color()));
        UUID id = (UUID) account.get("id");
        if (amount.signum() != 0) {
            var entry = ledger.entry(context, "ADJUSTMENT", "Saldo inicial", amount, date, "CONFIRMED", id,
                    null, "OPENING", id, null);
            ledger.post(context, (UUID) entry.get("id"), id, amount, ledger.postingDate(context, date), "OPENING");
        }
        audit.record(context, "CREATE", "FINANCIAL_ACCOUNT", id);
        return accountView(context, id);
    }

    Map<String, Object> patchAccount(UUID id, FinanceRequests.AccountPatch input) {
        var context = scope.workspace("financial.write", FEATURE);
        records.find(ACCOUNTS, context, id, true);
        requireNonBlank(input.name(), "Nome obrigatório.");
        store.update("""
                update financial_accounts set name=coalesce(?,name),type=coalesce(?,type),institution=coalesce(?,institution),status=coalesce(?,status),
                    icon=case when cast(? as text) is null then icon else nullif(?, '') end,
                    color=case when cast(? as text) is null then color else nullif(?, '') end,updated_at=now()
                where tenant=? and workspace_id=? and id=?
                """, input.name(), input.type(), input.institution(), input.status(),
                input.icon(), input.icon(), input.color(), input.color(), context.tenant(), context.workspaceId(), id);
        audit.record(context, "UPDATE", "FINANCIAL_ACCOUNT", id);
        return accountView(context, id);
    }

    Map<String, Object> createCategory(FinanceRequests.Category input) {
        var context = scope.workspace("financial.write", FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        ledger.checkCategory(context, input.parentId(), input.kind());
        var category = store.insert(CATEGORIES, context, "name", input.name().strip(), "kind", input.kind(),
                "parent_id", input.parentId(), "description", input.description(), "icon", input.icon(), "color", input.color());
        audit.record(context, "CREATE", "FINANCIAL_CATEGORY", (UUID) category.get("id"));
        return category;
    }

    Map<String, Object> patchCategory(UUID id, FinanceRequests.CategoryPatch input) {
        var context = scope.workspace("financial.write", FEATURE);
        store.row("select pg_advisory_xact_lock(hashtextextended(?,0))", context.workspaceId() + ":categories");
        var category = records.find(CATEGORIES, context, id, true);
        requireNonBlank(input.name(), "Nome obrigatório.");
        String kind = (String) category.get("kind");
        if (input.kind() != null && !kind.equals(input.kind()))
            throw ApiError.conflict("O tipo da categoria é imutável.");
        ledger.checkCategory(context, input.parentId(), kind);
        if (input.parentId() != null && store.row("""
                with recursive ancestors(id,parent_id) as (
                    select id,parent_id from categories where tenant=? and workspace_id=? and id=?
                    union select c.id,c.parent_id from categories c join ancestors a on c.id=a.parent_id
                ) select id from ancestors where id=?
                """, context.tenant(), context.workspaceId(), input.parentId(), id) != null) {
            throw ApiError.invalid("A categoria pai criaria um ciclo.");
        }
        var result = store.require("""
                update categories set name=coalesce(?,name),parent_id=coalesce(?,parent_id),
                    status=coalesce(?,status), description=coalesce(?,description),
                    icon=case when cast(? as text) is null then icon else nullif(?, '') end,
                    color=case when cast(? as text) is null then color else nullif(?, '') end, updated_at=now()
                where tenant=? and workspace_id=? and id=? returning *
                """, input.name(), input.parentId(), input.status(), input.description(),
                input.icon(), input.icon(), input.color(), input.color(), context.tenant(), context.workspaceId(), id);
        audit.record(context, "UPDATE", "FINANCIAL_CATEGORY", id);
        return result;
    }

    Map<String, Object> createEntry(FinanceRequests.Entry input, String key) {
        String status = input.status() == null ? "SCHEDULED" : input.status();
        var context = scope.workspace(status.equals("CONFIRMED") ? "transactions.confirm" : "financial.write", FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        return idempotency.apply(context, "transaction:create", key, input, () -> createEntry(context, input, status));
    }

    private Map<String, Object> createEntry(Scope.Context context, FinanceRequests.Entry input, String status) {
        boolean adjustment = input.type().equals("ADJUSTMENT");
        BigDecimal amount = adjustment ? Money.signed(input.amount()) : Money.amount(input.amount(), false);
        if (adjustment && (amount.signum() == 0 || !status.equals("CONFIRMED"))) {
            throw ApiError.invalid("Ajustes devem ter valor diferente de zero e ser confirmados imediatamente.");
        }
        ledger.checkAccount(context, input.financialAccountId(), input.effectiveDate(), status.equals("CONFIRMED"));
        ledger.checkCategory(context, input.categoryId(), input.type());
        var result = ledger.entry(context, input.type(), input.description().strip(), amount, input.effectiveDate(),
                status, input.financialAccountId(), input.categoryId(), null, null, null);
        UUID id = (UUID) result.get("id");
        if (status.equals("CONFIRMED")) {
            ledger.checkDate(context, input.effectiveDate());
            ledger.post(context, id, input.financialAccountId(), input.type().equals("EXPENSE") ? amount.negate() : amount,
                    ledger.postingDate(context, input.effectiveDate()), input.type());
        }
        audit.record(context, "CREATE", "TRANSACTION", id);
        return result;
    }

    Map<String, Object> patchEntry(UUID id, FinanceRequests.EntryPatch input) {
        var context = scope.workspace("financial.write", FEATURE);
        var entry = records.find(ENTRIES, context, id, true);
        requirePending(entry);
        if ("SCHEDULED".equals(entry.get("status")) && "DRAFT".equals(input.status())) {
            throw ApiError.conflict("Um lançamento programado não pode voltar a rascunho.");
        }
        requireNonBlank(input.description(), "Descrição obrigatória.");
        UUID account = input.financialAccountId() == null ? (UUID) entry.get("financialAccountId") : input.financialAccountId();
        LocalDate date = input.effectiveDate() == null ? (LocalDate) entry.get("effectiveDate") : input.effectiveDate();
        ledger.checkAccount(context, account, date, false);
        ledger.checkCategory(context, input.categoryId(), (String) entry.get("type"));
        var updated = store.require("""
                        update financial_transactions set financial_account_id=?,effective_date=?,category_id=coalesce(?,category_id),
                            description=coalesce(?,description),amount=coalesce(?,amount),status=coalesce(?,status),updated_at=now()
                        where tenant=? and workspace_id=? and id=? returning *
                        """, account, date, input.categoryId(), input.description(),
                input.amount() == null ? null : Money.amount(input.amount(), false), input.status(),
                context.tenant(), context.workspaceId(), id);
        audit.record(context, "UPDATE", "TRANSACTION", id);
        return updated;
    }

    Map<String, Object> entryCommand(UUID id, String action, FinanceRequests.Reverse input, String key) {
        String permission = switch (action) {
            case "confirm" -> "transactions.confirm";
            case "reverse" -> "transactions.reverse";
            case "cancel" -> "financial.write";
            default -> throw ApiError.missing();
        };
        var context = scope.workspace(permission, FEATURE);
        return idempotency.apply(context, "transaction:" + action + ":" + id, key, input, () -> {
            if (action.equals("reverse")) return ledger.reverse(context, id, input, false);
            var entry = records.find(ENTRIES, context, id, true);
            requirePending(entry);
            String next = "CANCELED";
            if (action.equals("confirm")) {
                UUID account = (UUID) entry.get("financialAccountId");
                LocalDate date = (LocalDate) entry.get("effectiveDate");
                String kind = (String) entry.get("type");
                BigDecimal amount = SqlStore.decimal(entry, "amount");
                ledger.checkAccount(context, account, date, true);
                ledger.checkCategory(context, (UUID) entry.get("categoryId"), kind);
                ledger.checkDate(context, date);
                ledger.post(context, id, account, kind.equals("EXPENSE") ? amount.negate() : amount,
                        ledger.postingDate(context, date), kind);
                next = "CONFIRMED";
            }
            var result = store.require("update financial_transactions set status=?,updated_at=now() where tenant=? and workspace_id=? and id=? returning *",
                    next, context.tenant(), context.workspaceId(), id);
            audit.record(context, action.toUpperCase(java.util.Locale.ROOT), "TRANSACTION", id);
            return result;
        });
    }

    Map<String, Object> transfer(FinanceRequests.Transfer input, String key) {
        var context = scope.workspace("transfers.create", FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        return idempotency.apply(context, "transfer:create", key, input, () -> {
            UUID origin = input.sourceAccountId();
            UUID destination = input.destinationAccountId();
            if (origin.equals(destination)) throw ApiError.invalid("Selecione duas contas financeiras diferentes.");
            for (UUID account : List.of(origin, destination).stream().sorted().toList()) {
                ledger.checkAccount(context, account, input.effectiveDate(), true);
            }
            ledger.checkDate(context, input.effectiveDate());
            BigDecimal amount = Money.amount(input.amount(), false);
            String description = input.description() == null || input.description().isBlank() ? "Transferência interna" : input.description().strip();
            var entry = ledger.entry(context, "TRANSFER", description, amount, input.effectiveDate(),
                    "CONFIRMED", null, null, "TRANSFER", null, null);
            UUID transaction = (UUID) entry.get("id");
            var date = ledger.postingDate(context, input.effectiveDate());
            ledger.post(context, transaction, origin, amount.negate(), date, "TRANSFER");
            ledger.post(context, transaction, destination, amount, date, "TRANSFER");
            var result = store.insert("transfers", context, "transaction_id", transaction, "source_account_id", origin,
                    "destination_account_id", destination, "amount", amount, "effective_date", input.effectiveDate());
            audit.record(context, "CREATE", "TRANSFER", (UUID) result.get("id"));
            result.put("description", description);
            return result;
        });
    }

    private Map<String, Object> accountView(Scope.Context context, UUID id) {
        return store.require("select " + BALANCE + " from financial_accounts r where r.tenant=? and r.workspace_id=? and r.id=?",
                context.tenant(), context.workspaceId(), id);
    }

    private void requirePending(Map<String, Object> entry) {
        if (!List.of("DRAFT", "SCHEDULED").contains(entry.get("status"))) {
            throw ApiError.conflict("Somente lançamentos pendentes podem mudar de estado.");
        }
    }
    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

}
