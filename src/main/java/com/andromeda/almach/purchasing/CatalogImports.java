package com.andromeda.almach.purchasing;

import com.andromeda.almach.sales.CatalogStock;
import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Audit;
import com.andromeda.almach.shared.Idempotency;
import com.andromeda.almach.shared.Money;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import com.andromeda.almach.shared.WorkspaceRecords;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Bulk import of catalog items, reviewed by the user beforehand. Everything runs in one transaction:
 * one invalid item rejects the whole import, so the catalog is never left half imported.
 */
@Service
@Transactional
class CatalogImports {
    static final int MAX_ITEMS = 1_000;

    private final Scope scope;
    private final SqlStore store;
    private final WorkspaceRecords records;
    private final Suppliers suppliers;
    private final Audit audit;
    private final Idempotency idempotency;
    private final CatalogStock stock;

    CatalogImports(Scope scope, SqlStore store, WorkspaceRecords records, Suppliers suppliers, Audit audit,
                   Idempotency idempotency, CatalogStock stock) {
        this.stock = stock;
        this.scope = scope;
        this.store = store;
        this.records = records;
        this.suppliers = suppliers;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    record Request(UUID supplierId, @Valid SupplierInput supplier,
                   @Pattern(regexp = "UPDATE|SKIP") String existing,
                   @Pattern(regexp = "[0-9]{6}[0-9A-Z]{12}[0-9]{26}") String invoiceKey,
                   @NotEmpty @Size(max = MAX_ITEMS) List<@Valid Item> items) {
    }

    record Item(@Size(max = 160) String name, @Pattern(regexp = "PRODUCT|SERVICE") String kind, @Size(max = 60) String sku,
                @Size(max = 24) String unit, String basePrice, String costPrice, String marginPercent, String barcode,
                String ncm, String cest, String cfop, String origin, String icmsRate, String ipiRate, String pisRate,
                String cofinsRate, String issRate, @Size(max = 60) String supplierCode, Integer invoiceLine, String receivedQuantity) {
    }

    Map<String, Object> run(Request input, String key) {
        var context = scope.workspace("catalog.write", Suppliers.FEATURE);
        return idempotency.apply(context, "catalog:import", key, input, () -> execute(context, input));
    }

    /** Checks the whole file without saving, so the review step can show what will happen to each item. */
    @Transactional(readOnly = true)
    Map<String, Object> preview(Request input) {
        var context = scope.workspace("catalog.read", Suppliers.FEATURE);
        UUID supplierId = input.supplierId();
        if (supplierId == null && input.supplier() != null && input.supplier().documentNumber() != null) {
            var existing = suppliers.byDocument(context, input.supplier().documentNumber());
            if (existing != null) supplierId = (UUID) existing.get("id");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (int index = 0; index < input.items().size(); index++) {
            Item item = input.items().get(index);
            var match = match(context, supplierId, item);
            items.add(Map.of("index", index, "action", match == null ? "CREATE" : "UPDATE",
                    "matchedId", match == null ? "" : match.get("id")));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("supplierId", supplierId);
        result.put("items", items);
        return result;
    }

    private Map<String, Object> execute(Scope.Context context, Request input) {
        UUID supplierId = supplier(context, input);
        boolean update = !"SKIP".equals(input.existing());
        Set<String> skus = new HashSet<>();
        int created = 0;
        int updated = 0;
        int skipped = 0;
        List<Map<String, Object>> results = new ArrayList<>();
        for (int index = 0; index < input.items().size(); index++) {
            Item item = input.items().get(index);
            String label = "Item " + (index + 1) + ": ";
            String sku = CatalogFiscal.blank(item.sku()) ? null : item.sku().strip();
            if (sku != null && !skus.add(sku.toLowerCase(Locale.ROOT))) {
                throw ApiError.invalid(label + "SKU repetido no arquivo (" + sku + ").");
            }
            var values = values(item, supplierId, sku, label);
            var match = match(context, supplierId, item);
            if (input.invoiceKey() != null) {
                if (!"PRODUCT".equals(item.kind()) || item.invoiceLine() == null || item.invoiceLine() <= 0)
                    throw ApiError.invalid(label + "Linha de NF-e inválida para entrada de estoque.");
                if (match != null) {
                    var existingItem = records.find("catalog_items", context, (UUID) match.get("id"), true);
                    if (!"PRODUCT".equals(existingItem.get("kind"))
                            || !values.get("unit").equals(existingItem.get("unit")))
                        throw ApiError.conflict(label + "A unidade da NF-e deve corresponder à unidade do produto.");
                }
            }
            String action;
            UUID id;
            if (match == null) {
                List<Object> pairs = new ArrayList<>();
                values.forEach((column, value) -> {
                    pairs.add(column);
                    pairs.add(value);
                });
                id = (UUID) store.insert("catalog_items", context, pairs.toArray()).get("id");
                action = "CREATED";
                created++;
            } else if (update) {
                id = (UUID) match.get("id");
                List<Object> args = new ArrayList<>(values.values());
                args.addAll(List.of(context.tenant(), context.workspaceId(), id));
                store.require("update catalog_items set " + String.join("=?,", values.keySet())
                        + "=?,updated_at=now() where tenant=? and workspace_id=? and id=? returning id", args.toArray());
                action = "UPDATED";
                updated++;
            } else {
                id = (UUID) match.get("id");
                action = "SKIPPED";
                skipped++;
            }
            if (!"SKIPPED".equals(action)) audit.record(context, action.equals("CREATED") ? "CREATE" : "UPDATE", "CATALOG_ITEM", id);
            if (input.invoiceKey() != null)
                stock.receiveInvoice(context, id, input.invoiceKey(), item.invoiceLine(), item.receivedQuantity(), item.costPrice());
            results.add(Map.of("index", index, "id", id, "action", action));
        }
        audit.record(context, "IMPORT", "CATALOG_ITEM", null);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("supplierId", supplierId);
        result.put("created", created);
        result.put("updated", updated);
        result.put("skipped", skipped);
        result.put("items", results);
        return result;
    }

    /** Resolves the supplier: an existing id, one found by CPF/CNPJ, or a new one created from the file. */
    private UUID supplier(Scope.Context context, Request input) {
        if (input.supplierId() != null) {
            return (UUID) records.active("suppliers", context, input.supplierId()).get("id");
        }
        if (input.supplier() == null) return null;
        var existing = input.supplier().documentNumber() == null ? null : suppliers.byDocument(context, input.supplier().documentNumber());
        if (existing != null) return (UUID) existing.get("id");
        var created = suppliers.save(context, null, input.supplier());
        audit.record(context, "CREATE", "SUPPLIER", (UUID) created.get("id"));
        return (UUID) created.get("id");
    }

    /** Existing item for the imported line: supplier code first, then SKU, then barcode. */
    private Map<String, Object> match(Scope.Context context, UUID supplierId, Item item) {
        if (supplierId != null && !CatalogFiscal.blank(item.supplierCode())) {
            var row = store.row("""
                    select id from catalog_items where tenant=? and workspace_id=? and supplier_id=? and supplier_code=?
                    order by created_at limit 1
                    """, context.tenant(), context.workspaceId(), supplierId, item.supplierCode().strip());
            if (row != null) return row;
        }
        if (!CatalogFiscal.blank(item.sku())) {
            var row = store.row("select id from catalog_items where tenant=? and workspace_id=? and sku=?",
                    context.tenant(), context.workspaceId(), item.sku().strip());
            if (row != null) return row;
        }
        String barcode = Suppliers.digits(item.barcode());
        if (barcode != null) {
            return store.row("""
                    select id from catalog_items where tenant=? and workspace_id=? and barcode=? order by created_at limit 1
                    """, context.tenant(), context.workspaceId(), barcode);
        }
        return null;
    }

    private static Map<String, Object> values(Item item, UUID supplierId, String sku, String label) {
        if (CatalogFiscal.blank(item.name())) throw ApiError.invalid(label + "Informe o nome.");
        if (item.kind() == null) throw ApiError.invalid(label + "Informe o tipo.");
        if (CatalogFiscal.blank(item.basePrice())) throw ApiError.invalid(label + "Informe o preço de venda.");
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("name", item.name().strip());
        values.put("kind", item.kind());
        values.put("sku", sku);
        values.put("unit", CatalogFiscal.blank(item.unit()) ? "UN" : item.unit().strip().toUpperCase(Locale.ROOT));
        try {
            values.put("base_price", Money.unit(item.basePrice().strip()));
        } catch (ApiError error) {
            throw ApiError.invalid(label + "Preço de venda inválido.");
        }
        var fiscal = new CatalogFiscal(item.costPrice(), item.marginPercent(), item.barcode(), item.ncm(), item.cest(),
                item.cfop(), item.origin(), item.icmsRate(), item.ipiRate(), item.pisRate(), item.cofinsRate(),
                item.issRate(), supplierId, item.supplierCode()).values(label);
        for (int index = 0; index < CatalogFiscal.COLUMNS.size(); index++) {
            values.put(CatalogFiscal.COLUMNS.get(index), fiscal.get(index));
        }
        return values;
    }
}
