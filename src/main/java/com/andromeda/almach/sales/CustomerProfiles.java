package com.andromeda.almach.sales;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Audit;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional
class CustomerProfiles {
    private static final String OWNER = "tenant=? and tenant_owner=? and workspace_id=?";
    private static final Set<String> BOOLEAN_FIELDS = Set.of("marketing_opt_in", "sponsor", "is_primary", "allow_credit", "financial_blocked", "completed");
    private static final Set<String> DATE_FIELDS = Set.of("birth_date", "foundation_date", "occurred_at", "period_start", "due_date");
    private static final Set<String> MONEY_FIELDS = Set.of("credit_limit", "default_discount", "latitude", "longitude", "amount", "billed_amount", "minimum_mrr");
    private final Scope scope;
    private final SqlStore store;
    private final Audit audit;

    CustomerProfiles(Scope scope, SqlStore store, Audit audit) {
        this.scope = scope;
        this.store = store;
        this.audit = audit;
    }

    private enum Section {
        PROFILE("customers", "",
                "name email phone address status document_number person_type trade_name identity_document state_registration municipal_registration birth_date foundation_date avatar_url notes billing_email mobile_phone whatsapp website preferred_contact_channel source segment assigned_user_id classification lifecycle_stage inactive_reason marketing_opt_in contact_cadence_days relationship_points risk_points"),
        CONTACTS("customer_contacts", "name", "name role email phone whatsapp decision_role influence sentiment sponsor"),
        ADDRESSES("customer_addresses", "label type", "label type zip_code street number complement neighborhood city state country latitude longitude is_primary"),
        FINANCIAL("customer_financial_settings", "", "credit_limit default_discount preferred_payment_method payment_term preferred_due_day allow_credit financial_blocked financial_notes minimum_mrr"),
        ATTACHMENTS("customer_attachments", "name url", "name url description"),
        INTERACTIONS("customer_interactions", "occurred_at channel description", "occurred_at channel description"),
        MRR("customer_mrr_entries", "period_start amount", "period_start amount billed_amount"),
        OBJECTIVES("customer_objectives", "name due_date", "name due_date completed"),
        MILESTONES("customer_milestones", "name due_date", "name due_date completed objective_id"),
        OPPORTUNITIES("customer_opportunities", "name status", "name amount status"),
        TAGS("customer_tags", "name", "name");

        final String table;
        final Set<String> required;
        final Map<String, String> columns;

        Section(String table, String required, String columns) {
            this.table = table;
            this.required = required.isEmpty() ? Set.of() : Set.of(required.split(" "));
            this.columns = Arrays.stream(columns.split(" ")).collect(Collectors.toMap(CustomerProfiles::apiKey, column -> column));
        }

        static Section from(String value) {
            try {
                return valueOf(value.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException error) {
                throw ApiError.missing();
            }
        }
    }

    void enrich(Map<String, Object> customer, Scope.Context context, UUID id) {
        for (Section section : List.of(Section.CONTACTS, Section.ADDRESSES, Section.ATTACHMENTS, Section.INTERACTIONS, Section.OBJECTIVES, Section.MILESTONES, Section.OPPORTUNITIES)) {
            customer.put(section.name().toLowerCase(Locale.ROOT), store.rows(
                    "select * from " + section.table + " where " + OWNER + " and customer_id=? order by created_at desc,id",
                    context.tenant(), context.owner(), context.workspaceId(), id));
        }
        customer.put("tags", store.rows("""
                select ct.id,t.name from customer_tags ct join tags t
                    on t.id=ct.tag_id and t.tenant=ct.tenant and t.tenant_owner=ct.tenant_owner and t.workspace_id=ct.workspace_id
                where ct.tenant=? and ct.tenant_owner=? and ct.workspace_id=? and ct.customer_id=?
                order by t.name
                """, context.tenant(), context.owner(), context.workspaceId(), id));
        if (customer.get("categoryId") instanceof UUID categoryId) {
            customer.put("categoryName", store.scalar("select name from categories where " + OWNER + " and id=?",
                    String.class, context.tenant(), context.owner(), context.workspaceId(), categoryId));
        }
        if (scope.permissions(context).contains("financial.read") && scope.features(context).contains("FINANCIAL_CORE")) {
            customer.put("mrr", store.rows("select id,period_start,amount,billed_amount from customer_mrr_entries where " +
                    OWNER + " and customer_id=? order by period_start", context.tenant(), context.owner(), context.workspaceId(), id));
            customer.put("financial", store.row("""
                    select f.id,f.credit_limit,f.default_discount,f.preferred_payment_method,
                        f.payment_term_id,t.name as payment_term,f.preferred_due_day,
                        f.allow_credit,f.financial_blocked,f.financial_notes,f.minimum_mrr
                    from customer_financial_settings f left join customer_payment_terms t
                        on t.id=f.payment_term_id and t.tenant=f.tenant
                        and t.tenant_owner=f.tenant_owner and t.workspace_id=f.workspace_id
                    where f.tenant=? and f.tenant_owner=? and f.workspace_id=? and f.customer_id=?
                    """, context.tenant(), context.owner(), context.workspaceId(), id));
        }
    }

    Map<String, Object> save(UUID customerId, String sectionName, UUID itemId, Map<String, Object> input) {
        var section = Section.from(sectionName);
        var context = scope.workspace("customer.write", "SALES");
        if (section == Section.FINANCIAL || section == Section.MRR) {
            if (!scope.permissions(context).containsAll(Set.of("financial.read", "financial.write")) ||
                    !scope.features(context).contains("FINANCIAL_CORE")) throw ApiError.forbidden();
        }
        var customer = store.require("select id,person_type,is_default_consumer from customers where " + OWNER + " and id=? for update",
                context.tenant(), context.owner(), context.workspaceId(), customerId);

        if (section == Section.PROFILE && Boolean.TRUE.equals(customer.get("isDefaultConsumer")) &&
                !Set.of("email", "phone", "billingEmail", "mobilePhone", "whatsapp", "website", "preferredContactChannel").containsAll(input.keySet()))
            throw ApiError.conflict("O consumidor padrão é reservado a vendas sem identificação.");

        var values = new LinkedHashMap<String, Object>();
        input.forEach((key, raw) -> {
            var column = section.columns.get(key);
            if (column == null) throw ApiError.bad("Campo não reconhecido: " + key);
            values.put(column, parse(column, raw));
        });
        if (values.isEmpty() || section.required.stream().anyMatch(column ->
                (itemId == null || values.containsKey(column)) && values.get(column) == null)) {
            throw ApiError.bad("Preencha os campos obrigatórios.");
        }
        Map<String, Object> saved;
        if (section == Section.TAGS) {
            saved = saveTag(context, customerId, itemId, (String) values.get("name"));
        } else if (section == Section.PROFILE) {
            saved = saveProfile(context, customerId, customer, values);
        } else {
            if (section == Section.ADDRESSES && Boolean.TRUE.equals(values.get("is_primary"))) {
                store.update("update customer_addresses set is_primary=false,updated_at=now() where " + OWNER +
                                " and customer_id=? and is_primary",
                        context.tenant(), context.owner(), context.workspaceId(), customerId);
            }
            if (section == Section.FINANCIAL) {
                if (values.containsKey("payment_term")) {
                    String term = (String) values.remove("payment_term");
                    values.put("payment_term_id", term == null ? null : store.require("""
                            insert into customer_payment_terms (tenant, tenant_owner, workspace_id, name) values (?,?,?,?)
                            on conflict (tenant, workspace_id, name) do update set name=excluded.name returning id
                            """, context.tenant(), context.owner(), context.workspaceId(), term).get("id"));
                }
                store.update("""
                        insert into customer_financial_settings (tenant, tenant_owner, workspace_id, customer_id)
                        values (?,?,?,?) on conflict (customer_id) do nothing
                        """, context.tenant(), context.owner(), context.workspaceId(), customerId);
                saved = update(section.table, values, context, "customer_id=?", customerId);
            } else if (itemId != null) {
                saved = update(section.table, values, context, "customer_id=? and id=?", customerId, itemId);
            } else {
                values.put("customer_id", customerId);
                saved = store.insert(section.table, context, values.entrySet().stream()
                        .flatMap(entry -> java.util.stream.Stream.of(entry.getKey(), entry.getValue())).toArray());
            }
        }
        audit.record(context, "UPDATE_" + section.name(), "CUSTOMER", customerId);
        return saved;
    }

    private Map<String, Object> saveProfile(Scope.Context context, UUID id, Map<String, Object> customer,
                                            Map<String, Object> values) {
        if (values.containsKey("name") && values.get("name") == null) throw ApiError.bad("Informe o nome do cliente.");
        if (values.containsKey("status") && !List.of("ACTIVE", "ARCHIVED").contains(Objects.toString(values.get("status"), "")))
            throw ApiError.bad("Situação inválida.");
        var existing = store.require("select * from customer_details where " + OWNER + " and id=?",
                context.tenant(), context.owner(), context.workspaceId(), id);
        var documents = new LinkedHashMap<String, Object>();
        for (String column : List.of("document_number", "identity_document", "state_registration", "municipal_registration")) {
            if (values.containsKey(column)) documents.put(column, values.remove(column));
        }
        if (documents.containsKey("document_number")) {
            String number = SalesService.normalizeDocument((String) documents.get("document_number"));
            documents.put("document_number", number);
            documents.put("document_type", number == null ? null : number.length() == 11 ? "CPF" : "CNPJ");
        }
        Object type = documents.getOrDefault("document_type", existing.get("documentType"));
        Object person = values.getOrDefault("person_type", customer.get("personType"));
        if (("CPF".equals(type) && !"INDIVIDUAL".equals(person)) ||
                ("CNPJ".equals(type) && !"COMPANY".equals(person))) {
            throw ApiError.bad("O tipo de pessoa precisa corresponder ao documento cadastrado.");
        }
        if (type != null && !Set.of("CPF", "CNPJ").contains(type)) throw ApiError.bad("Tipo de documento inválido.");
        if (!values.isEmpty()) update("customers", values, context, "id=?", id);
        else if (!documents.isEmpty()) store.update("update customers set updated_at=now() where " + OWNER + " and id=?",
                context.tenant(), context.owner(), context.workspaceId(), id);
        if (!documents.isEmpty()) {
            store.update("""
                    insert into customer_documents (tenant, tenant_owner, workspace_id, customer_id)
                    values (?,?,?,?) on conflict (customer_id) do nothing
                    """, context.tenant(), context.owner(), context.workspaceId(), id);
            update("customer_documents", documents, context, "customer_id=?", id);
        }
        return store.require("select * from customer_details where " + OWNER + " and id=?",
                context.tenant(), context.owner(), context.workspaceId(), id);
    }

    private Map<String, Object> update(String table, Map<String, Object> values, Scope.Context context,
                                       String predicate, Object... ids) {
        var args = new ArrayList<>(values.values());
        args.addAll(List.of(context.tenant(), context.owner(), context.workspaceId()));
        args.addAll(Arrays.asList(ids));
        var set = String.join("=?,", values.keySet()) + "=?";
        return store.require("update " + table + " set " + set + ",updated_at=now() where " + OWNER +
                " and " + predicate + " returning *", args.toArray());
    }

    private Map<String, Object> saveTag(Scope.Context context, UUID customerId, UUID linkId, String name) {
        if (name == null) throw ApiError.bad("Informe o nome da tag.");
        UUID tagId = (UUID) store.require("""
                insert into tags (tenant, tenant_owner, workspace_id, name) values (?,?,?,?)
                on conflict (tenant, workspace_id, name) do update set name=excluded.name returning id
                """, context.tenant(), context.owner(), context.workspaceId(), name).get("id");
        if (linkId != null) {
            return update("customer_tags", Map.of("tag_id", tagId), context, "customer_id=? and id=?", customerId, linkId);
        }
        return store.require("""
                insert into customer_tags (tenant, tenant_owner, workspace_id, customer_id, tag_id)
                values (?,?,?,?,?) on conflict (customer_id, tag_id) do update set tag_id=excluded.tag_id returning *
                """, context.tenant(), context.owner(), context.workspaceId(), customerId, tagId);
    }

    private static String apiKey(String column) {
        var parts = column.split("_");
        var result = new StringBuilder(parts[0]);
        for (int i = 1; i < parts.length; i++) result.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
        return result.toString();
    }

    private static Object parse(String column, Object raw) {
        if (BOOLEAN_FIELDS.contains(column)) {
            if (raw instanceof Boolean) return raw;
            if ("true".equals(raw) || "false".equals(raw)) return Boolean.valueOf(raw.toString());
            throw ApiError.bad("Informe sim ou não para " + apiKey(column) + ".");
        }
        if (raw == null || raw instanceof String text && text.isBlank()) return null;
        if (!(raw instanceof String || raw instanceof Number)) throw ApiError.bad("Valor inválido para " + apiKey(column) + ".");
        String value = raw.toString().strip();
        try {
            if (DATE_FIELDS.contains(column)) {
                LocalDate date = LocalDate.parse(value);
                return "period_start".equals(column) ? date.withDayOfMonth(1) : date;
            }
            if (MONEY_FIELDS.contains(column)) {
                if (!value.matches("-?[0-9]{1,15}(\\.[0-9]{1,6})?")) throw new IllegalArgumentException();
                return new BigDecimal(value);
            }
            if (Set.of("preferred_due_day", "contact_cadence_days", "relationship_points", "risk_points").contains(column)) return Integer.valueOf(value);
            if (column.endsWith("_id")) return Scope.uuid(value);
            if (Set.of("url", "avatar_url", "website").contains(column)) {
                URI uri = URI.create(value);
                if (!Set.of("http", "https").contains(Objects.toString(uri.getScheme(), "")) ||
                        uri.getHost() == null || uri.getUserInfo() != null) throw new IllegalArgumentException();
            }
            if (Set.of("email", "billing_email").contains(column) && !value.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))
                throw new IllegalArgumentException();
            int maxLength = switch (column) {
                case "name" -> 160;
                case "email", "billing_email" -> 254;
                case "phone", "mobile_phone", "whatsapp" -> 40;
                case "address" -> 500;
                case "document_number", "identity_document", "state_registration", "municipal_registration" -> 32;
                default -> 4000;
            };
            if (value.length() > maxLength) throw new IllegalArgumentException();
            if (Set.of("email", "billing_email").contains(column)) return value.toLowerCase(Locale.ROOT);
            return value;
        } catch (IllegalArgumentException | DateTimeParseException error) {
            throw ApiError.bad("Valor inválido para " + apiKey(column) + ".");
        }
    }
}
