package com.andromeda.almach.finance;

import com.andromeda.almach.shared.*;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

@Component
class Ledger {
    static final String ACCOUNTS = "financial_accounts";
    static final String CATEGORIES = "financial_categories";
    static final String ENTRIES = "financial_transactions";

    private final SqlStore store;
    private final WorkspaceRecords records;
    private final Audit audit;

    Ledger(SqlStore store, WorkspaceRecords records, Audit audit) {
        this.store = store;
        this.records = records;
        this.audit = audit;
    }

    Map<String, Object> entry(Scope.Context context, String type, String description, BigDecimal amount,
                              LocalDate date, String status, UUID accountId, UUID categoryId, String reference, UUID referenceId,
                              UUID reversedId) {
        return store.insert(ENTRIES, context, "type", type, "description", description, "amount", amount.abs(),
                "effective_date", date, "status", status, "financial_account_id", accountId, "category_id", categoryId,
                "reference_type", reference, "reference_id", referenceId, "reversed_transaction_id", reversedId);
    }

    void post(Scope.Context context, UUID transaction, UUID account, BigDecimal amount, Instant date, String kind) {
        store.insert("financial_movements", context, "transaction_id", transaction, "financial_account_id", account,
                "amount_signed", amount, "posted_at", date, "movement_type", kind);
    }

    Instant postingDate(Scope.Context context, LocalDate date) {
        return date.atStartOfDay(records.timezone(context)).toInstant();
    }

    void checkDate(Scope.Context context, LocalDate date) {
        if (date.isAfter(LocalDate.now(records.timezone(context)))) {
            throw ApiError.invalid("A data efetiva não pode estar no futuro ao confirmar.");
        }
    }

    void checkAccount(Scope.Context context, UUID accountId, LocalDate date, boolean lock) {
        var account = records.find(ACCOUNTS, context, accountId, lock);
        if (!"ACTIVE".equals(account.get("status"))) throw ApiError.conflict("A conta financeira está arquivada.");
        if (date.isBefore((LocalDate) account.get("openingDate"))) {
            throw ApiError.invalid("A data efetiva é anterior à abertura da conta financeira.");
        }
    }

    void checkCategory(Scope.Context context, UUID categoryId, String kind) {
        if (categoryId == null) return;
        var category = records.active(CATEGORIES, context, categoryId);
        if (!kind.equals(category.get("kind"))) throw ApiError.invalid("Categoria incompatível com o lançamento.");
    }

    Map<String, Object> reverse(Scope.Context context, UUID id, FinanceRequests.Reverse input, boolean payment) {
        var original = records.find(ENTRIES, context, id, true);
        if (!"CONFIRMED".equals(original.get("status")) || original.get("reversedTransactionId") != null) {
            throw ApiError.conflict("Somente uma transação confirmada pode ser estornada.");
        }
        if ("OPENING".equals(original.get("referenceType")))
            throw ApiError.conflict("Use um ajuste para corrigir o saldo inicial.");
        if ("PAYMENT".equals(original.get("referenceType")) && !payment)
            throw ApiError.conflict("Estorne a baixa da obrigação.");
        LocalDate date = input == null || input.effectiveDate() == null ? LocalDate.now(records.timezone(context)) : input.effectiveDate();
        if (date.isBefore((LocalDate) original.get("effectiveDate"))) {
            throw ApiError.invalid("O estorno não pode ser anterior ao lançamento.");
        }
        checkDate(context, date);
        String reason = input == null ? null : input.reason();
        if (reason == null || reason.isBlank()) reason = "Estorno";
        var reversed = entry(context, "ADJUSTMENT", reason.strip(), SqlStore.decimal(original, "amount"),
                date, "CONFIRMED", (UUID) original.get("financialAccountId"), (UUID) original.get("categoryId"),
                "REVERSAL", id, id);
        UUID reverseId = (UUID) reversed.get("id");
        for (var movement : store.rows("""
                select financial_account_id,amount_signed from financial_movements
                where tenant=? and workspace_id=? and transaction_id=? order by financial_account_id
                """, context.tenant(), context.workspaceId(), id)) {
            post(context, reverseId, (UUID) movement.get("financialAccountId"),
                    SqlStore.decimal(movement, "amountSigned").negate(), postingDate(context, date), "REVERSAL");
        }
        store.update("update financial_transactions set status='REVERSED',updated_at=now() where tenant=? and workspace_id=? and id=?",
                context.tenant(), context.workspaceId(), id);
        if ("TRANSFER".equals(original.get("type"))) {
            store.update("update transfers set status='REVERSED',updated_at=now() where tenant=? and workspace_id=? and transaction_id=?",
                    context.tenant(), context.workspaceId(), id);
        }
        audit.record(context, "REVERSE", "TRANSACTION", id);
        return reversed;
    }
}
