package com.andromeda.almach.shared;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.*;

@Component
public class Scope {
    private static final Set<String> READ = Set.of("financial.read", "budget.read", "sales.read", "customer.read",
            "catalog.read", "dashboard.read", "reports.read", "workflows.read", "workspaces.read", "messages.read");
    private static final Set<String> SALES_READ = Set.of("sales.read", "customer.read", "catalog.read",
            "dashboard.read", "workspaces.read", "messages.read");
    private static final Set<String> FINANCE = Set.of("financial.write", "transactions.confirm", "transactions.reverse",
            "transfers.create", "budget.write", "budget.submit", "reports.export", "messages.write");
    private static final Set<String> SALES = Set.of("sales.write", "sales.confirm", "sales.cancel",
            "customer.write", "catalog.write", "messages.write");
    private static final Set<String> ADMIN = Set.of("budget.approve", "workflows.write", "workflows.publish",
            "users.invite", "users.read", "users.manage", "messages.manage");
    private final SqlStore store;
    private final TrustedBrand brand;
    private final HttpServletRequest request;
    private final boolean requireVerification;
    private final boolean billingEnabled;

    public Scope(SqlStore store, TrustedBrand brand, HttpServletRequest request,
                 @Value("${almach.require-email-verification}") boolean requireVerification,
                 @Value("${almach.billing.stripe-key}") String stripeKey) {
        this.store = store;
        this.brand = brand;
        this.request = request;
        this.requireVerification = requireVerification;
        this.billingEnabled = !stripeKey.isBlank();
    }

    public static UUID uuid(String value) {
        try {
            return Identifiers.parse(value);
        } catch (IllegalArgumentException | NullPointerException error) {
            throw ApiError.bad("Identificador inválido.");
        }
    }

    public void bind(UUID tenant, UUID owner, UUID workspace) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Tenant scope requires an active transaction");
        }
        store.row("""
                select set_config('app.tenant_id', ?, true), set_config('app.tenant_owner_id', ?, true),
                    set_config('app.workspace_id', ?, true)
                """, tenant.toString(), owner.toString(), workspace == null ? "" : workspace.toString());
    }

    public void authenticateEmail(String email) {
        store.row("select set_config('app.auth_email', ?, true)", email);
    }

    public void authenticateUser(UUID userId) {
        store.row("select set_config('app.auth_user_id', ?, true)", userId.toString());
    }

    public void authenticateSubject(String subject) {
        store.row("select set_config('app.auth_subject', ?, true)", subject);
    }

    public void authenticateToken(String hash) {
        store.row("select set_config('app.auth_token', ?, true)", hash);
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
                      and s.credential_version=u.session_version)
                """, tenant, user, jwt.getClaimAsString("version") == null ? -1 : Integer.valueOf(jwt.getClaimAsString("version")), family);
        if (membership == null) throw ApiError.unauthorized();
        authenticateUser(user);
        request.setAttribute("almach.emailVerified", membership.get("emailVerifiedAt") != null);
        boolean readOnly = subscription(tenant).readOnly();
        request.setAttribute("almach.readOnly", readOnly);
        if (readOnly && !allowedWhenReadOnly()) {
            throw new ApiError(HttpStatus.PAYMENT_REQUIRED, "SUBSCRIPTION_REQUIRED",
                    "A conta está em modo somente leitura. Assine um plano ou regularize o pagamento para continuar.");
        }
        return new Context(tenant, owner, user, null, null, (String) membership.get("membershipRole"));
    }

    public Context workspace(String permission, String feature) {
        Context account = account();
        return workspace(account, requestedWorkspace(), permission, feature);
    }

    public Context workspace(Context account, UUID workspace, String permission, String feature) {
        List<Map<String, Object>> choices = workspace == null ? workspaces(account) : store.rows("""
                select c.id, uc.workspace_role as role from workspaces c join workspace_members uc on uc.workspace_id=c.id
                where c.tenant=? and uc.user_id=? and c.id=? and c.status='ACTIVE' and uc.status='ACTIVE'
                """, account.tenant(), account.userId(), workspace);
        if (choices.isEmpty()) throw ApiError.forbidden();
        var selected = choices.getFirst();
        var context = new Context(account.tenant(), account.owner(), account.userId(), (UUID) selected.get("id"),
                (String) selected.get("role"), account.membershipRole());
        if (feature != null && !features(context).contains(feature)) throw ApiError.forbidden();
        if (permission != null && !permissions(context).contains(permission)) throw ApiError.forbidden();
        bind(context.tenant(), context.owner(), context.workspaceId());
        return context;
    }

    public List<Map<String, Object>> workspaces(Context account) {
        return store.rows("""
                select c.id,c.legal_name,c.trade_name,c.document_type,c.document as document_number,c.currency,c.timezone,c.decimal_places,
                       c.is_primary,c.status,uc.workspace_role as role
                from workspaces c join workspace_members uc on uc.workspace_id=c.id
                where c.tenant=? and uc.user_id=? and c.status='ACTIVE' and uc.status='ACTIVE'
                order by c.is_primary desc,c.legal_name,c.id
                """, account.tenant(), account.userId());
    }

    public boolean billingEnabled() {
        return billingEnabled;
    }

    /** Payment state of the account. Without billing configured, no account is restricted. */
    public Subscription subscription(UUID tenant) {
        var row = store.row("""
                select status,trial_ends_at,status in ('EXEMPT','ACTIVE') or (status='TRIALING' and trial_ends_at>now()) as paid
                from subscriptions where tenant=?
                """, tenant);
        if (!billingEnabled) return new Subscription("EXEMPT", null, false);
        if (row == null) return new Subscription("CANCELED", null, true);
        return new Subscription((String) row.get("status"), (Instant) row.get("trialEndsAt"), !Boolean.TRUE.equals(row.get("paid")));
    }

    /** Reading, exporting, paying, and reducing the use of the account stay available without a paid subscription. */
    private boolean allowedWhenReadOnly() {
        String method = request.getMethod();
        String path = request.getRequestURI();
        return Set.of("GET", "HEAD").contains(method) || path.startsWith("/api/v1/auth/") || path.startsWith("/api/v1/billing")
                || path.equals("/api/v1/exports") || path.startsWith("/api/v1/memberships/")
                || (method.equals("DELETE") && path.startsWith("/api/v1/workspaces/"));
    }

    /** Features turned on for the account that are also part of its plan. */
    public Set<String> features(Context context) {
        var rows = store.rows("""
                select f.feature_key from account_features a join almach_feature_catalog() f on f.id=a.feature_id
                where a.tenant=? and a.enabled and (a.expires_at is null or a.expires_at>now())
                  and (not ? or exists (
                    select 1 from subscriptions s left join plan_features p on p.plan_code=s.plan_code and p.feature_key=f.feature_key
                    where s.tenant=a.tenant and (s.status='EXEMPT' or p.feature_key is not null)))
                order by f.feature_key
                """, context.tenant(), billingEnabled);
        Set<String> result = new LinkedHashSet<>();
        rows.forEach(feature -> result.add((String) feature.get("featureKey")));
        return result;
    }

    public Set<String> permissions(Context context) {
        Set<String> result = new LinkedHashSet<>();
        if (accountAdmin(context)) result.add("workspaces.manage");
        if ("OWNER".equals(context.membershipRole())
                && context.tenant().equals(UUID.fromString("019aa000-0000-7000-8000-000000000002")))
            result.add("platform.read");
        if (context.workspaceRole() == null) return result;
        String role = context.workspaceRole();
        result.addAll(role.equals("SALES") ? SALES_READ : READ);
        if (Boolean.TRUE.equals(request.getAttribute("almach.readOnly"))) {
            if (List.of("OWNER", "ADMIN").contains(role)) result.addAll(Set.of("users.read", "users.manage"));
            if (List.of("OWNER", "ADMIN", "FINANCE").contains(role)) result.add("reports.export");
            return result;
        }
        if (List.of("OWNER", "ADMIN").contains(role)) result.addAll(Set.of("users.invite", "users.read", "users.manage"));
        if (requireVerification && !Boolean.TRUE.equals(request.getAttribute("almach.emailVerified"))) return result;
        switch (role) {
            case "OWNER", "ADMIN" -> {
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

    public UUID requestedWorkspace() {
        String value = request.getHeader("X-Workspace-Id");
        String query = request.getParameter("workspaceId");
        if (value != null && query != null && !value.equals(query)) throw ApiError.bad("Empresas divergentes.");
        return value == null && query == null ? null : uuid(value == null ? query : value);
    }

    public void validateWorkspace(Context context, UUID candidate) {
        if (candidate != null && !candidate.equals(context.workspaceId())) throw ApiError.forbidden();
    }

    public record Subscription(String status, Instant trialEndsAt, boolean readOnly) {
    }

    public record Context(UUID tenant, UUID owner, UUID userId, UUID workspaceId,
                          String workspaceRole, String membershipRole) {
    }
}
