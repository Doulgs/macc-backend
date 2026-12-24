package com.andromeda.almach.identity;

import com.andromeda.almach.shared.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

@Service
class WorkspaceService {
    /** First digits of the IBGE city codes of each state. */
    private static final Map<String, String> STATE_CODES = Map.ofEntries(
            Map.entry("RO", "11"), Map.entry("AC", "12"), Map.entry("AM", "13"), Map.entry("RR", "14"), Map.entry("PA", "15"),
            Map.entry("AP", "16"), Map.entry("TO", "17"), Map.entry("MA", "21"), Map.entry("PI", "22"), Map.entry("CE", "23"),
            Map.entry("RN", "24"), Map.entry("PB", "25"), Map.entry("PE", "26"), Map.entry("AL", "27"), Map.entry("SE", "28"),
            Map.entry("BA", "29"), Map.entry("MG", "31"), Map.entry("ES", "32"), Map.entry("RJ", "33"), Map.entry("SP", "35"),
            Map.entry("PR", "41"), Map.entry("SC", "42"), Map.entry("RS", "43"), Map.entry("MS", "50"), Map.entry("MT", "51"),
            Map.entry("GO", "52"), Map.entry("DF", "53"));
    private final Scope scope;
    private final SqlStore store;
    private final Audit audit;

    WorkspaceService(Scope scope, SqlStore store, Audit audit) {
        this.scope = scope;
        this.store = store;
        this.audit = audit;
    }

    private static String zone(String value) {
        if (value == null) return "America/Sao_Paulo";
        try {
            return ZoneId.of(value).getId();
        } catch (DateTimeException error) {
            throw ApiError.bad("Fuso horário inválido.");
        }
    }

    private static String document(DocumentType type, String value) {
        if ((type == null) != (clean(value) == null)) {
            throw ApiError.bad("Informe o tipo e o número do documento.");
        }
        return type == null ? null : type.normalize(value);
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    @Transactional(readOnly = true)
    PageResponse<Map<String, Object>> list(int page, int size) {
        long offset = PageResponse.offset(page, size);
        var all = scope.workspaces(scope.account());
        return PageResponse.of(all.stream().skip(offset).limit(size).toList(), page, size, all.size());
    }

    @Transactional
    Map<String, Object> create(IdentityRequests.WorkspaceInput input) {
        var context = scope.account();
        if (!scope.accountAdmin(context) || !scope.features(context).contains("MULTI_WORKSPACE"))
            throw ApiError.forbidden();
        store.require("select id from accounts where id=? for update", context.tenant());
        verifyLimit(context, "MULTI_WORKSPACE", "maxWorkspaces",
                "select count(*) from workspaces where tenant=? and status='ACTIVE'");
        var workspace = create(context.tenant(), context.owner(), context.userId(), input, false);
        audit.record(context, "CREATE", "WORKSPACE", (UUID) workspace.get("id"));
        return workspace;
    }

    @Transactional(readOnly = true)
    Map<String, Object> detail(UUID id) {
        var context = scope.workspace("workspaces.manage", null);
        scope.validateWorkspace(context, id);
        return detail(context, id);
    }

    private Map<String, Object> detail(Scope.Context context, UUID id) {
        return store.require("""
                select id,legal_name,trade_name,person_type,document_type,document as document_number,
                       description,email,phone_number,phone_country_code,website,country,state,city,postal_code,
                       street,street_number,neighborhood,address_complement,state_registration,municipal_registration,
                       cnae,tax_regime,city_code,currency,timezone,decimal_places,is_primary,status
                from workspaces where tenant=? and tenant_owner=? and id=? and status='ACTIVE'
                """, context.tenant(), context.owner(), id);
    }

    @Transactional
    Map<String, Object> update(UUID id, IdentityRequests.WorkspacePatch patch) {
        var account = scope.account();
        if (!scope.accountAdmin(account)) throw ApiError.forbidden();
        var context = scope.workspace(account, id, "workspaces.read", null);
        apply(context, id, patch);
        audit.record(context, "UPDATE", "WORKSPACE", id);
        var result = detail(context, id);
        result.put("role", context.workspaceRole());
        return result;
    }

    private void apply(Scope.Context context, UUID id, IdentityRequests.WorkspacePatch patch) {
        if (patch.legalName() != null && patch.legalName().isBlank())
            throw ApiError.bad("Informe a razão social da empresa.");
        boolean updateDocument = patch.documentType() != null || patch.documentNumber() != null;
        String documentNumber = updateDocument ? document(patch.documentType(), patch.documentNumber()) : null;
        store.require("""
                update workspaces set legal_name=coalesce(?,legal_name),trade_name=nullif(btrim(coalesce(?,trade_name)),''),
                    document_type=case when ? then ? else document_type end,
                    document=case when ? then ? else document end,
                    person_type=nullif(coalesce(?,person_type),''),
                    description=nullif(btrim(coalesce(?,description)),''),
                    email=nullif(btrim(coalesce(?,email)),''),
                    phone_number=nullif(btrim(coalesce(?,phone_number)),''),
                    phone_country_code=nullif(btrim(coalesce(?,phone_country_code)),''),
                    website=nullif(btrim(coalesce(?,website)),''),
                    country=nullif(upper(btrim(coalesce(?,country))),''),
                    state=nullif(btrim(coalesce(?,state)),''),
                    city=nullif(btrim(coalesce(?,city)),''),
                    postal_code=nullif(btrim(coalesce(?,postal_code)),''),
                    street=nullif(btrim(coalesce(?,street)),''),
                    street_number=nullif(btrim(coalesce(?,street_number)),''),
                    neighborhood=nullif(btrim(coalesce(?,neighborhood)),''),
                    address_complement=nullif(btrim(coalesce(?,address_complement)),''),
                    state_registration=nullif(btrim(coalesce(?,state_registration)),''),
                    municipal_registration=nullif(btrim(coalesce(?,municipal_registration)),''),
                    cnae=nullif(btrim(coalesce(?,cnae)),''),
                    tax_regime=nullif(coalesce(?,tax_regime),''),city_code=nullif(coalesce(?,city_code),''),
                    timezone=coalesce(?,timezone),decimal_places=coalesce(?,decimal_places),updated_at=now()
                where tenant=? and tenant_owner=? and id=? and status='ACTIVE' returning id
                """, clean(patch.legalName()), patch.tradeName(),
                updateDocument, patch.documentType() == null ? null : patch.documentType().name(),
                updateDocument, documentNumber, patch.personType(), patch.description(), patch.email(),
                patch.phoneNumber(), patch.phoneCountryCode(), patch.website(), patch.country(), patch.state(), patch.city(),
                patch.postalCode(), patch.street(), patch.streetNumber(), patch.neighborhood(), patch.addressComplement(),
                patch.stateRegistration(), patch.municipalRegistration(), cnae(patch.cnae()),
                patch.taxRegime(), patch.cityCode(),
                patch.timezone() == null ? null : zone(patch.timezone()), patch.decimalPlaces(), context.tenant(), context.owner(), id);
        var saved = store.require("select state,city_code from workspaces where tenant=? and id=?", context.tenant(), id);
        String cityCode = (String) saved.get("cityCode");
        if (cityCode != null && !cityCode.startsWith(STATE_CODES.getOrDefault(String.valueOf(saved.get("state")), "-")))
            throw ApiError.invalid("O código IBGE do município não pertence ao estado informado.");
    }

    /** Class of the CNAE, stored as the seven digits that invoices use. */
    private static String cnae(String value) {
        if (value == null || value.isBlank()) return value;
        String digits = value.replaceAll("[\\s./-]", "");
        if (!digits.matches("[0-9]{7}")) throw ApiError.invalid("Informe o CNAE com sete dígitos.");
        return digits;
    }

    @Transactional
    void delete(UUID id) {
        var context = scope.account();
        if (!scope.accountAdmin(context)) throw ApiError.forbidden();
        store.require("select id from accounts where id=? for update", context.tenant());
        scope.workspace(context, id, "workspaces.read", null);
        var workspace = store.require("select is_primary from workspaces where tenant=? and id=? for update", context.tenant(), id);
        if (Boolean.TRUE.equals(workspace.get("isPrimary"))) {
            throw ApiError.conflict("A empresa principal não pode ser excluída.");
        }
        try {
            store.update("delete from customers where tenant=? and workspace_id=? and is_default_consumer", context.tenant(), id);
            store.update("delete from categories where tenant=? and workspace_id=?", context.tenant(), id);
            store.update("delete from workspace_members where tenant=? and workspace_id=?", context.tenant(), id);
            store.update("delete from workspaces where tenant=? and id=?", context.tenant(), id);
        } catch (org.springframework.dao.DataIntegrityViolationException error) {
            throw ApiError.conflict("A empresa possui registros vinculados.");
        }
        audit.record(context, "DELETE", "WORKSPACE", id);
    }

    Map<String, Object> create(UUID tenant, UUID owner, UUID userId, IdentityRequests.WorkspaceInput input, boolean primary) {
        var workspace = store.insert("workspaces", tenant, owner, null, "legal_name", input.legalName().strip(),
                "trade_name", clean(input.tradeName()), "document_type", input.documentType() == null ? null : input.documentType().name(),
                "document", document(input.documentType(), input.documentNumber()), "currency", "BRL",
                "timezone", zone(input.timezone()), "is_primary", primary);
        UUID id = (UUID) workspace.get("id");
        if (input.profile() != null) apply(new Scope.Context(tenant, owner, userId, id, "OWNER", "OWNER"), id, input.profile());
        store.insert("workspace_members", tenant, owner, id, "user_id", userId, "workspace_role", "OWNER");
        scope.bind(tenant, owner, id);
        var consumer = store.insert("customers", tenant, owner, id, "name", "Consumidor",
                "person_type", "INDIVIDUAL", "is_default_consumer", true);
        audit.record(new Scope.Context(tenant, owner, userId, id, "OWNER", "OWNER"),
                "CREATE", "CUSTOMER", (UUID) consumer.get("id"));
        store.update("""
                insert into categories (tenant,tenant_owner,workspace_id,name,kind)
                values (?,?,?,'Vendas','INCOME'), (?,?,?,'Serviços','INCOME'), (?,?,?,'Operacional','EXPENSE'),
                       (?,?,?,'Pessoal','EXPENSE'), (?,?,?,'Tributos','EXPENSE')
                """, tenant, owner, id, tenant, owner, id, tenant, owner, id, tenant, owner, id, tenant, owner, id);
        workspace.keySet().removeAll(java.util.List.of("tenant", "tenantOwner", "createdAt", "updatedAt"));
        workspace.put("documentNumber", workspace.remove("document"));
        workspace.put("role", "OWNER");
        return workspace;
    }

    /** A limit set in the platform console prevails over the one of the plan. */
    void verifyLimit(Scope.Context context, String feature, String key, String countSql) {
        var limit = store.row("""
                select coalesce(
                    (select limits_json ->> ? from account_features a join almach_feature_catalog() f on f.id=a.feature_id
                     where a.tenant=? and f.feature_key=?),
                    (select case ? when 'maxSeats' then p.max_seats else p.max_workspaces end::text
                     from subscriptions s join plans p on p.code=s.plan_code
                     where s.tenant=? and s.status<>'EXEMPT' and ?)) as cap
                """, key, context.tenant(), feature, key, context.tenant(), scope.billingEnabled());
        if (limit == null || limit.get("cap") == null) return;
        long max;
        try {
            max = Long.parseLong(limit.get("cap").toString());
        } catch (NumberFormatException error) {
            throw ApiError.conflict("Limite do plano inválido.");
        }
        if (store.scalar(countSql, Long.class, context.tenant()) >= max) {
            throw ApiError.conflict("Limite do plano atingido.");
        }
    }
}
