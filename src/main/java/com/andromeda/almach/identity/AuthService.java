package com.andromeda.almach.identity;

import com.andromeda.almach.shared.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
class AuthService {
    private static final int ACCESS_TTL = 600;
    private static final int REFRESH_DAYS = 14;
    private static final String USER_AUTH = """
            select u.id,u.password_hash,u.session_version,u.email_verified_at
            from users u join accounts_users m on m.user_id=u.id
            where u.tenant=? and u.normalized_email=? and u.status='ACTIVE' and m.status='ACTIVE'
            """;
    private final SqlStore store;
    private final Scope scope;
    private final TrustedBrand brand;
    private final PasswordEncoder passwords;
    private final JwtEncoder jwt;
    private final CompanyService companies;
    private final EmailOutbox mail;
    private final Audit audit;
    private final String frontend;
    private final String dummyPassword;
    AuthService(SqlStore store, Scope scope, TrustedBrand brand, PasswordEncoder passwords, JwtEncoder jwt,
                CompanyService companies, EmailOutbox mail, Audit audit,
                @Value("${almach.frontend-url}") String frontend) {
        this.store = store;
        this.scope = scope;
        this.brand = brand;
        this.passwords = passwords;
        this.jwt = jwt;
        this.companies = companies;
        this.mail = mail;
        this.audit = audit;
        this.frontend = frontend.replaceAll("/+$", "");
        this.dummyPassword = passwords.encode(Tokens.generate());
    }

    static void validatePassword(String value) {
        if (value.getBytes(StandardCharsets.UTF_8).length > 72 || value.length() < 10) {
            throw ApiError.bad("Use pelo menos 10 caracteres e no máximo 72 bytes na senha.");
        }
    }

    static String normalizedEmail(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private static String slug(String name) {
        String value = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (value.isBlank()) return "empresa";
        return value.substring(0, Math.min(64, value.length())).replaceAll("-$", "");
    }

    @Transactional
    Session register(IdentityRequests.Register input, HttpServletRequest request, String key) {
        validatePassword(input.password());
        UUID owner = (UUID) brand.resolve(request).get("id");
        UUID tenant = newId();
        String email = normalizedEmail(input.email());
        String slug = slug(input.company().legalName());
        String requestHash = Tokens.hash(store.json(List.of(input.fullName(), email, input.company())));
        if (key != null) {
            if (key.isBlank() || key.length() > 180) throw ApiError.bad("Chave de idempotência inválida.");
            String unique = Tokens.hash(owner + ":register:" + key);
            store.row("select pg_advisory_xact_lock(hashtextextended(?,0))", unique);
            var existing = store.row("select * from almach_registration(?,?)", owner, key);
            if (existing != null) {
                UUID existingId = (UUID) existing.get("id");
                scope.bind(existingId, owner, null);
                var user = store.row(USER_AUTH, existingId, email);
                var prior = store.row("select payload_hash from idempotency_keys where tenant=? and endpoint='REGISTER' and key=?",
                        existingId, key);
                if (user == null || prior == null || !requestHash.equals(prior.get("payloadHash"))
                        || !passwords.matches(input.password(), user.get("passwordHash").toString())) {
                    throw ApiError.conflict("Chave de cadastro já usada com outros dados.");
                }
                return newSession(new Workspace(existingId, owner, (String) existing.get("slug")), user, newId(), Instant.now().plus(REFRESH_DAYS, ChronoUnit.DAYS));
            }
        }
        store.row("select pg_advisory_xact_lock(hashtextextended(?,0))", "register:slug:" + slug);
        if (Boolean.TRUE.equals(store.scalar("select almach_slug_taken(?)", Boolean.class, slug))) {
            slug += "-" + tenant.toString().substring(24);
        }
        var workspace = new Workspace(tenant, owner, slug);
        scope.bind(tenant, owner, null);
        store.row("select almach_provision_account(?,?,?,?)",
                tenant, owner, input.company().legalName().strip(), slug);
        var user = createUser(workspace, input.fullName(), email, input.password(), "OWNER", false);
        UUID userId = (UUID) user.get("id");
        var company = companies.create(tenant, owner, userId, input.company(), true);
        store.update("""
                insert into account_features (tenant,tenant_owner,account_id,feature_id,enabled)
                select ?,?,?,id,default_enabled from almach_feature_catalog()
                """, tenant, owner, tenant);
        sendChallenge(workspace, user, email, false, request);
        if (key != null) {
            store.insert("idempotency_keys", tenant, owner, null, "key", key, "actor_user_id", userId,
                    "endpoint", "REGISTER", "payload_hash", requestHash, "response_status", 201);
        }
        audit.record(new Scope.Context(tenant, owner, userId, (UUID) company.get("id"), "ADMIN", "OWNER"),
                "REGISTER", "ACCOUNT", tenant);
        return newSession(workspace, user, newId(), Instant.now().plus(REFRESH_DAYS, ChronoUnit.DAYS));
    }

    @Transactional
    Session login(IdentityRequests.Login input, HttpServletRequest request) {
        if (input.password().getBytes(StandardCharsets.UTF_8).length > 72) throw ApiError.unauthorized();
        var workspace = find(input.workspaceSlug(), request);
        Map<String, Object> user = workspace == null ? null : store.row(USER_AUTH, workspace.id(), normalizedEmail(input.email()));
        boolean matches = passwords.matches(input.password(), user == null ? dummyPassword : user.get("passwordHash").toString());
        if (user == null || !matches) throw ApiError.unauthorized();
        store.update("update users set last_login_at=now(),updated_at=now() where tenant=? and id=?", workspace.id(), user.get("id"));
        return newSession(workspace, user, newId(), Instant.now().plus(REFRESH_DAYS, ChronoUnit.DAYS));
    }

    @Transactional(noRollbackFor = ApiError.class)
    Session refresh(IdentityRequests.Refresh input, HttpServletRequest request) {
        var workspace = find(input.workspaceSlug(), request);
        if (workspace == null) throw ApiError.unauthorized();
        String hash = Tokens.hash(input.refreshToken());
        var previous = store.row("select user_id from refresh_sessions where tenant=? and token_hash=?", workspace.id(), hash);
        if (previous == null) throw ApiError.unauthorized();
        var user = store.row("""
                select u.id,u.session_version from users u join accounts_users m on m.user_id=u.id
                where u.tenant=? and u.id=? and u.status='ACTIVE' and m.status='ACTIVE' for update of u
                """, workspace.id(), previous.get("userId"));
        if (user == null) throw ApiError.unauthorized();
        var session = store.require("select id,family_id,expires_at,revoked_at,rotated_at from refresh_sessions where tenant=? and token_hash=? for update",
                workspace.id(), hash);
        if (session.get("revokedAt") != null) throw ApiError.unauthorized();
        UUID family = (UUID) session.get("familyId");
        if (session.get("rotatedAt") != null) {
            store.update("update refresh_sessions set revoked_at=now(),updated_at=now() where tenant=? and family_id=?",
                    workspace.id(), family);
            throw ApiError.unauthorized();
        }
        Instant expires = (Instant) session.get("expiresAt");
        if (!expires.isAfter(Instant.now())) throw ApiError.unauthorized();
        store.update("update refresh_sessions set rotated_at=now(),updated_at=now() where tenant=? and id=?",
                workspace.id(), session.get("id"));
        return newSession(workspace, user, family, expires);
    }

    @Transactional
    void logout(IdentityRequests.Logout input) {
        var context = scope.account();
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        var token = (org.springframework.security.oauth2.jwt.Jwt) auth.getPrincipal();
        UUID family = Scope.uuid(token.getClaimAsString("family"));
        store.update("update refresh_sessions set revoked_at=now(),updated_at=now() where tenant=? and user_id=? and family_id=?",
                context.tenant(), context.userId(), family);
    }

    @Transactional(readOnly = true)
    Map<String, Object> me() {
        var account = scope.account();
        var options = scope.companies(account);
        UUID intended = scope.requestedCompany();
        var active = options.isEmpty() ? account : scope.company(account, intended, null, null);
        if (intended != null && active.companyId() == null) throw ApiError.forbidden();
        var user = store.require("select id,full_name,email,email_verified_at from users where tenant=? and id=?",
                account.tenant(), account.userId());
        var profile = new java.util.LinkedHashMap<String, Object>();
        profile.put("user", user);
        profile.put("account", store.require("select id,name,slug from accounts where id=?", account.tenant()));
        profile.put("companies", options);
        profile.put("activeCompanyId", active.companyId());
        profile.put("membershipRole", account.membershipRole());
        profile.put("permissions", scope.permissions(active));
        profile.put("features", scope.features(account));
        return profile;
    }

    @Transactional
    void requestEmail(IdentityRequests.EmailAction input, HttpServletRequest request, boolean reset) {
        var workspace = find(input.workspaceSlug(), request);
        if (workspace == null) return;
        String email = normalizedEmail(input.email());
        var user = store.row(USER_AUTH, workspace.id(), email);
        if (user != null && (reset || user.get("emailVerifiedAt") == null))
            sendChallenge(workspace, user, email, reset, request);
    }

    @Transactional
    void reset(IdentityRequests.Reset input, HttpServletRequest request) {
        validatePassword(input.password());
        var workspace = find(input.workspaceSlug(), request);
        UUID user = useChallenge(workspace, input.token(), "password_reset_tokens");
        store.update("update users set password_hash=?,session_version=session_version+1,updated_at=now() where tenant=? and id=?",
                passwords.encode(input.password()), workspace.id(), user);
        store.update("update refresh_sessions set revoked_at=now(),updated_at=now() where tenant=? and user_id=? and revoked_at is null",
                workspace.id(), user);
        store.update("update password_reset_tokens set used_at=now(),updated_at=now() where tenant=? and user_id=? and used_at is null",
                workspace.id(), user);
    }

    @Transactional
    void verify(IdentityRequests.Verify input, HttpServletRequest request) {
        var workspace = find(input.workspaceSlug(), request);
        UUID user = useChallenge(workspace, input.token(), "email_verification_tokens");
        store.update("update users set email_verified_at=coalesce(email_verified_at,now()),updated_at=now() where tenant=? and id=?",
                workspace.id(), user);
    }

    private UUID useChallenge(Workspace workspace, String token, String table) {
        if (workspace == null) throw ApiError.bad("Link expirado ou inválido.");
        String hash = Tokens.hash(token);
        var candidate = store.row("select user_id from " + table + " where tenant=? and token_hash=?", workspace.id(), hash);
        if (candidate == null) throw ApiError.bad("Link expirado ou inválido.");
        store.require("select id from users where tenant=? and id=? for update", workspace.id(), candidate.get("userId"));
        var challenge = store.row("update " + table + " set used_at=now(),updated_at=now() where tenant=? and token_hash=?"
                + " and used_at is null and expires_at>now() returning user_id", workspace.id(), hash);
        if (challenge == null) throw ApiError.bad("Link expirado ou inválido.");
        return (UUID) challenge.get("userId");
    }

    private void sendChallenge(Workspace workspace, Map<String, Object> user, String email, boolean reset, HttpServletRequest request) {
        String raw = Tokens.generate();
        String table = reset ? "password_reset_tokens" : "email_verification_tokens";
        store.insert(table, workspace.id(), workspace.owner(), null, "user_id", user.get("id"),
                "token_hash", Tokens.hash(raw), "expires_at", Instant.now().plus(reset ? 30 : 1440, ChronoUnit.MINUTES));
        String path = reset ? "/redefinir-senha" : "/verificar-email";
        mail.enqueue(workspace.id(), workspace.owner(), "USER", (UUID) user.get("id"), email,
                reset ? "Redefina sua senha no HourTech" : "Confirme seu e-mail no HourTech",
                brand.frontendOrigin(request, frontend) + path + "?token=" + raw + "&workspace=" + workspace.slug());
    }

    Workspace find(String slug, HttpServletRequest request) {
        UUID owner = (UUID) brand.resolve(request).get("id");
        var row = store.row("select * from almach_workspace(?,?)", slug.strip().toLowerCase(Locale.ROOT), owner);
        if (row == null) return null;
        var workspace = new Workspace((UUID) row.get("id"), owner, (String) row.get("slug"));
        scope.bind(workspace.id(), workspace.owner(), null);
        return workspace;
    }

    Map<String, Object> createUser(Workspace workspace, String name, String email, String password, String role, boolean verified) {
        var user = store.insert("users", workspace.id(), workspace.owner(), null,
                "full_name", name.strip(), "email", email, "normalized_email", email,
                "password_hash", passwords.encode(password), "email_verified_at", verified ? Instant.now() : null);
        store.insert("accounts_users", workspace.id(), workspace.owner(), null, "account_id", workspace.id(),
                "user_id", user.get("id"), "membership_role", role, "is_owner", role.equals("OWNER"),
                "invited_at", role.equals("OWNER") ? null : Instant.now());
        return user;
    }

    Session issueForInvite(Workspace workspace, Map<String, Object> user, UUID company) {
        Session session = newSession(workspace, user, newId(), Instant.now().plus(REFRESH_DAYS, ChronoUnit.DAYS));
        return new Session(session.accessToken(), session.refreshToken(), session.expiresIn(), session.workspaceSlug(), company);
    }

    boolean validPassword(String value, String hash) {
        validatePassword(value);
        return passwords.matches(value, hash);
    }

    private Session newSession(Workspace workspace, Map<String, Object> user, UUID family, Instant refreshExpires) {
        String raw = Tokens.generate();
        UUID userId = (UUID) user.get("id");
        store.insert("refresh_sessions", workspace.id(), workspace.owner(), null, "user_id", userId,
                "token_hash", Tokens.hash(raw), "family_id", family, "expires_at", refreshExpires);
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(SecurityConfig.ISSUER).audience(List.of(SecurityConfig.AUDIENCE))
                .subject(userId.toString()).issuedAt(now).expiresAt(now.plusSeconds(ACCESS_TTL)).id(newId().toString())
                .claim("tenant", workspace.id().toString()).claim("owner", workspace.owner().toString())
                .claim("family", family.toString()).claim("version", user.get("sessionVersion").toString()).build();
        String accessToken = jwt.encode(JwtEncoderParameters.from(claims)).getTokenValue();
        return new Session(accessToken, raw, ACCESS_TTL, workspace.slug(), null);
    }

    private UUID newId() {
        return store.scalar("select uuidv7()", UUID.class);
    }

    record Session(String accessToken, String refreshToken, int expiresIn, String workspaceSlug, UUID activeCompanyId) {
    }

    record Workspace(UUID id, UUID owner, String slug) {
    }
}
