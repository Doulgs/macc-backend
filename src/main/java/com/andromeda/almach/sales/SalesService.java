package com.andromeda.almach.sales;

import com.andromeda.almach.finance.SaleReceipts;
import com.andromeda.almach.purchasing.CatalogFiscal;
import com.andromeda.almach.realtime.Realtime;
import com.andromeda.almach.shared.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

@Service
@Transactional
class SalesService {
    private static final String FEATURE = "SALES";
    private static final String SALES = "sales";
    /** Given away, so nobody owes it and no money comes in. */
    private static final Set<String> WAIVED = Set.of("COUPON", "COURTESY");
    private static final Map<String, String> TENDER_LABELS = Map.of("CASH", "dinheiro", "PIX", "Pix",
            "DEBIT_CARD", "cartão de débito", "CREDIT_CARD", "cartão de crédito", "STORE_CREDIT", "crédito loja", "OTHER", "outras");
    /** Usual settlement time of what is not received at the counter. */
    private static final Map<String, Integer> SETTLEMENT_DAYS = Map.of("DEBIT_CARD", 1, "CREDIT_CARD", 30, "STORE_CREDIT", 30);
    private final Scope scope;
    private final CatalogStock stock;
    private final SqlStore store;
    private final WorkspaceRecords records;
    private final Idempotency idempotency;
    private final Audit audit;
    private final CustomerProfiles profiles;
    private final SaleReceipts receipts;
    private final Realtime realtime;
    SalesService(Scope scope, SqlStore store, WorkspaceRecords records, Idempotency idempotency, Audit audit, CustomerProfiles profiles, CatalogStock stock,
                 SaleReceipts receipts, Realtime realtime) {
        this.realtime = realtime;
        this.receipts = receipts;
        this.stock = stock;
        this.scope = scope;
        this.store = store;
        this.records = records;
        this.idempotency = idempotency;
        this.audit = audit;
        this.profiles = profiles;
    }

    @Transactional(readOnly = true)
    Object list(String resource, WorkspaceRecords.Filter filter) {
        return switch (resource) {
            case "customers" ->
                    records.list(scope.workspace("customer.read", FEATURE), filter, "customer_details", "r.*", "name", null);
            case "catalog-items" -> catalogList(filter);
            case SALES -> records.list(scope.workspace("sales.read", FEATURE), filter, SALES,
                    "r.*, (select c.name from customers c where c.id=r.customer_id) as customer_name", "sale_number", "sale_date");
            default -> throw ApiError.missing();
        };
    }

    @Transactional(readOnly = true)
    Object get(String resource, UUID id) {
        return switch (resource) {
            case "customers" -> customerDetail(scope.workspace("customer.read", FEATURE), id);
            case "catalog-items" -> records.find("catalog_items", scope.workspace("catalog.read", FEATURE), id, false);
            case SALES -> {
                var context = scope.workspace("sales.read", FEATURE);
                yield detail(context, records.find(SALES, context, id, false));
            }
            default -> throw ApiError.missing();
        };
    }

    @Transactional(readOnly = true)
    Map<String, Object> defaultConsumer() {
        var context = scope.workspace("customer.read", FEATURE);
        return store.require("""
                select * from customer_details where tenant=? and workspace_id=? and is_default_consumer
                """, context.tenant(), context.workspaceId());
    }

    Map<String, Object> customer(UUID id, SalesController.Customer input) {
        var context = scope.workspace("customer.write", FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        String document = normalizeDocument(input.documentNumber());
        String documentType = document == null ? null : document.length() == 11 ? "CPF" : "CNPJ";
        if (documentType != null && input.documentType() != null && !documentType.equals(input.documentType()))
            throw ApiError.bad("O tipo de documento precisa corresponder ao número informado.");
        String type = input.documentType() == null ? documentType : input.documentType();
        String email = input.email() == null || input.email().isBlank() ? null : input.email().strip().toLowerCase(Locale.ROOT);
        String personType = type == null ? input.personType() : "CPF".equals(type) ? "INDIVIDUAL" : "COMPANY";
        if (input.personType() != null && !input.personType().equals(personType))
            throw ApiError.bad("O tipo de pessoa precisa corresponder ao documento cadastrado.");
        Map<String, Object> row;
        if (id == null) {
            row = store.insert("customers", context, "name", input.name().strip(), "email", email, "phone", input.phone(), "address", input.address(),
                    "person_type", personType);
        } else {
            var existing = records.find("customers", context, id, true);
            if (Boolean.TRUE.equals(existing.get("isDefaultConsumer")))
                throw ApiError.conflict("O consumidor padrão é reservado a vendas sem identificação.");
            row = store.require("""
                            update customers set name=?,email=?,phone=?,address=?,
                                status=coalesce(?,status),person_type=coalesce(?,person_type),updated_at=now()
                            where tenant=? and workspace_id=? and id=? returning *
                            """, input.name().strip(), email, input.phone(), input.address(), input.status(), personType,
                    context.tenant(), context.workspaceId(), id);
        }
        UUID customerId = (UUID) row.get("id");
        store.update("""
                insert into customer_documents (tenant, tenant_owner, workspace_id, customer_id, document_type, document_number)
                values (?,?,?,?,?,?) on conflict (customer_id) do update
                set document_type=excluded.document_type, document_number=excluded.document_number, updated_at=now()
                """, context.tenant(), context.owner(), context.workspaceId(), customerId, type, document);
        audit.record(context, id == null ? "CREATE" : "UPDATE", "CUSTOMER", customerId);
        return records.find("customer_details", context, customerId, false);
    }

    Map<String, Object> createRegistration(SalesController.CustomerRegistration input, String key) {
        var context = scope.workspace("customer.write", FEATURE);
        return idempotency.apply(context, "customer:registration:create", key, input, () -> {
            if (!(input.profile().get("name") instanceof String name) || name.isBlank() || name.strip().length() > 160)
                throw ApiError.bad("Informe o nome do cliente.");
            Object personType = input.profile().get("personType");
            if (!List.of("INDIVIDUAL", "COMPANY").contains(Objects.toString(personType, "")))
                throw ApiError.bad("Informe o tipo de pessoa.");
            var customer = store.insert("customers", context, "name", name.strip(), "person_type", personType);
            UUID id = (UUID) customer.get("id");
            audit.record(context, "CREATE", "CUSTOMER", id);
            return saveRegistration(context, id, input);
        });
    }

    Map<String, Object> updateRegistration(UUID id, SalesController.CustomerRegistration input, String key) {
        var context = scope.workspace("customer.write", FEATURE);
        return idempotency.apply(context, "customer:" + id + ":registration", key, input,
                () -> saveRegistration(context, id, input));
    }

    private Map<String, Object> saveRegistration(Scope.Context context, UUID id, SalesController.CustomerRegistration input) {
        records.find("customers", context, id, true);
        long primaryCount = input.addresses().stream().filter(address ->
                "true".equals(String.valueOf(address.fields().get("isPrimary")))).count();
        if (primaryCount > 1) throw ApiError.bad("Selecione apenas um endereço principal.");
        if (!input.profile().isEmpty()) profiles.save(id, "profile", null, input.profile());
        saveRegistrationItems(id, "addresses", input.addresses());
        saveRegistrationItems(id, "contacts", input.contacts());
        var customer = records.find("customer_details", context, id, false);
        customer.put("addresses", store.rows("""
                select * from customer_addresses where tenant=? and tenant_owner=? and workspace_id=? and customer_id=?
                order by is_primary desc, created_at desc, id
                """, context.tenant(), context.owner(), context.workspaceId(), id));
        customer.put("contacts", store.rows("""
                select * from customer_contacts where tenant=? and tenant_owner=? and workspace_id=? and customer_id=?
                order by created_at desc, id
                """, context.tenant(), context.owner(), context.workspaceId(), id));
        return customer;
    }

    private void saveRegistrationItems(UUID customerId, String section, List<SalesController.RegistrationItem> items) {
        var ids = new HashSet<UUID>();
        for (var item : items) {
            if (item.id() != null && !ids.add(item.id())) throw ApiError.bad("Registro informado mais de uma vez.");
            profiles.save(customerId, section, item.id(), item.fields());
        }
    }

    private PageResponse<Map<String, Object>> catalogList(WorkspaceRecords.Filter filter) {
        var context = scope.workspace("catalog.read", FEATURE);
        if (!"PRODUCT".equals(filter.kind())) {
            return records.list(context, filter, "catalog_items", "r.*", "name", null);
        }
        var result = records.list(context, filter, "catalog_items", """
                r.*, (select sum(e.remaining_quantity)
                      from catalog_stock_entries e
                      where e.tenant=r.tenant and e.workspace_id=r.workspace_id
                        and e.catalog_item_id=r.id) as stock_balance,
                    (select e.unit_cost from catalog_stock_entries e
                     where e.tenant=r.tenant and e.workspace_id=r.workspace_id and e.catalog_item_id=r.id
                     order by e.entry_date desc,e.created_at desc,e.id desc limit 1) as latest_stock_cost
                """, "name", null);
        for (var row : result.items()) {
            if (row.get("latestStockCost") != null) row.put("costPrice", row.get("latestStockCost"));
            String code = (String) row.get("unit");
            row.put("unitLabel", CatalogUnit.fromCode(code).map(CatalogUnit::label).orElse(code));
        }
        return result;
    }

    List<Map<String, String>> catalogUnits() {
        scope.workspace("catalog.read", FEATURE);
        return Arrays.stream(CatalogUnit.values())
                .map(unit -> Map.of("id", unit.name(), "name", unit.label()))
                .toList();
    }

    Map<String, Object> setProductStatus(UUID id, String status) {
        var context = scope.workspace("catalog.write", FEATURE);
        var current = records.find("catalog_items", context, id, true);
        if (!"PRODUCT".equals(current.get("kind"))) throw ApiError.missing();
        if (status.equals(current.get("status"))) return current;
        var updated = store.require("""
                update catalog_items set status=?,updated_at=now()
                where tenant=? and workspace_id=? and id=? returning *
                """, status, context.tenant(), context.workspaceId(), id);
        audit.record(context, "UPDATE", "CATALOG_ITEM", id);
        return updated;
    }

    private String catalogUnit(Scope.Context context, UUID id, String input) {
        if (input == null || input.isBlank()) return CatalogUnit.UN.name();
        String code = input.strip();
        var unit = CatalogUnit.fromCode(code);
        if (unit.isPresent()) return unit.get().name();
        // Existing free-text units can be kept when editing a legacy record.
        if (id != null && code.equals(records.find("catalog_items", context, id, false).get("unit"))) return code;
        throw ApiError.invalid("Selecione uma unidade de medida disponível.");
    }

    Map<String, Object> catalog(UUID id, SalesController.Catalog input) {
        var context = scope.workspace("catalog.write", FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        BigDecimal price = Money.unit(input.basePrice());
        String sku = input.sku() == null || input.sku().isBlank() ? null : input.sku().strip();
        String unit = catalogUnit(context, id, input.unit());
        if (input.supplierId() != null) records.find("suppliers", context, input.supplierId(), false);
        List<String> columns = new ArrayList<>(CatalogFiscal.COLUMNS);
        columns.addAll(CatalogDetails.COLUMNS);
        columns.addAll(CatalogTaxes.COLUMNS);
        List<Object> values = new ArrayList<>(input.fiscal().values(""));
        values.addAll(input.details().values());
        values.addAll(input.taxes().values());
        Map<String, Object> row;
        if (id == null) {
            List<Object> pairs = new ArrayList<>(List.of("name", input.name().strip(), "kind", input.kind(), "unit", unit,
                    "base_price", price, "status", input.status() == null ? "ACTIVE" : input.status()));
            pairs.addAll(Arrays.asList("sku", sku, "icon", "".equals(input.icon()) ? null : input.icon(),
                    "color", "".equals(input.color()) ? null : input.color()));
            for (int index = 0; index < columns.size(); index++) {
                pairs.add(columns.get(index));
                pairs.add(values.get(index));
            }
            row = store.insert("catalog_items", context, pairs.toArray());
        } else {
            List<Object> args = new ArrayList<>(values);
            args.addAll(List.of(context.tenant(), context.workspaceId(), id));
            store.require("update catalog_items set " + String.join("=?,", columns)
                    + "=? where tenant=? and workspace_id=? and id=? returning id", args.toArray());
            row = store.require("""
                    update catalog_items set name=?,kind=?,sku=?,unit=?,base_price=?,status=coalesce(?,status),
                        icon=case when cast(? as text) is null then icon else nullif(?, '') end,
                        color=case when cast(? as text) is null then color else nullif(?, '') end, updated_at=now()
                    where tenant=? and workspace_id=? and id=? returning *
                    """, input.name().strip(), input.kind(), sku, unit, price, input.status(),
                    input.icon(), input.icon(), input.color(), input.color(), context.tenant(), context.workspaceId(), id);
        }
        audit.record(context, id == null ? "CREATE" : "UPDATE", "CATALOG_ITEM", (UUID) row.get("id"));
        return row;
    }

    Map<String, Object> createSale(SalesController.Sale input, String key) {
        var context = scope.workspace("sales.write", FEATURE);
        return idempotency.apply(context, "sale:create", key, input, () -> sale(null, input));
    }

    Map<String, Object> sale(UUID id, SalesController.Sale input) {
        var context = scope.workspace("sales.write", FEATURE);
        scope.validateWorkspace(context, input.workspaceId());
        if (input.firstDueDate().getYear() < 1900 || input.firstDueDate().getYear() > 2200)
            throw ApiError.bad("Vencimento inválido.");
        if (id != null) {
            var previous = records.find(SALES, context, id, true);
            if (!"DRAFT".equals(previous.get("status")))
                throw ApiError.conflict("Somente vendas em rascunho podem ser editadas.");
            if (input.version() == null) throw ApiError.bad("Informe a versão da venda.");
            checkVersion(previous, input.version());
        }
        records.active("customers", context, input.customerId());
        List<Item> items = new ArrayList<>();
        for (SalesController.Item inputItem : input.items()) items.add(item(context, inputItem));
        BigDecimal subtotal = sum(items.stream().map(Item::gross).toList());
        BigDecimal discounts = sum(items.stream().map(Item::discount).toList());
        BigDecimal surcharges = sum(items.stream().map(Item::surcharge).toList());
        BigDecimal itemsTotal = sum(items.stream().map(Item::total).toList());
        BigDecimal taxes = input.taxTotal() == null ? BigDecimal.ZERO : Money.amount(input.taxTotal(), true);
        BigDecimal orderDiscount = optionalAmount(input.orderDiscount());
        BigDecimal orderSurcharge = optionalAmount(input.orderSurcharge());
        BigDecimal freight = optionalAmount(input.freightAmount());
        BigDecimal otherCharges = optionalAmount(input.otherCharges());
        if (orderDiscount.compareTo(itemsTotal) > 0) throw ApiError.invalid("O desconto excede o total dos produtos.");
        BigDecimal total = itemsTotal.subtract(orderDiscount).add(orderSurcharge).add(freight).add(otherCharges);
        List<SalesController.SaleTender> payments = input.payments() == null ? List.of() : input.payments();
        Tender tender = tender(payments, total);
        if (total.compareTo(BigDecimal.valueOf(input.installmentCount(), 2)) < 0) {
            throw ApiError.invalid("O total não é suficiente para gerar parcelas de pelo menos um centavo.");
        }
        if (subtotal.precision() - subtotal.scale() > 15) throw ApiError.invalid("Total acima do limite.");
        int interval = input.intervalDays() == null ? 30 : input.intervalDays();
        Map<String, Object> sale;
        if (id == null) {
            LocalDate date = LocalDate.now(records.timezone(context));
            sale = store.insert(SALES, context, "customer_id", input.customerId(), "sale_number", nextNumber(context, date.getYear()),
                    "sale_date", date, "subtotal", subtotal, "discount_total", discounts, "tax_total", taxes, "total", total,
                    "installment_count", input.installmentCount(), "first_due_date", input.firstDueDate(), "interval_days", interval,
                    "surcharge_total", surcharges, "order_discount", orderDiscount, "order_surcharge", orderSurcharge,
                    "freight_amount", freight, "other_charges", otherCharges, "paid_total", tender.paid(), "change_amount", tender.change());
            id = (UUID) sale.get("id");
            audit.record(context, "CREATE", "SALE", id);
        } else {
            sale = store.require("""
                            update sales set customer_id=?,subtotal=?,discount_total=?,tax_total=?,total=?,installment_count=?,
                                first_due_date=?,interval_days=?,surcharge_total=?,order_discount=?,order_surcharge=?,
                                freight_amount=?,other_charges=?,paid_total=?,change_amount=?,version=version+1,updated_at=now()
                            where tenant=? and workspace_id=? and id=? and version=? returning *
                            """, input.customerId(), subtotal, discounts, taxes, total, input.installmentCount(), input.firstDueDate(), interval,
                    surcharges, orderDiscount, orderSurcharge, freight, otherCharges, tender.paid(), tender.change(),
                    context.tenant(), context.workspaceId(), id, input.version());
            store.update("delete from sale_items where tenant=? and workspace_id=? and sale_id=?", context.tenant(), context.workspaceId(), id);
            store.update("delete from sale_payments where tenant=? and workspace_id=? and sale_id=?", context.tenant(), context.workspaceId(), id);
            audit.record(context, "UPDATE", "SALE", id);
        }
        for (Item item : items) {
            store.insert("sale_items", context, "sale_id", id, "catalog_item_id", item.catalogItem(),
                    "description_snapshot", item.description(), "unit_snapshot", item.unit(), "quantity", item.quantity(),
                    "unit_price", item.price(), "discount_amount", item.discount(), "surcharge_amount", item.surcharge(),
                    "line_total", item.total());
        }
        int sequence = 0;
        for (SalesController.SaleTender payment : payments) {
            store.insert("sale_payments", context, "sale_id", id, "sequence", ++sequence, "method", payment.method(),
                    "amount", Money.amount(payment.amount(), false));
        }
        return changed(context, sale);
    }

    Map<String, Object> command(UUID id, String action, SalesController.Command input, String key) {
        var context = scope.workspace(action.equals("confirm") ? "sales.confirm" : "sales.cancel", FEATURE);
        return idempotency.apply(context, "sale:" + id + ":" + action, key, input, () -> {
            var sale = records.find(SALES, context, id, true);
            checkVersion(sale, input == null ? null : input.version());
            if (action.equals("confirm")) return confirm(context, sale, id);
            return cancel(context, sale, id);
        });
    }

    private Map<String, Object> confirm(Scope.Context context, Map<String, Object> sale, UUID id) {
        if (!"DRAFT".equals(sale.get("status"))) throw ApiError.conflict("Somente rascunhos podem ser confirmados.");
        stock.consume(context, id);
        int sequence = receive(context, sale, id);
        BigDecimal tendered = SqlStore.decimal(sale, "paidTotal").subtract(SqlStore.decimal(sale, "changeAmount"));
        BigDecimal total = SqlStore.decimal(sale, "total").subtract(tendered);
        if (total.signum() > 0) installments(context, sale, id, total, sequence);
        audit.record(context, "CONFIRM", "SALE", id);
        return changed(context, store.require("""
                update sales set status='CONFIRMED',confirmed_at=now(),version=version+1,updated_at=now()
                where tenant=? and workspace_id=? and id=? returning *
                """, context.tenant(), context.workspaceId(), id));
    }

    /** Turns each tender into money in an account or into a receivable, and returns the last sequence used. */
    private int receive(Scope.Context context, Map<String, Object> sale, UUID id) {
        var tenders = store.rows("""
                select method,sum(amount) as amount from sale_payments where tenant=? and workspace_id=? and sale_id=?
                group by method order by min(sequence)
                """, context.tenant(), context.workspaceId(), id);
        tenders.removeIf(tender -> WAIVED.contains(tender.get("method")));
        if (tenders.isEmpty()) return 0;
        var accounts = receipts.accounts(context);
        receipts.lock(context, tenders.stream().map(tender -> accounts.get(tender.get("method"))).filter(Objects::nonNull).toList());
        LocalDate today = LocalDate.now(records.timezone(context));
        int sequence = 0;
        for (var tender : tenders) {
            String method = (String) tender.get("method");
            BigDecimal amount = SqlStore.decimal(tender, "amount");
            if (method.equals("CASH")) amount = amount.subtract(SqlStore.decimal(sale, "changeAmount"));
            if (amount.signum() <= 0) continue;
            UUID account = accounts.get(method);
            LocalDate due = account == null ? today.plusDays(SETTLEMENT_DAYS.getOrDefault(method, 0)) : today;
            var receivable = receivable(context, sale, id, ++sequence, amount, due, TENDER_LABELS.get(method));
            if (account != null) receipts.settle(context, receivable, account);
        }
        return sequence;
    }

    private Map<String, Object> receivable(Scope.Context context, Map<String, Object> sale, UUID id, int number,
                                           BigDecimal amount, LocalDate due, String label) {
        var receivable = store.insert("receivables", context, "customer_id", sale.get("customerId"), "sale_id", id,
                "installment_number", number, "description", "Venda " + sale.get("saleNumber") + " · " + label,
                "original_amount", amount, "outstanding_amount", amount, "due_date", due);
        store.insert("sale_installments", context, "sale_id", id, "sequence", number, "due_date", due,
                "amount", amount, "receivable_id", receivable.get("id"));
        return receivable;
    }

    private void installments(Scope.Context context, Map<String, Object> sale, UUID id, BigDecimal total, int sequence) {
        // A small remainder after the tenders may not reach one cent for each installment.
        int count = (int) Math.min((Integer) sale.get("installmentCount"), total.movePointRight(2).longValue());
        int interval = (Integer) sale.get("intervalDays");
        LocalDate first = (LocalDate) sale.get("firstDueDate");
        BigDecimal regular = total.divide(BigDecimal.valueOf(count), 2, RoundingMode.DOWN);
        BigDecimal last = total.subtract(regular.multiply(BigDecimal.valueOf(count - 1L)));
        for (int number = 1; number <= count; number++) {
            BigDecimal amount = number == count ? last : regular;
            LocalDate due = first.plusDays((number - 1L) * interval);
            receivable(context, sale, id, sequence + number, amount, due, "parcela " + number + "/" + count);
        }
    }

    private Map<String, Object> cancel(Scope.Context context, Map<String, Object> sale, UUID id) {
        if (!List.of("DRAFT", "CONFIRMED").contains(sale.get("status")))
            throw ApiError.conflict("A venda já foi cancelada.");
        receipts.reverse(context, id);
        var receivables = store.rows("""
                select id,original_amount,outstanding_amount from receivables where tenant=? and workspace_id=? and sale_id=?
                order by id for update
                """, context.tenant(), context.workspaceId(), id);
        if (receivables.stream().anyMatch(row -> SqlStore.decimal(row, "outstandingAmount").compareTo(SqlStore.decimal(row, "originalAmount")) != 0)) {
            throw ApiError.conflict("Estorne todas as baixas das parcelas antes de cancelar a venda.");
        }
        store.update("""
                update receivables set status='CANCELED',outstanding_amount=0,updated_at=now()
                where tenant=? and workspace_id=? and sale_id=?
                """, context.tenant(), context.workspaceId(), id);
        if ("CONFIRMED".equals(sale.get("status"))) stock.reverse(context, id);
        audit.record(context, "CANCEL", "SALE", id);
        return changed(context, store.require("""
                update sales set status='CANCELED',version=version+1,updated_at=now()
                where tenant=? and workspace_id=? and id=? returning *
                """, context.tenant(), context.workspaceId(), id));
    }

    private Item item(Scope.Context context, SalesController.Item item) {
        var catalog = item.catalogItemId() == null ? null : records.active("catalog_items", context, item.catalogItemId());
        String description = item.description();
        if (description == null || description.isBlank()) {
            if (catalog == null) throw ApiError.bad("Informe a descrição do item.");
            description = catalog.get("name").toString();
        }
        BigDecimal quantity = Money.quantity(item.quantity());
        BigDecimal price = item.unitPrice() == null
                ? (catalog == null ? null : SqlStore.decimal(catalog, "basePrice")) : Money.unit(item.unitPrice());
        if (price == null) throw ApiError.bad("Informe o preço unitário.");
        BigDecimal discount = optionalAmount(item.discountAmount());
        BigDecimal surcharge = optionalAmount(item.surchargeAmount());
        BigDecimal gross = Money.round(quantity.multiply(price));
        if (discount.compareTo(gross) > 0) throw ApiError.invalid("O desconto excede o valor do item.");
        return new Item(item.catalogItemId(), description.strip(), catalog == null ? "UN" : catalog.get("unit").toString(),
                quantity, price, discount, surcharge, gross, gross.subtract(discount).add(surcharge));
    }

    private Map<String, Object> customerDetail(Scope.Context context, UUID id) {
        var customer = records.find("customer_details", context, id, false);
        customer.put("sales", store.rows("""
                select id,sale_number,sale_date,status,total,currency from sales
                where tenant=? and workspace_id=? and customer_id=? order by sale_date desc,id desc limit 20
                """, context.tenant(), context.workspaceId(), id));
        if (scope.permissions(context).contains("financial.read") && scope.features(context).contains("FINANCIAL_CORE")) {
            customer.put("receivables", store.rows("""
                    select id,description,original_amount,outstanding_amount,due_date,status from receivables
                    where tenant=? and workspace_id=? and customer_id=? order by due_date desc,id desc limit 20
                    """, context.tenant(), context.workspaceId(), id));
        }
        profiles.enrich(customer, context, id);
        return customer;
    }

    /** Tells the open screens, once the transaction ends. The version of the sale makes each change unique. */
    private Map<String, Object> changed(Scope.Context context, Map<String, Object> row) {
        var sale = detail(context, row);
        var event = new LinkedHashMap<String, Object>();
        for (String field : List.of("id", "saleNumber", "saleDate", "status", "total", "currency", "customerId", "customerName", "version"))
            event.put(field, sale.get(field));
        realtime.publish(SALES, context.workspaceId(), "sale.changed", sale.get("id") + "." + sale.get("version"), event);
        return sale;
    }

    private Map<String, Object> detail(Scope.Context context, Map<String, Object> sale) {
        Object id = sale.get("id");
        sale.put("customerName", store.scalar("select name from customers where tenant=? and workspace_id=? and id=?",
                String.class, context.tenant(), context.workspaceId(), sale.get("customerId")));
        sale.put("items", store.rows("""
                select *,description_snapshot as description from sale_items where tenant=? and workspace_id=? and sale_id=? order by id
                """, context.tenant(), context.workspaceId(), id));
        sale.put("tenders", store.rows("""
                select sequence,method,amount from sale_payments where tenant=? and workspace_id=? and sale_id=? order by sequence
                """, context.tenant(), context.workspaceId(), id));
        sale.put("installments", store.rows("""
                select i.*,r.status,r.outstanding_amount from sale_installments i join receivables r on r.id=i.receivable_id
                where i.tenant=? and i.workspace_id=? and i.sale_id=? order by i.sequence
                """, context.tenant(), context.workspaceId(), id));
        if (scope.permissions(context).contains("financial.read") && scope.features(context).contains("FINANCIAL_CORE")) {
            sale.put("payments", store.rows("""
                    select p.id,p.amount,p.paid_at,p.status,p.financial_account_id,p.receivable_id,r.installment_number
                    from payments p join receivables r on r.id=p.receivable_id
                    where p.tenant=? and p.workspace_id=? and r.sale_id=? order by p.paid_at desc,p.id limit 50
                    """, context.tenant(), context.workspaceId(), id));
        }
        return sale;
    }

    private void checkVersion(Map<String, Object> sale, Integer version) {
        if (version != null && !version.equals(sale.get("version"))) {
            throw ApiError.conflict("A venda mudou. Atualize a página antes de continuar.");
        }
    }

    private String nextNumber(Scope.Context context, int year) {
        String prefix = year + "-";
        store.row("select pg_advisory_xact_lock(hashtextextended(?,0))", context.workspaceId() + ":sale:" + year);
        long sequence = store.scalar("""
                select coalesce(max(split_part(sale_number,'-',2)::bigint),0)+1
                from sales where tenant=? and workspace_id=? and sale_number like ?
                """, Long.class, context.tenant(), context.workspaceId(), prefix + "%");
        return prefix + String.format(Locale.ROOT, "%06d", sequence);
    }

    static String normalizeDocument(String document) {
        if (document == null || document.isBlank()) return null;
        String number = document.replaceAll("[. /-]", "").toUpperCase(Locale.ROOT);
        // Since July 2026 the first 12 characters of a CNPJ may be letters.
        if (!number.matches("[0-9]{11}|[0-9A-Z]{12}[0-9]{2}")) throw ApiError.bad("Informe um CPF ou CNPJ válido.");
        return number;
    }

    private BigDecimal sum(List<BigDecimal> amounts) {
        return amounts.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal optionalAmount(String input) {
        return input == null || input.isBlank() ? BigDecimal.ZERO : Money.amount(input, true);
    }

    /**
     * Sums the tenders received at the counter and works out the change. Only cash gives change, so the
     * overpayment cannot exceed the cash received. A sale with no tenders keeps the receivables flow.
     */
    private Tender tender(List<SalesController.SaleTender> payments, BigDecimal total) {
        if (payments.isEmpty()) return new Tender(BigDecimal.ZERO, BigDecimal.ZERO);
        BigDecimal paid = BigDecimal.ZERO;
        BigDecimal cash = BigDecimal.ZERO;
        for (SalesController.SaleTender payment : payments) {
            BigDecimal amount = Money.amount(payment.amount(), false);
            paid = paid.add(amount);
            if ("CASH".equals(payment.method())) cash = cash.add(amount);
        }
        BigDecimal change = paid.subtract(total).max(BigDecimal.ZERO);
        if (change.compareTo(cash) > 0) throw ApiError.invalid("Somente pagamentos em dinheiro podem gerar troco.");
        return new Tender(paid, change);
    }

    private record Tender(BigDecimal paid, BigDecimal change) {
    }

    private record Item(UUID catalogItem, String description, String unit, BigDecimal quantity, BigDecimal price,
                        BigDecimal discount, BigDecimal surcharge, BigDecimal gross, BigDecimal total) {
    }
}
