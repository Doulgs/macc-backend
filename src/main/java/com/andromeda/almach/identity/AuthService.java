package com.andromeda.almach.identity;

import com.andromeda.almach.billing.BillingService;
import com.andromeda.almach.shared.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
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
            where m.tenant=? and u.normalized_email=? and u.status='ACTIVE' and m.status='ACTIVE'
            """;
    private final SqlStore store;
    private final Scope scope;
    private final TrustedBrand brand;
    private final PasswordEncoder passwords;
    private final JwtEncoder jwt;
    private final WorkspaceService workspaces;
    private final EmailOutbox mail;
    private final Audit audit;
    private final String frontend;
    private final BillingService billing;
    private final String dummyPassword;
    private final GoogleSignIn google;

    AuthService(SqlStore store, Scope scope, TrustedBrand brand, PasswordEncoder passwords, JwtEncoder jwt,
                WorkspaceService workspaces, EmailOutbox mail, Audit audit, BillingService billing, GoogleSignIn google,
                @Value("${almach.frontend-url}") String frontend) {
        this.google = google;
        this.store = store;
        this.scope = scope;
        this.brand = brand;
        this.passwords = passwords;
        this.jwt = jwt;
        this.workspaces = workspaces;
        this.mail = mail;
        this.audit = audit;
        this.billing = billing;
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
        String slug = slug(input.workspace().legalName());
        String requestHash = Tokens.hash(store.json(List.of(input.fullName(), email, input.workspace())));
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
                        || !validPassword(input.password(), (UUID) user.get("id"))) {
                    throw ApiError.conflict("Chave de cadastro já usada com outros dados.");
                }
                return newSession(new AccountRef(existingId, owner, (String) existing.get("slug")), user, newId(), Instant.now().plus(REFRESH_DAYS, ChronoUnit.DAYS));
            }
        }
        slug = uniqueSlug(slug, tenant);
        var user = identifyOrCreate(input.fullName(), email, input.password(), false);
        var workspace = new AccountRef(tenant, owner, slug);
        UUID userId = (UUID) user.get("id");
        provision(workspace, userId, input.workspace(), input.termsVersion());
        if (user.get("emailVerifiedAt") == null) sendChallenge(workspace, user, email, false, request);
        if (key != null) {
            store.insert("idempotency_keys", tenant, owner, null, "key", key, "actor_user_id", userId,
                    "endpoint", "REGISTER", "payload_hash", requestHash, "response_status", 201);
        }
        return newSession(workspace, user, newId(), Instant.now().plus(REFRESH_DAYS, ChronoUnit.DAYS));
    }

    private String uniqueSlug(String slug, UUID tenant) {
        store.row("select pg_advisory_xact_lock(hashtextextended(?,0))", "register:slug:" + slug);
        return Boolean.TRUE.equals(store.scalar("select almach_slug_taken(?)", Boolean.class, slug))
                ? slug + "-" + tenant.toString().substring(24) : slug;
    }

    private void provision(AccountRef workspace, UUID userId, IdentityRequests.WorkspaceInput input, String termsVersion) {
        UUID tenant = workspace.id();
        UUID owner = workspace.owner();
        scope.bind(tenant, owner, null);
        store.row("select almach_provision_account(?,?,?,?)",
                tenant, owner, input.legalName().strip(), workspace.slug());
        billing.start(tenant, owner);
        linkAccount(workspace, userId, "OWNER");
        acceptTerms(workspace, userId, termsVersion);
        var primaryWorkspace = workspaces.create(tenant, owner, userId, input, true);
        store.update("""
                insert into account_features (tenant,tenant_owner,account_id,feature_id,enabled)
                select ?,?,?,id,default_enabled from almach_feature_catalog()
                """, tenant, owner, tenant);
        audit.record(new Scope.Context(tenant, owner, userId, (UUID) primaryWorkspace.get("id"), "OWNER", "OWNER"),
                "REGISTER", "ACCOUNT", tenant);
    }

    /** Signs in, asks which account to open, or returns the token that lets a new person finish the registration. */
    @Transactional
    Object google(GoogleSignIn.Person person, HttpServletRequest request) {
        UUID owner = (UUID) brand.resolve(request).get("id");
        scope.bind(owner, owner, null);
        scope.authenticateSubject(person.subject());
        UUID linked = store.scalar("select (select user_id from user_identities where provider='GOOGLE' and subject=?)",
                UUID.class, person.subject());
        Map<String, Object> user;
        if (linked != null) {
            scope.authenticateUser(linked);
            user = store.row("select id,status,session_version from users where id=? for update", linked);
        } else {
            user = lockIdentity(person.email());
            if (user == null) return new GoogleSignup(google.signupToken(person), person.email(), person.name());
            // Whoever created this account never proved to own the address, so Google cannot open it.
            if (user.get("emailVerifiedAt") == null) throw new ApiError(HttpStatus.CONFLICT, "GOOGLE_EMAIL_UNCONFIRMED",
                    "Já existe uma conta com este e-mail, ainda não confirmada. Use a recuperação de senha para confirmar que ele é seu.");
            if (!person.authoritative()) throw new ApiError(HttpStatus.CONFLICT, "GOOGLE_PASSWORD_REQUIRED",
                    "Já existe uma conta com este e-mail. Entre com a sua senha.");
            if ("ACTIVE".equals(user.get("status"))) linkGoogle(person, (UUID) user.get("id"));
        }
        if (user == null || !"ACTIVE".equals(user.get("status"))) throw ApiError.unauthorized();
        var result = openAccounts(owner, user, null);
        return result.session() != null ? result.session() : result;
    }

    @Transactional
    Session registerWithGoogle(IdentityRequests.GoogleRegister input, HttpServletRequest request) {
        UUID owner = (UUID) brand.resolve(request).get("id");
        var person = google.readSignup(input.signupToken());
        UUID tenant = newId();
        String slug = uniqueSlug(slug(input.workspace().legalName()), tenant);
        scope.bind(owner, owner, null);
        store.row("select pg_advisory_xact_lock(hashtextextended(?,0))", "user:" + person.email());
        if (lockIdentity(person.email()) != null) throw ApiError.conflict("Já existe uma conta com este e-mail. Entre com o Google ou com a sua senha.");
        // Nobody knows this password. The person can create one with the password recovery.
        var user = identifyOrCreate(input.fullName(), person.email(), Tokens.generate(), true);
        scope.authenticateUser((UUID) user.get("id"));
        linkGoogle(person, (UUID) user.get("id"));
        var workspace = new AccountRef(tenant, owner, slug);
        provision(workspace, (UUID) user.get("id"), input.workspace(), input.termsVersion());
        return newSession(workspace, user, newId(), Instant.now().plus(REFRESH_DAYS, ChronoUnit.DAYS));
    }

    String googleRedirectUri(HttpServletRequest request) {
        return brand.frontendOrigin(request, frontend) + "/api/auth/google/callback";
    }

    private void linkGoogle(GoogleSignIn.Person person, UUID userId) {
        scope.authenticateSubject(person.subject());
        try {
            store.update("insert into user_identities (user_id,provider,subject) values (?,'GOOGLE',?)", userId, person.subject());
        } catch (DuplicateKeyException another) {
            throw new ApiError(HttpStatus.CONFLICT, "GOOGLE_PASSWORD_REQUIRED",
                    "Esta conta já usa outro acesso do Google. Entre com a sua senha.");
        }
    }

    @Transactional
    LoginResult login(IdentityRequests.Login input, HttpServletRequest request) {
        if (input.password().getBytes(StandardCharsets.UTF_8).length > 72) throw ApiError.unauthorized();
        String email = normalizedEmail(input.email());
        UUID owner = (UUID) brand.resolve(request).get("id");
        scope.bind(owner, owner, null);
        scope.authenticateEmail(email);
        var identity = lockIdentity(email);
        if (!matches(input.password(), identity) || !"ACTIVE".equals(identity.get("status"))) throw ApiError.unauthorized();
        return openAccounts(owner, identity, input.accountSlug());
    }

    private LoginResult openAccounts(UUID owner, Map<String, Object> identity, String accountSlug) {
        UUID identityId = (UUID) identity.get("id");
        var accounts = store.rows("select * from almach_user_accounts(?,?)", owner, identityId);
        if (accountSlug != null && !accountSlug.isBlank()) {
            String slug = accountSlug.strip().toLowerCase(Locale.ROOT);
            accounts = accounts.stream().filter(account -> slug.equals(account.get("slug"))).toList();
        }
        if (accounts.isEmpty()) throw ApiError.unauthorized();
        if (accounts.size() == 1) {
            return loginResult(startIdentitySession(owner, identityId, accounts.getFirst()));
        }

        String token = Tokens.generate();
        store.update("""
                insert into login_account_choices(tenant_owner,user_id,credential_version,token_hash,account_ids,expires_at)
                values (?,?,?,?,cast(? as jsonb),now()+interval '5 minutes')
                on conflict (tenant_owner,user_id) do update set
                    credential_version=excluded.credential_version,token_hash=excluded.token_hash,
                    account_ids=excluded.account_ids,expires_at=excluded.expires_at
                """, owner, identityId, identity.get("sessionVersion"), Tokens.hash(token),
                store.json(accounts.stream().map(account -> account.get("id")).toList()));
        return new LoginResult(null, token, accounts);
    }

    @Transactional
    Session selectAccount(IdentityRequests.SelectAccount input, HttpServletRequest request) {
        UUID owner = (UUID) brand.resolve(request).get("id");
        scope.bind(owner, owner, null);
        String hash = Tokens.hash(input.selectionToken());
        var choice = store.row("""
                select user_id,credential_version from login_account_choices
                where tenant_owner=? and token_hash=? and expires_at>now()
                """, owner, hash);
        if (choice == null) throw ApiError.unauthorized();
        UUID identity = (UUID) choice.get("userId");
        scope.authenticateUser(identity);
        var credential = store.row("""
                select id from users where id=? and session_version=? and status='ACTIVE' for update
                """, identity, choice.get("credentialVersion"));
        if (credential == null) throw ApiError.unauthorized();
        var consumed = store.row("""
                delete from login_account_choices
                where tenant_owner=? and token_hash=? and expires_at>now()
                  and account_ids @> jsonb_build_array(cast(? as text))
                returning user_id
                """, owner, hash, Identifiers.format(input.accountId()));
        if (consumed == null) throw ApiError.unauthorized();
        var account = store.row("select * from almach_user_accounts(?,?) where id=?",
                owner, identity, input.accountId());
        if (account == null) throw ApiError.unauthorized();
        return startIdentitySession(owner, identity, account);
    }

    private boolean matches(String password, Map<String, Object> credential) {
        boolean valid = passwords.matches(password,
                credential == null ? dummyPassword : credential.get("passwordHash").toString());
        return credential != null && valid;
    }

    private Session startIdentitySession(UUID owner, UUID identity, Map<String, Object> account) {
        var workspace = new AccountRef((UUID) account.get("id"), owner, (String) account.get("slug"));
        scope.bind(workspace.id(), owner, null);
        var user = store.row("""
                select u.id,u.session_version from users u join accounts_users m on m.user_id=u.id
                join accounts a on a.id=m.account_id
                where m.tenant=? and u.id=? and u.status='ACTIVE'
                  and m.status='ACTIVE' and a.status='ACTIVE'
                """, workspace.id(), identity);
        if (user == null) throw ApiError.unauthorized();
        return startSession(workspace, user);
    }

    private Session startSession(AccountRef workspace, Map<String, Object> user) {
        store.update("update users set last_login_at=now(),updated_at=now() where id=?", user.get("id"));
        return newSession(workspace, user, newId(), Instant.now().plus(REFRESH_DAYS, ChronoUnit.DAYS));
    }

    private LoginResult loginResult(Session session) {
        return new LoginResult(session, null, null);
    }

    @Transactional(noRollbackFor = ApiError.class)
    Session refresh(IdentityRequests.Refresh input, HttpServletRequest request) {
        var workspace = find(input.accountSlug(), request);
        if (workspace == null) throw ApiError.unauthorized();
        String hash = Tokens.hash(input.refreshToken());
        var previous = store.row("select user_id from refresh_sessions where tenant=? and token_hash=?", workspace.id(), hash);
        if (previous == null) throw ApiError.unauthorized();
        scope.authenticateUser((UUID) previous.get("userId"));
        int credentialVersion = credentialVersion((UUID) previous.get("userId"));
        var user = store.row("""
                select u.id,u.session_version from users u join accounts_users m on m.user_id=u.id
                where m.tenant=? and u.id=? and u.status='ACTIVE' and m.status='ACTIVE' for share of u
                """, workspace.id(), previous.get("userId"));
        if (user == null) throw ApiError.unauthorized();
        var session = store.require("select id,family_id,expires_at,revoked_at,rotated_at,credential_version from refresh_sessions where tenant=? and token_hash=? for update",
                workspace.id(), hash);
        if (session.get("revokedAt") != null || !session.get("credentialVersion").equals(credentialVersion)) throw ApiError.unauthorized();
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
        var options = scope.workspaces(account);
        UUID intended = scope.requestedWorkspace();
        var active = options.isEmpty() ? account : scope.workspace(account, intended, null, null);
        if (intended != null && active.workspaceId() == null) throw ApiError.forbidden();
        var user = profile(account.userId());
        var profile = new java.util.LinkedHashMap<String, Object>();
        profile.put("user", user);
        profile.put("account", store.require("select id,name,slug from accounts where id=?", account.tenant()));
        profile.put("workspaces", options);
        profile.put("activeWorkspaceId", active.workspaceId());
        profile.put("membershipRole", account.membershipRole());
        profile.put("permissions", scope.permissions(active));
        profile.put("features", scope.features(account));
        profile.put("subscription", scope.subscription(account.tenant()));
        return profile;
    }

    @Transactional
    Map<String, Object> updateProfile(IdentityRequests.ProfilePatch input) {
        var account = scope.account();
        if ((input.documentType() == null) != (input.document() == null)) {
            throw ApiError.bad("Informe o tipo e o número do documento.");
        }
        String document = input.documentType() == null ? null : input.documentType().normalize(input.document());
        String documentCountry = DocumentType.country(input.documentCountry());
        if (documentCountry != null && document == null) throw ApiError.bad("Informe o documento.");
        if (input.documentType() == DocumentType.CPF || input.documentType() == DocumentType.CNPJ) {
            if (documentCountry != null && !documentCountry.equals("BR")) throw ApiError.bad("País inválido para o documento.");
            documentCountry = "BR";
        }

        store.update("""
                update users set display_name=coalesce(?,display_name),legal_name=coalesce(?,legal_name),
                  trade_name=coalesce(?,trade_name),person_type=coalesce(?,person_type),
                  document=coalesce(?,document),document_type=coalesce(?,document_type),
                  document_country=case when cast(? as text) is null then document_country else ? end,
                  birth_date=coalesce(?,birth_date),phone_number=coalesce(?,phone_number),
                  phone_country_code=coalesce(?,phone_country_code),country=coalesce(?,country),
                  state=coalesce(?,state),city=coalesce(?,city),postal_code=coalesce(?,postal_code),
                  street=coalesce(?,street),street_number=coalesce(?,street_number),
                  neighborhood=coalesce(?,neighborhood),address_complement=coalesce(?,address_complement),updated_at=now()
                where id=?
                """, input.displayName(), input.legalName(), input.tradeName(), input.personType(), document,
                input.documentType() == null ? null : input.documentType().name(), document, documentCountry,
                input.birthDate(), input.phoneNumber(), input.phoneCountryCode(), DocumentType.country(input.country()),
                input.state(), input.city(), input.postalCode(), input.street(), input.streetNumber(),
                input.neighborhood(), input.addressComplement(), account.userId());
        return profile(account.userId());
    }

    @Transactional
    void requestEmail(IdentityRequests.EmailAction input, HttpServletRequest request, boolean reset) {
        UUID owner = (UUID) brand.resolve(request).get("id");
        scope.bind(owner, owner, null);
        String email = normalizedEmail(input.email());
        scope.authenticateEmail(email);
        var user = store.row("select id,email_verified_at from users where normalized_email=? and status='ACTIVE'", email);
        if (user == null || (!reset && user.get("emailVerifiedAt") != null)) return;
        UUID userId = (UUID) user.get("id");
        var account = store.row("select * from almach_user_accounts(?,?) limit 1", owner, userId);
        if (account == null) return;
        var workspace = new AccountRef((UUID) account.get("id"), owner, (String) account.get("slug"));
        scope.bind(workspace.id(), owner, null);
        sendChallenge(workspace, user, email, reset, request);
    }

    @Transactional
    void reset(IdentityRequests.Reset input, HttpServletRequest request) {
        validatePassword(input.password());
        brand.resolve(request);
        String hash = Tokens.hash(input.token());
        scope.authenticateToken(hash);
        var user = store.row("select id from users where password_reset_token_hash=? and status='ACTIVE'", hash);
        if (user == null) throw ApiError.bad("Link expirado ou inválido.");
        scope.authenticateUser((UUID) user.get("id"));
        int changed = store.update("""
                update users set password_hash=?,password_changed_at=now(),session_version=session_version+1,
                    password_reset_token_hash=null,password_reset_expires_at=null,
                    email_verified_at=coalesce(email_verified_at,now()),updated_at=now()
                where id=? and password_reset_token_hash=? and password_reset_expires_at>now() and status='ACTIVE'
                """, passwords.encode(input.password()), user.get("id"), hash);
        if (changed == 0) throw ApiError.bad("Link expirado ou inválido.");
    }

    @Transactional
    void verify(IdentityRequests.Verify input, HttpServletRequest request) {
        brand.resolve(request);
        String hash = Tokens.hash(input.token());
        scope.authenticateToken(hash);
        var user = store.row("select id from users where email_verification_token_hash=? and status='ACTIVE'", hash);
        if (user == null) throw ApiError.bad("Link expirado ou inválido.");
        scope.authenticateUser((UUID) user.get("id"));
        int changed = store.update("""
                update users set email_verified_at=coalesce(email_verified_at,now()),
                    email_verification_token_hash=null,email_verification_expires_at=null,updated_at=now()
                where id=? and email_verification_token_hash=? and email_verification_expires_at>now() and status='ACTIVE'
                """, user.get("id"), hash);
        if (changed == 0) throw ApiError.bad("Link expirado ou inválido.");
    }

    private void sendChallenge(AccountRef workspace, Map<String, Object> user, String email, boolean reset, HttpServletRequest request) {
        String raw = Tokens.generate();
        UUID userId = (UUID) user.get("id");
        scope.authenticateUser(userId);
        String prefix = reset ? "password_reset" : "email_verification";
        store.update("update users set " + prefix + "_token_hash=?," + prefix + "_expires_at=? where id=?",
                Tokens.hash(raw), Instant.now().plus(reset ? 30 : 1440, ChronoUnit.MINUTES), userId);
        String path = reset ? "/redefinir-senha" : "/verificar-email";
        mail.enqueue(workspace.id(), workspace.owner(), "USER", userId, email,
                reset ? "Redefina sua senha no HourTech" : "Confirme seu e-mail no HourTech",
                brand.frontendOrigin(request, frontend) + path + "?token=" + raw);
    }

    AccountRef find(String slug, HttpServletRequest request) {
        return find(slug, (UUID) brand.resolve(request).get("id"));
    }

    private AccountRef find(String slug, UUID owner) {
        var row = store.row("select * from almach_account(?,?)", slug.strip().toLowerCase(Locale.ROOT), owner);
        if (row == null) return null;
        var workspace = new AccountRef((UUID) row.get("id"), owner, (String) row.get("slug"));
        scope.bind(workspace.id(), workspace.owner(), null);
        return workspace;
    }

    Map<String, Object> identifyOrCreate(String name, String email, String password, boolean verified) {
        validatePassword(password);
        scope.authenticateEmail(email);
        store.row("select pg_advisory_xact_lock(hashtextextended(?,0))", "user:" + email);
        var existing = lockIdentity(email);
        if (existing != null) {
            if (!"ACTIVE".equals(existing.get("status")) || !matches(password, existing)) throw ApiError.unauthorized();
            return existing;
        }
        if (name == null || name.isBlank()) throw ApiError.bad("Informe seu nome.");
        return store.require("""
                insert into users(full_name,email,normalized_email,password_hash,email_verified_at)
                values (?,?,?,?,?) returning id,session_version,email_verified_at
                """, name.strip(), email, email, passwords.encode(password), verified ? Instant.now() : null);
    }

    private Map<String, Object> lockIdentity(String email) {
        scope.authenticateEmail(email);
        UUID userId = store.scalar("select (select id from users where normalized_email=?)", UUID.class, email);
        if (userId == null) return null;
        scope.authenticateUser(userId);
        return store.row("""
                select id,password_hash,status,session_version,email_verified_at
                from users where id=? for update
                """, userId);
    }

    void linkAccount(AccountRef workspace, UUID userId, String role) {
        store.insert("accounts_users", workspace.id(), workspace.owner(), null, "account_id", workspace.id(),
                "user_id", userId, "membership_role", role, "is_owner", role.equals("OWNER"),
                "invited_at", role.equals("OWNER") ? null : Instant.now());
    }

    void acceptTerms(AccountRef workspace, UUID userId, String version) {
        store.update("""
                insert into terms_acceptances (tenant,tenant_owner,user_id,version) values (?,?,?,?)
                on conflict (tenant,user_id,version) do nothing
                """, workspace.id(), workspace.owner(), userId, version);
    }

    private Map<String, Object> profile(UUID userId) {
        return store.require("""
                select id,full_name,email,email_verified_at,display_name,legal_name,trade_name,person_type,
                  document,document_type,document_country,birth_date,phone_number,phone_country_code,
                  country,state,city,postal_code,street,street_number,neighborhood,address_complement
                from users where id=?
                """, userId);
    }

    Session issueForInvite(AccountRef workspace, Map<String, Object> user, UUID workspaceId) {
        Session session = newSession(workspace, user, newId(), Instant.now().plus(REFRESH_DAYS, ChronoUnit.DAYS));
        return new Session(session.accessToken(), session.refreshToken(), session.expiresIn(), session.accountSlug(), workspaceId);
    }

    boolean validPassword(String value, UUID userId) {
        validatePassword(value);
        scope.authenticateUser(userId);
        var user = store.row("select password_hash from users where id=? and status='ACTIVE' for share", userId);
        return matches(value, user);
    }

    private Session newSession(AccountRef workspace, Map<String, Object> user, UUID family, Instant refreshExpires) {
        String raw = Tokens.generate();
        UUID userId = (UUID) user.get("id");
        scope.authenticateUser(userId);
        store.insert("refresh_sessions", workspace.id(), workspace.owner(), null, "user_id", userId,
                "token_hash", Tokens.hash(raw), "family_id", family, "expires_at", refreshExpires,
                "credential_version", credentialVersion(userId));
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(SecurityConfig.ISSUER).audience(List.of(SecurityConfig.AUDIENCE))
                .subject(Identifiers.format(userId)).issuedAt(now).expiresAt(now.plusSeconds(ACCESS_TTL)).id(Identifiers.format(newId()))
                .claim("tenant", Identifiers.format(workspace.id())).claim("owner", Identifiers.format(workspace.owner()))
                .claim("family", Identifiers.format(family)).claim("version", user.get("sessionVersion").toString()).build();
        String accessToken = jwt.encode(JwtEncoderParameters.from(claims)).getTokenValue();
        return new Session(accessToken, raw, ACCESS_TTL, workspace.slug(), null);
    }

    private Integer credentialVersion(UUID userId) {
        return store.scalar("select session_version from users where id=? for share", Integer.class, userId);
    }

    record GoogleSignup(String signupToken, String email, String name) {
    }

    record LoginResult(Session session, String selectionToken, List<Map<String, Object>> accounts) {
    }

    private UUID newId() {
        return store.scalar("select uuidv7()", UUID.class);
    }

    record Session(String accessToken, String refreshToken, int expiresIn, String accountSlug, UUID activeWorkspaceId) {
    }

    record AccountRef(UUID id, UUID owner, String slug) {
    }
}
