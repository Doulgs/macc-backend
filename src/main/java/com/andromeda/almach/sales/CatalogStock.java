package com.andromeda.almach.sales;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Audit;
import com.andromeda.almach.shared.Idempotency;
import com.andromeda.almach.shared.Money;
import com.andromeda.almach.shared.PageResponse;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import com.andromeda.almach.shared.WorkspaceRecords;
import jakarta.validation.constraints.NotBlank;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional
public class CatalogStock {
    private final Scope scope;
    private final SqlStore store;
    private final WorkspaceRecords records;
    private final Idempotency idempotency;
    private final Audit audit;

    CatalogStock(Scope scope, SqlStore store, WorkspaceRecords records, Idempotency idempotency, Audit audit) {
        this.scope = scope;
        this.store = store;
        this.records = records;
        this.idempotency = idempotency;
        this.audit = audit;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    StockPage list(UUID productId, int page, int size) {
        long offset = PageResponse.offset(page, size);
        var context = scope.workspace("catalog.read", "SALES");
        requireProduct(context, productId, false);
        var totals = store.require("""
                select count(*) as total_items,
                       count(*) filter (where remaining_quantity > 0) as lots_with_balance,
                       coalesce(sum(remaining_quantity), 0) as balance,
                       coalesce(sum(remaining_quantity * unit_cost), 0) as stock_value
                from catalog_stock_entries where tenant=? and workspace_id=? and catalog_item_id=?
                """, context.tenant(), context.workspaceId(), productId);
        var items = store.rows("select " + ENTRY_COLUMNS + ", " + ENTRY_EDITABLE + " as editable"
                + ENTRY_SCOPE + FIFO_ORDER + " limit ? offset ?",
                context.tenant(), context.workspaceId(), productId, size, offset);
        var latestEntry = store.row(ENTRIES_SQL + LATEST_ENTRY_ORDER + " limit 1",
                context.tenant(), context.workspaceId(), productId);
        var nextEntry = store.row(AVAILABLE_ENTRIES_SQL + " limit 1",
                context.tenant(), context.workspaceId(), productId);
        return new StockPage(PageResponse.of(items, page, size, ((Number) totals.get("totalItems")).longValue()),
                totals.get("balance").toString(), totals.get("stockValue").toString(),
                ((Number) totals.get("lotsWithBalance")).longValue(), latestEntry, nextEntry);
    }

    record StockPage(PageResponse<Map<String, Object>> entries, String balance, String stockValue, long lotsWithBalance,
                     Map<String, Object> latestEntry, Map<String, Object> nextEntry) {}

    List<Map<String, Object>> history(UUID productId, int page) {
        var context = scope.workspace("catalog.read", "SALES");
        requireProduct(context, productId, false);
        if (page < 0) throw ApiError.bad("Página inválida.");
        return store.rows("""
                with history_scope as (
                    select ?::uuid as tenant, ?::uuid as workspace_id, ?::uuid as product_id
                ),
                entries as (
                    select e.id,e.created_at,e.entry_date,e.initial_quantity,e.unit_cost,e.invoice_key
                    from catalog_stock_entries e cross join history_scope h
                    where e.tenant=h.tenant and e.workspace_id=h.workspace_id and e.catalog_item_id=h.product_id
                ),
                allocations as (
                    select a.id,a.quantity,e.unit_cost,a.reversed_at,s.confirmed_at,s.sale_number,s.id as sale_id
                    from entries e
                    join sale_stock_allocations a on a.stock_entry_id=e.id
                    join sale_items i on i.id=a.sale_item_id
                    join sales s on s.id=i.sale_id
                ),
                events as (
                    select id,created_at as occurred_at,case when invoice_key is null then 'ENTRY' else 'INVOICE_ENTRY' end as event_type,
                        initial_quantity as quantity,unit_cost,null::varchar as sale_number,entry_date,
                        'CATALOG_STOCK_ENTRY' as audit_entity,'CREATE' as audit_action,id as audit_id,null::uuid as actor_user_id
                    from entries
                    union all
                    select id,confirmed_at,'EXIT',quantity,unit_cost,sale_number,null,'SALE','CONFIRM',sale_id,null from allocations
                    union all
                    select id,reversed_at,'REVERSAL',quantity,unit_cost,sale_number,null,'SALE','CANCEL',sale_id,null
                    from allocations where reversed_at is not null
                    union all
                    select a.id,a.created_at,a.action,null,null,null,null,null,null,null,a.actor_user_id
                    from audit_logs a cross join history_scope h
                    where a.tenant=h.tenant and a.workspace_id=h.workspace_id
                      and a.entity_type='CATALOG_ITEM' and a.entity_id=h.product_id and a.action in ('CREATE','UPDATE')
                ),
                history_page as (
                    select * from events order by occurred_at desc,id desc,event_type limit 21 offset ?
                )
                select e.id,e.occurred_at,e.event_type,e.quantity,e.unit_cost,e.sale_number,e.entry_date,u.full_name as actor_name
                from history_page e cross join history_scope h
                left join lateral (
                    select a.actor_user_id from audit_logs a
                    where a.tenant=h.tenant and a.workspace_id=h.workspace_id
                      and a.entity_type=e.audit_entity and a.entity_id=e.audit_id and a.action=e.audit_action
                    order by a.created_at desc,a.id desc limit 1
                ) event_audit on true
                left join lateral (
                    select k.actor_user_id from idempotency_keys k
                    where e.event_type='ENTRY' and event_audit.actor_user_id is null and k.tenant=h.tenant
                      and k.endpoint=h.workspace_id::text || ':catalog-stock:' || h.product_id::text
                      and k.response_json->>'id'=e.id::text
                    limit 1
                ) legacy_receipt on true
                left join users u on u.id=coalesce(e.actor_user_id,event_audit.actor_user_id,legacy_receipt.actor_user_id)
                order by e.occurred_at desc,e.id desc,e.event_type
                """, context.tenant(), context.workspaceId(), productId, (long) page * 20);
    }

    Map<String, Object> receive(UUID productId, Receipt input, String key) {
        var context = scope.workspace("catalog.write", "SALES");
        return idempotency.apply(context, "catalog-stock:" + productId, key, input, () -> {
            requireProduct(context, productId, true);
            var date = receiptDate(context, input);
            var quantity = Money.quantity(input.quantity());
            var entry = store.insert("catalog_stock_entries", context, "catalog_item_id", productId, "entry_date", date,
                    "initial_quantity", quantity, "remaining_quantity", quantity, "unit_cost", Money.unit(input.unitCost()));
            audit.record(context, "CREATE", "CATALOG_STOCK_ENTRY", (UUID) entry.get("id"));
            return entry;
        });
    }

    Map<String, Object> updateEntry(UUID productId, UUID entryId, Receipt input) {
        var context = scope.workspace("catalog.write", "SALES");
        requireEditableEntry(context, productId, entryId);
        var quantity = Money.quantity(input.quantity());
        var updated = store.require("""
                update catalog_stock_entries set entry_date=?, initial_quantity=?, remaining_quantity=?, unit_cost=?
                where tenant=? and workspace_id=? and catalog_item_id=? and id=?
                returning id,created_at,entry_date,initial_quantity,remaining_quantity,unit_cost
                """, receiptDate(context, input), quantity, quantity, Money.unit(input.unitCost()),
                context.tenant(), context.workspaceId(), productId, entryId);
        audit.record(context, "UPDATE", "CATALOG_STOCK_ENTRY", entryId);
        return updated;
    }

    void deleteEntry(UUID productId, UUID entryId) {
        var context = scope.workspace("catalog.write", "SALES");
        requireEditableEntry(context, productId, entryId);
        store.update("""
                delete from catalog_stock_entries
                where tenant=? and workspace_id=? and catalog_item_id=? and id=?
                """, context.tenant(), context.workspaceId(), productId, entryId);
        audit.record(context, "DELETE", "CATALOG_STOCK_ENTRY", entryId);
    }

    private void requireEditableEntry(Scope.Context context, UUID productId, UUID entryId) {
        requireProduct(context, productId, true);
        var entry = store.require("select " + ENTRY_EDITABLE + " as editable" + ENTRY_SCOPE + " and id=?",
                context.tenant(), context.workspaceId(), productId, entryId);
        if (!Boolean.TRUE.equals(entry.get("editable")))
            throw ApiError.conflict("Apenas entradas manuais sem vínculo com vendas podem ser alteradas ou excluídas.");
    }

    private LocalDate receiptDate(Scope.Context context, Receipt input) {
        var today = LocalDate.now(records.timezone(context));
        var date = input.entryDate() == null ? today : input.entryDate();
        if (date.isAfter(today)) throw ApiError.invalid("A data da entrada não pode ser futura.");
        return date;
    }

    public void receiveInvoice(Scope.Context context, UUID productId, String invoiceKey,
                               int line, String quantity, String unitCost) {
        requireProduct(context, productId, true);
        var amount = Money.quantity(quantity);
        var entry = store.row("""
                insert into catalog_stock_entries
                    (tenant,tenant_owner,workspace_id,catalog_item_id,initial_quantity,
                     remaining_quantity,unit_cost,invoice_key,invoice_line,entry_date)
                values (?,?,?,?,?,?,?,?,?,?)
                on conflict (tenant,workspace_id,invoice_key,invoice_line)
                    where invoice_key is not null do nothing
                returning id
                """, context.tenant(), context.owner(), context.workspaceId(), productId,
                amount, amount, Money.unit(unitCost), invoiceKey, line, LocalDate.now(records.timezone(context)));
        if (entry == null) throw ApiError.conflict("O item " + line + " desta NF-e já deu entrada no estoque.");
        audit.record(context, "CREATE", "CATALOG_STOCK_ENTRY", (UUID) entry.get("id"));
    }

    void consume(Scope.Context context, UUID saleId) {
        lockSaleProducts(context, saleId);
        var items = store.rows("""
                select s.id,s.catalog_item_id,s.quantity,c.name
                from sale_items s join catalog_items c on c.id=s.catalog_item_id
                where s.tenant=? and s.workspace_id=? and s.sale_id=?
                  and c.kind='PRODUCT' and exists (
                    select 1 from catalog_stock_entries e where e.tenant=s.tenant
                      and e.workspace_id=s.workspace_id and e.catalog_item_id=s.catalog_item_id
                  )
                order by s.id
                """, context.tenant(), context.workspaceId(), saleId);
        for (var item : items) {
            var remaining = SqlStore.decimal(item, "quantity");
            for (var entry : store.rows(AVAILABLE_ENTRIES_SQL,
                    context.tenant(), context.workspaceId(), item.get("catalogItemId"))) {
                var quantity = remaining.min(SqlStore.decimal(entry, "remainingQuantity"));
                if (quantity.signum() == 0) continue;
                changeBalance(context, (UUID) entry.get("id"), quantity.negate());
                store.insert("sale_stock_allocations", context, "sale_item_id", item.get("id"),
                        "stock_entry_id", entry.get("id"), "quantity", quantity);
                remaining = remaining.subtract(quantity);
                if (remaining.signum() == 0) break;
            }
            if (remaining.signum() != 0)
                throw ApiError.conflict("Estoque insuficiente para " + item.get("name") + ".");
        }
    }

    void reverse(Scope.Context context, UUID saleId) {
        lockSaleProducts(context, saleId);
        var allocations = store.rows("""
                select a.id,a.stock_entry_id,a.quantity
                from sale_stock_allocations a join sale_items s on s.id=a.sale_item_id
                where a.tenant=? and a.workspace_id=? and s.sale_id=? and a.reversed_at is null
                """, context.tenant(), context.workspaceId(), saleId);
        for (var allocation : allocations) {
            changeBalance(context, (UUID) allocation.get("stockEntryId"), SqlStore.decimal(allocation, "quantity"));
            store.update("""
                    update sale_stock_allocations set reversed_at=now()
                    where tenant=? and workspace_id=? and id=?
                    """, context.tenant(), context.workspaceId(), allocation.get("id"));
        }
    }

    private void requireProduct(Scope.Context context, UUID id, boolean lock) {
        if (!"PRODUCT".equals(records.find("catalog_items", context, id, lock).get("kind")))
            throw ApiError.invalid("Apenas produtos têm estoque.");
    }

    private static final String ENTRY_COLUMNS =
            "id,created_at,entry_date,initial_quantity,remaining_quantity,unit_cost,invoice_key,invoice_line";
    private static final String ENTRY_SCOPE =
            " from catalog_stock_entries where tenant=? and workspace_id=? and catalog_item_id=?";
    private static final String ENTRIES_SQL = "select " + ENTRY_COLUMNS + ENTRY_SCOPE;
    private static final String ENTRY_EDITABLE = """
            invoice_key is null and remaining_quantity = initial_quantity
            and not exists (select 1 from sale_stock_allocations a where a.stock_entry_id=catalog_stock_entries.id)
            """;
    private static final String FIFO_ORDER = " order by entry_date,created_at,id";
    private static final String LATEST_ENTRY_ORDER = " order by entry_date desc,created_at desc,id desc";
    private static final String AVAILABLE_ENTRIES_SQL = ENTRIES_SQL + " and remaining_quantity > 0" + FIFO_ORDER;

    private void lockSaleProducts(Scope.Context context, UUID saleId) {
        // All stock changes lock the catalog item first, in a stable order for multi-item sales.
        store.rows("""
                select c.id from catalog_items c
                where c.tenant=? and c.workspace_id=? and exists (
                    select 1 from sale_items s where s.tenant=c.tenant and s.workspace_id=c.workspace_id
                      and s.sale_id=? and s.catalog_item_id=c.id
                )
                order by c.id for update
                """, context.tenant(), context.workspaceId(), saleId);
    }

    private void changeBalance(Scope.Context context, UUID entryId, BigDecimal change) {
        store.require("""
                update catalog_stock_entries set remaining_quantity=remaining_quantity+?
                where tenant=? and workspace_id=? and id=? returning id
                """, change, context.tenant(), context.workspaceId(), entryId);
    }

    record Receipt(@NotBlank String quantity, @NotBlank String unitCost, LocalDate entryDate) {}
}
