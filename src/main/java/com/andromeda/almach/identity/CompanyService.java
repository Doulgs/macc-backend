package com.andromeda.almach.identity;

import com.andromeda.almach.shared.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

@Service
class CompanyService {
    private final Scope scope;
    private final SqlStore store;
    private final Audit audit;

    CompanyService(Scope scope, SqlStore store, Audit audit) {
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

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    @Transactional(readOnly = true)
    PageResponse<Map<String, Object>> list(int page, int size) {
        long offset = PageResponse.offset(page, size);
        var all = scope.companies(scope.account());
        return PageResponse.of(all.stream().skip(offset).limit(size).toList(), page, size, all.size());
    }

    @Transactional
    Map<String, Object> create(IdentityRequests.CompanyInput input) {
        var context = scope.account();
        if (!scope.accountAdmin(context) || !scope.features(context).contains("MULTI_COMPANY"))
            throw ApiError.forbidden();
        store.require("select id from accounts where id=? for update", context.tenant());
        verifyLimit(context, "MULTI_COMPANY", "maxCompanies",
                "select count(*) from companies where tenant=? and status='ACTIVE'");
        var company = create(context.tenant(), context.owner(), context.userId(), input, false);
        audit.record(context, "CREATE", "COMPANY", (UUID) company.get("id"));
        return company;
    }

    @Transactional
    Map<String, Object> update(UUID id, IdentityRequests.CompanyPatch patch) {
        var context = scope.account();
        if (!scope.accountAdmin(context)) throw ApiError.forbidden();
        scope.company(context, id, "companies.read", null);
        if (patch.legalName() != null && patch.legalName().isBlank())
            throw ApiError.bad("Nome da empresa obrigatório.");
        store.require("""
                        update companies set legal_name=coalesce(?,legal_name),trade_name=coalesce(?,trade_name),
                            document_type=coalesce(?,document_type),document_number=coalesce(?,document_number),
                            timezone=coalesce(?,timezone),updated_at=now()
                        where tenant=? and id=? and status='ACTIVE' returning id
                        """, clean(patch.legalName()), clean(patch.tradeName()), clean(patch.documentType()), clean(patch.documentNumber()),
                patch.timezone() == null ? null : zone(patch.timezone()), context.tenant(), id);
        audit.record(context, "UPDATE", "COMPANY", id);
        return scope.companies(context).stream().filter(item -> id.equals(item.get("id"))).findFirst().orElseThrow(ApiError::missing);
    }

    @Transactional
    void archive(UUID id) {
        var context = scope.account();
        if (!scope.accountAdmin(context)) throw ApiError.forbidden();
        store.require("select id from accounts where id=? for update", context.tenant());
        var company = scope.company(context, id, "companies.read", null);
        var archived = store.row("""
                update companies set status='ARCHIVED',updated_at=now()
                where tenant=? and id=? and status='ACTIVE' and not is_primary returning id
                """, company.tenant(), id);
        if (archived == null) throw ApiError.conflict("O workspace principal não pode ser excluído.");
        audit.record(company, "ARCHIVE", "COMPANY", id);
    }

    Map<String, Object> create(UUID tenant, UUID owner, UUID userId, IdentityRequests.CompanyInput input, boolean primary) {
        var company = store.insert("companies", tenant, owner, null, "legal_name", input.legalName().strip(),
                "trade_name", clean(input.tradeName()), "document_type", clean(input.documentType()),
                "document_number", clean(input.documentNumber()), "currency", "BRL",
                "timezone", zone(input.timezone()), "is_primary", primary);
        UUID id = (UUID) company.get("id");
        store.insert("users_companies", tenant, owner, id, "user_id", userId, "company_role", "ADMIN");
        scope.bind(tenant, owner, id);
        store.update("""
                insert into financial_categories (tenant,tenant_owner,company_id,name,kind)
                values (?,?,?,'Vendas','INCOME'), (?,?,?,'Serviços','INCOME'), (?,?,?,'Operacional','EXPENSE'),
                       (?,?,?,'Pessoal','EXPENSE'), (?,?,?,'Tributos','EXPENSE')
                """, tenant, owner, id, tenant, owner, id, tenant, owner, id, tenant, owner, id, tenant, owner, id);
        company.keySet().removeAll(java.util.List.of("tenant", "tenantOwner", "createdAt", "updatedAt"));
        company.put("role", "ADMIN");
        return company;
    }

    void verifyLimit(Scope.Context context, String feature, String key, String countSql) {
        var limit = store.row("""
                select limits_json ->> ? as cap from account_features a join almach_feature_catalog() f on f.id=a.feature_id
                where a.tenant=? and f.feature_key=?
                """, key, context.tenant(), feature);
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
