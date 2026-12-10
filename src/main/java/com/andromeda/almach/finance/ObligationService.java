package com.andromeda.almach.finance;

import com.andromeda.almach.shared.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional
class ObligationService {
    private final SqlStore store;
    private final Scope scope;
    private final WorkspaceRecords records;
    private final Ledger ledger;
    private final Idempotency idempotency;
    private final Audit audit;

    ObligationService(SqlStore store, Scope scope, WorkspaceRecords records, Ledger ledger, Idempotency idempotency, Audit audit) {
        this.store = store;
        this.scope = scope;
        this.records = records;
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    Object list(String table, WorkspaceRecords.Filter filter) {
        var context = scope.workspace("financial.read", FinanceService.FEATURE);
        return records.list(context, filter, table, "r.*", "description", "due_date");
    }

    @Transactional(readOnly = true)
    Map<String, Object> get(String table, UUID id) {
        var context = scope.workspace("financial.read", FinanceService.FEATURE);
        var obligation = records.find(table, context, id, false);
        obligation.put("payments", payments(context, table, id));
        return obligation;
    }

    private List<Map<String, Object>> payments(Scope.Context context, String table, UUID id) {
        return store.rows("select * from payments where tenant=? and workspace_id=? and " + paymentColumn(table)
                + "=? order by paid_at desc,id", context.tenant(), context.workspaceId(), id);
    }

    Map<String, Object> create(String table, FinanceRequests.Obligation input) {
        var context = scope.workspace("financial.write", FinanceService.FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        boolean receive = table.equals("receivables");
        BigDecimal amount = Money.amount(input.originalAmount() == null ? input.amount() : input.originalAmount(), false);
        if (receive && input.customerId() != null) records.active("customers", context, input.customerId());
        ledger.checkCategory(context, input.categoryId(), receive ? "INCOME" : "EXPENSE");
        var obligation = store.insert(table, context,
                receive ? "customer_id" : "supplier_name", receive ? input.customerId() : input.supplierName(),
                "description", input.description().strip(), "original_amount", amount, "outstanding_amount", amount,
                "due_date", input.dueDate(), "category_id", input.categoryId());
        audit.record(context, "CREATE", entity(table), (UUID) obligation.get("id"));
        return obligation;
    }

    Map<String, Object> patch(String table, UUID id, FinanceRequests.ObligationPatch input) {
        var context = scope.workspace("financial.write", FinanceService.FEATURE);
        var row = records.find(table, context, id, true);
        if (!"OPEN".equals(row.get("status")) || row.get("saleId") != null) {
            throw ApiError.conflict("Somente obrigações em aberto e avulsas podem ser editadas.");
        }
        boolean receive = table.equals("receivables");
        if (receive && input.customerId() != null) records.active("customers", context, input.customerId());
        ledger.checkCategory(context, input.categoryId(), receive ? "INCOME" : "EXPENSE");
        FinanceService.requireNonBlank(input.description(), "Descrição obrigatória.");
        String field = receive ? "customer_id" : "supplier_name";
        var updated = store.require("update " + table + " set " + field + "=coalesce(?," + field + "),"
                        + "description=coalesce(?,description),due_date=coalesce(?,due_date),category_id=coalesce(?,category_id),updated_at=now()"
                        + " where tenant=? and workspace_id=? and id=? returning *",
                receive ? input.customerId() : input.supplierName(), input.description(), input.dueDate(), input.categoryId(),
                context.tenant(), context.workspaceId(), id);
        audit.record(context, "UPDATE", entity(table), id);
        return updated;
    }

    Map<String, Object> cancel(String table, UUID id) {
        var context = scope.workspace("financial.write", FinanceService.FEATURE);
        var obligation = records.find(table, context, id, true);
        if (!"OPEN".equals(obligation.get("status")) || obligation.get("saleId") != null) {
            throw ApiError.conflict("Somente obrigações avulsas sem baixas podem ser canceladas.");
        }
        var result = setOutstanding(table, id, context, BigDecimal.ZERO, "CANCELED");
        audit.record(context, "CANCEL", entity(table), id);
        return result;
    }

    Map<String, Object> pay(String table, UUID id, FinanceRequests.Payment input, String key) {
        var context = scope.workspace("financial.write", FinanceService.FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        return idempotency.apply(context, table + ":" + id + ":payment", key, input, () -> {
            var obligation = records.find(table, context, id, true);
            if (!List.of("OPEN", "PARTIAL").contains(obligation.get("status"))) {
                throw ApiError.conflict("A obrigação não possui saldo em aberto.");
            }
            BigDecimal amount = Money.amount(input.amount(), false);
            BigDecimal outstanding = SqlStore.decimal(obligation, "outstandingAmount").subtract(amount);
            if (outstanding.signum() < 0) throw ApiError.invalid("Valor excede o saldo em aberto.");
            boolean receive = table.equals("receivables");
            String kind = receive ? "INCOME" : "EXPENSE";
            Instant paid = paidAt(context, input.paidAt());
            LocalDate effective = paid.atZone(records.timezone(context)).toLocalDate();
            ledger.checkAccount(context, input.financialAccountId(), effective, true);
            ledger.checkDate(context, effective);
            UUID paymentId = store.scalar("select uuidv7()", UUID.class);
            var entry = ledger.entry(context, kind, obligation.get("description").toString(), amount, effective,
                    "CONFIRMED", input.financialAccountId(), (UUID) obligation.get("categoryId"), "PAYMENT", paymentId, null);
            UUID transactionId = (UUID) entry.get("id");
            ledger.post(context, transactionId, input.financialAccountId(), receive ? amount : amount.negate(), paid, kind);
            var payment = store.insert("payments", context, "id", paymentId, paymentColumn(table), id,
                    "financial_account_id", input.financialAccountId(), "amount", amount, "paid_at", paid, "transaction_id", transactionId);
            setOutstanding(table, id, context, outstanding, outstanding.signum() == 0 ? "PAID" : "PARTIAL");
            audit.record(context, "CREATE", "PAYMENT", paymentId);
            return payment;
        });
    }

    Map<String, Object> reverse(UUID id, FinanceRequests.Reverse input, String key) {
        var context = scope.workspace("transactions.reverse", FinanceService.FEATURE);
        return idempotency.apply(context, "payment:" + id + ":reverse", key, input, () -> {
            var payment = records.find("payments", context, id, true);
            if (!"CONFIRMED".equals(payment.get("status"))) throw ApiError.conflict("A baixa já foi estornada.");
            boolean receive = payment.get("receivableId") != null;
            String table = receive ? "receivables" : "payables";
            UUID obligationId = (UUID) payment.get(receive ? "receivableId" : "payableId");
            var obligation = records.find(table, context, obligationId, true);
            ledger.reverse(context, (UUID) payment.get("transactionId"), input, true);
            BigDecimal updated = SqlStore.decimal(obligation, "outstandingAmount").add(SqlStore.decimal(payment, "amount"));
            setOutstanding(table, obligationId, context, updated,
                    updated.compareTo(SqlStore.decimal(obligation, "originalAmount")) == 0 ? "OPEN" : "PARTIAL");
            audit.record(context, "REVERSE", "PAYMENT", id);
            return store.require("update payments set status='REVERSED',updated_at=now() where tenant=? and workspace_id=? and id=? returning *",
                    context.tenant(), context.workspaceId(), id);
        });
    }

    private Map<String, Object> setOutstanding(String table, UUID id, Scope.Context context, BigDecimal outstanding, String status) {
        return store.require("update " + table + " set outstanding_amount=?,status=?,updated_at=now()"
                        + " where tenant=? and workspace_id=? and id=? returning *",
                outstanding, status, context.tenant(), context.workspaceId(), id);
    }

    private Instant paidAt(Scope.Context context, String input) {
        if (input == null || input.isBlank()) return Instant.now();
        try {
            if (input.length() == 10) return ledger.postingDate(context, LocalDate.parse(input));
            Instant time = Instant.parse(input);
            if (time.isAfter(Instant.now())) throw ApiError.invalid("A data de pagamento não pode estar no futuro.");
            return time;
        } catch (DateTimeParseException error) {
            throw ApiError.bad("Data de pagamento inválida.");
        }
    }

    private String entity(String table) {
        return table.equals("receivables") ? "RECEIVABLE" : "PAYABLE";
    }

    private String paymentColumn(String table) {
        return table.equals("receivables") ? "receivable_id" : "payable_id";
    }
}
