package com.andromeda.almach.shared;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.*;

@Component
public class Scope {
    private static final Set<String> READ = Set.of("financial.read", "budget.read", "sales.read", "customer.read",
            "catalog.read", "dashboard.read", "reports.read", "workflows.read", "companies.read");
    private static final Set<String> SALES_READ = Set.of("sales.read", "customer.read", "catalog.read",
            "dashboard.read", "companies.read");
    private static final Set<String> FINANCE = Set.of("financial.write", "transactions.confirm", "transactions.reverse",
            "transfers.create", "budget.write", "budget.submit", "reports.export");
    private static final Set<String> SALES = Set.of("sales.write", "sales.confirm", "sales.cancel",
            "customer.write", "catalog.write");
    private static final Set<String> ADMIN = Set.of("budget.approve", "workflows.write", "workflows.publish",
            "users.invite", "users.read", "users.manage");
    private final SqlStore store;
    private final TrustedBrand brand;
    private final HttpServletRequest request;
    private final boolean requireVerification;
    public Scope(SqlStore store, TrustedBrand brand, HttpServletRequest request,
                 @Value("${almach.require-email-verification}") boolean requireVerification) {
        this.store = store;
        this.brand = brand;
        this.request = request;
        this.requireVerification = requireVerification;
    }

    public static UUID uuid(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException | NullPointerException error) {
            throw ApiError.bad("Identificador inválido.");
        }
    }

    public void bind(UUID tenant, UUID owner, UUID company) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Tenant scope requires an active transaction");
        }
        store.row("""
                select set_config('app.tenant_id', ?, true), set_config('app.tenant_owner_id', ?, true),
                    set_config('app.company_id', ?, true)
                """, tenant.toString(), owner.toString(), company == null ? "" : company.toString());
    }

    public Context account() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof Jwt jwt)) {
            throw ApiError.unauthorized();
        }
        UUID tenant = uuid(jwt.getClaimAsString("tenant"));
        UUID owner = uuid(jwt.getClaimAsString("owner"));
        UUID user = uuid(jwt.getSubject());
        UUID family = uuid(jwt.getClaimAsString("family"));
        if (!owner.equals(brand.resolve(request).get("id"))) throw ApiError.unauthorized();
        bind(tenant, owner, null);
        var membership = store.row("""
                select m.membership_role, u.email_verified_at
                from accounts_users m join users u on u.id=m.user_id join accounts a on a.id=m.account_id
                where m.tenant=? and m.user_id=? and m.status='ACTIVE' and u.status='ACTIVE' and a.status='ACTIVE'
                  and u.session_version=? and exists (
                    select 1 from refresh_sessions s where s.tenant=m.tenant and s.user_id=u.id and s.family_id=?
                      and s.revoked_at is null and s.rotated_at is null and s.expires_at>now()
                      and s.credential_version=coalesce((select i.credential_version from login_identities i where i.id=u.login_identity_id),0))
                """, tenant, user, jwt.getClaimAsString("version") == null ? -1 : Integer.valueOf(jwt.getClaimAsString("version")), family);
        if (membership == null) throw ApiError.unauthorized();
        request.setAttribute("almach.emailVerified", membership.get("emailVerifiedAt") != null);
        return new Context(tenant, owner, user, null, null, (String) membership.get("membershipRole"));
    }

    public Context company(String permission, String feature) {
        Context account = account();
        return company(account, requestedCompany(), permission, feature);
    }

    public Context company(Context account, UUID company, String permission, String feature) {
        List<Map<String, Object>> choices = company == null ? companies(account) : store.rows("""
                select c.id, uc.company_role as role from companies c join users_companies uc on uc.company_id=c.id
                where c.tenant=? and uc.user_id=? and c.id=? and c.status='ACTIVE' and uc.status='ACTIVE'
                """, account.tenant(), account.userId(), company);
        if (choices.isEmpty()) throw ApiError.forbidden();
        var selected = choices.getFirst();
        var context = new Context(account.tenant(), account.owner(), account.userId(), (UUID) selected.get("id"),
                (String) selected.get("role"), account.membershipRole());
        if (feature != null && !features(context).contains(feature)) throw ApiError.forbidden();
        if (permission != null && !permissions(context).contains(permission)) throw ApiError.forbidden();
        bind(context.tenant(), context.owner(), context.companyId());
        return context;
    }

    public List<Map<String, Object>> companies(Context account) {
        return store.rows("""
                select c.id,c.legal_name,c.trade_name,c.document_type,c.document_number,c.currency,c.timezone,
                       c.is_primary,c.status,uc.company_role as role
                from companies c join users_companies uc on uc.company_id=c.id
                where c.tenant=? and uc.user_id=? and c.status='ACTIVE' and uc.status='ACTIVE'
                order by c.is_primary desc,c.legal_name,c.id
                """, account.tenant(), account.userId());
    }

    public Set<String> features(Context context) {
        var rows = store.rows("""
                select f.feature_key from account_features a join almach_feature_catalog() f on f.id=a.feature_id
                where a.tenant=? and a.enabled and (a.expires_at is null or a.expires_at>now()) order by f.feature_key
                """, context.tenant());
        Set<String> result = new LinkedHashSet<>();
        rows.forEach(feature -> result.add((String) feature.get("featureKey")));
        return result;
    }

    public Set<String> permissions(Context context) {
        Set<String> result = new LinkedHashSet<>();
        if (accountAdmin(context)) result.add("companies.manage");
        if ("OWNER".equals(context.membershipRole())
                && context.tenant().equals(UUID.fromString("019aa000-0000-7000-8000-000000000002")))
            result.add("platform.read");
        if (context.companyRole() == null) return result;
        String role = context.companyRole();
        result.addAll(role.equals("SALES") ? SALES_READ : READ);
        if (role.equals("ADMIN")) result.addAll(Set.of("users.invite", "users.read", "users.manage"));
        if (requireVerification && !Boolean.TRUE.equals(request.getAttribute("almach.emailVerified"))) return result;
        switch (role) {
            case "ADMIN" -> {
                result.addAll(FINANCE);
                result.addAll(SALES);
                result.addAll(ADMIN);
            }
            case "FINANCE" -> {
                result.addAll(FINANCE);
                result.addAll(Set.of("customer.write", "catalog.write"));
            }
            case "SALES" -> result.addAll(SALES);
            default -> {
            }
        }
        return result;
    }

    public boolean accountAdmin(Context context) {
        return List.of("OWNER", "ADMIN").contains(context.membershipRole());
    }

    public UUID requestedCompany() {
        String value = request.getHeader("X-Company-Id");
        String query = request.getParameter("companyId");
        if (value != null && query != null && !value.equals(query)) throw ApiError.bad("Empresas divergentes.");
        return value == null && query == null ? null : uuid(value == null ? query : value);
    }

    public void validateCompany(Context context, UUID candidate) {
        if (candidate != null && !candidate.equals(context.companyId())) throw ApiError.forbidden();
    }

    public record Context(UUID tenant, UUID owner, UUID userId, UUID companyId,
                          String companyRole, String membershipRole) {
    }
}
