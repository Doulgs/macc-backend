package com.andromeda.almach.finance;

import com.andromeda.almach.shared.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/** Puts the money received at the counter in the financial accounts, inside the transaction of the sale. */
@Service
@Transactional
public class SaleReceipts {
    static final List<String> METHODS = List.of("CASH", "PIX", "DEBIT_CARD", "CREDIT_CARD", "OTHER");
    private final SqlStore store;
    private final Scope scope;
    private final WorkspaceRecords records;
    private final Ledger ledger;
    private final Audit audit;

    SaleReceipts(SqlStore store, Scope scope, WorkspaceRecords records, Ledger ledger, Audit audit) {
        this.store = store;
        this.scope = scope;
        this.records = records;
        this.ledger = ledger;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    Map<String, Object> read() {
        return response(settings(scope.workspace("financial.read", FinanceService.FEATURE)));
    }

    Map<String, Object> save(FinanceRequests.SalePaymentAccounts input) {
        var context = scope.workspace("financial.write", FinanceService.FEATURE);
        var methods = new HashSet<String>();
        for (var choice : input.accounts()) {
            if (!methods.add(choice.method())) throw ApiError.bad("Forma de pagamento informada mais de uma vez.");
            if (choice.financialAccountId() != null)
                ledger.checkAccount(context, choice.financialAccountId(), LocalDate.now(records.timezone(context)), false);
            store.update("""
                    insert into sale_payment_accounts (tenant,tenant_owner,workspace_id,method,financial_account_id)
                    values (?,?,?,?,?) on conflict (tenant,workspace_id,method)
                    do update set financial_account_id=excluded.financial_account_id,updated_at=now()
                    """, context.tenant(), context.owner(), context.workspaceId(), choice.method(), choice.financialAccountId());
        }
        audit.record(context, "UPDATE", "SALE_PAYMENT_ACCOUNTS", context.workspaceId());
        return response(settings(context));
    }

    private static Map<String, Object> response(Map<String, UUID> settings) {
        return Map.of("accounts", settings.entrySet().stream().map(entry -> {
            var row = new LinkedHashMap<String, Object>();
            row.put("method", entry.getKey());
            row.put("financialAccountId", entry.getValue());
            return row;
        }).toList());
    }

    /** Destination of each method. A method without a destination stays as a receivable. */
    public Map<String, UUID> accounts(Scope.Context context) {
        var result = new HashMap<String, UUID>();
        if (!scope.features(context).contains(FinanceService.FEATURE)) return result;
        settings(context).forEach((method, account) -> {
            if (account != null) result.put(method, account);
        });
        return result;
    }

    /** Every method with its account, or null when the amount stays as a receivable. */
    Map<String, UUID> settings(Scope.Context context) {
        var accounts = store.rows("""
                select id,type from financial_accounts
                where tenant=? and workspace_id=? and status='ACTIVE' and opening_date<=?
                order by created_at,id
                """, context.tenant(), context.workspaceId(), LocalDate.now(records.timezone(context)));
        UUID cash = first(accounts, Set.of("CASH"));
        UUID bank = first(accounts, Set.of("BANK", "CHECKING"));
        var result = new LinkedHashMap<String, UUID>();
        for (String method : METHODS) {
            result.put(method, switch (method) {
                case "CASH" -> cash;
                case "CREDIT_CARD" -> null;
                default -> bank;
            });
        }
        for (var row : store.rows("select method,financial_account_id from sale_payment_accounts where tenant=? and workspace_id=?",
                context.tenant(), context.workspaceId())) {
            UUID chosen = (UUID) row.get("financialAccountId");
            boolean usable = accounts.stream().anyMatch(account -> account.get("id").equals(chosen));
            // An archived account cannot receive money, so the amount waits as a receivable.
            result.put((String) row.get("method"), usable ? chosen : null);
        }
        return result;
    }

    private static UUID first(List<Map<String, Object>> accounts, Set<String> types) {
        return accounts.stream().filter(account -> types.contains(account.get("type")))
                .map(account -> (UUID) account.get("id")).findFirst().orElse(null);
    }

    /** Locks the accounts in one order, so two sales with the same accounts cannot wait for each other. */
    public void lock(Scope.Context context, Collection<UUID> accounts) {
        LocalDate today = LocalDate.now(records.timezone(context));
        accounts.stream().distinct().sorted(Comparator.comparing(UUID::toString))
                .forEach(account -> ledger.checkAccount(context, account, today, true));
    }

    public void settle(Scope.Context context, Map<String, Object> receivable, UUID account) {
        UUID id = (UUID) receivable.get("id");
        BigDecimal amount = SqlStore.decimal(receivable, "originalAmount");
        Instant now = Instant.now();
        UUID payment = store.scalar("select uuidv7()", UUID.class);
        var entry = ledger.entry(context, "INCOME", receivable.get("description").toString(), amount,
                now.atZone(records.timezone(context)).toLocalDate(), "CONFIRMED", account, null, "PAYMENT", payment, null);
        UUID transaction = (UUID) entry.get("id");
        ledger.post(context, transaction, account, amount, now, "INCOME");
        store.insert("payments", context, "id", payment, "receivable_id", id, "financial_account_id", account,
                "amount", amount, "paid_at", now, "transaction_id", transaction, "origin", "SALE");
        store.update("""
                update receivables set outstanding_amount=0,status='PAID',updated_at=now()
                where tenant=? and workspace_id=? and id=?
                """, context.tenant(), context.workspaceId(), id);
        audit.record(context, "CREATE", "PAYMENT", payment);
    }

    /** Gives back what the confirmation received. Payments registered by a person are left for them to reverse. */
    public void reverse(Scope.Context context, UUID sale) {
        var payments = store.rows("""
                select p.id,p.transaction_id,p.receivable_id,p.amount from payments p
                join receivables r on r.id=p.receivable_id
                where p.tenant=? and p.workspace_id=? and r.sale_id=? and p.origin='SALE' and p.status='CONFIRMED'
                order by p.id for update of p
                """, context.tenant(), context.workspaceId(), sale);
        for (var payment : payments) {
            ledger.reverse(context, (UUID) payment.get("transactionId"),
                    new FinanceRequests.Reverse("Cancelamento de venda", null), true);
            store.update("update payments set status='REVERSED',updated_at=now() where tenant=? and workspace_id=? and id=?",
                    context.tenant(), context.workspaceId(), payment.get("id"));
            store.update("""
                    update receivables set outstanding_amount=outstanding_amount+?,updated_at=now(),
                        status=case when outstanding_amount+?=original_amount then 'OPEN' else 'PARTIAL' end
                    where tenant=? and workspace_id=? and id=?
                    """, SqlStore.decimal(payment, "amount"), SqlStore.decimal(payment, "amount"),
                    context.tenant(), context.workspaceId(), payment.get("receivableId"));
            audit.record(context, "REVERSE", "PAYMENT", (UUID) payment.get("id"));
        }
    }
}
