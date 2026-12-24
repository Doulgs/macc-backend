package com.andromeda.almach.platform;

import com.andromeda.almach.billing.BillingService;
import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Audit;
import com.andromeda.almach.shared.SqlStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import javax.naming.NamingException;
import javax.naming.directory.InitialDirContext;
import java.net.IDN;
import java.net.URI;
import java.security.SecureRandom;
import java.util.*;

@RestController
@RequestMapping("/api/v1/platform")
class PlatformController {
    private static final String GRANT = "X-Almach-Platform-Grant";
    private final PlatformAccess access;
    private final PlatformConsole console;

    PlatformController(PlatformAccess access, PlatformConsole console) {
        this.access = access;
        this.console = console;
    }

    @PostMapping("/unlock")
    PlatformAccess.Unlock unlock(@Valid @RequestBody Code code) {
        return access.unlock(code.code);
    }

    @GetMapping("/whitelabels")
    Object brands(@RequestHeader(value = GRANT, required = false) String grant) {
        return console.brands(grant);
    }

    @PostMapping("/whitelabels")
    @ResponseStatus(HttpStatus.CREATED)
    Object createBrand(@RequestHeader(value = GRANT, required = false) String grant, @Valid @RequestBody BrandInput input) {
        return console.saveBrand(grant, null, input);
    }

    @PatchMapping("/whitelabels/{id}")
    Object changeBrand(@RequestHeader(value = GRANT, required = false) String grant, @PathVariable UUID id, @Valid @RequestBody BrandInput input) {
        return console.saveBrand(grant, id, input);
    }

    @GetMapping("/whitelabels/{id}/domains")
    Object domains(@RequestHeader(value = GRANT, required = false) String grant, @PathVariable UUID id) {
        return console.domains(grant, id);
    }

    @PostMapping("/whitelabels/{id}/domains")
    @ResponseStatus(HttpStatus.CREATED)
    Object addDomain(@RequestHeader(value = GRANT, required = false) String grant, @PathVariable UUID id, @Valid @RequestBody DomainInput input) {
        return console.addDomain(grant, id, input.hostname);
    }

    @PostMapping("/whitelabels/{id}/domains/{domainId}/verify")
    Object verifyDomain(@RequestHeader(value = GRANT, required = false) String grant, @PathVariable UUID id, @PathVariable UUID domainId) {
        return console.verifyDomain(grant, id, domainId);
    }

    @GetMapping("/accounts")
    Object accounts(@RequestHeader(value = GRANT, required = false) String grant) {
        return console.accounts(grant);
    }

    @PatchMapping("/accounts/{id}")
    Object changeAccount(@RequestHeader(value = GRANT, required = false) String grant, @PathVariable UUID id, @Valid @RequestBody AccountInput input) {
        return console.changeAccount(grant, id, input.status);
    }

    @PutMapping("/accounts/{id}/billing")
    Object changeBilling(@RequestHeader(value = GRANT, required = false) String grant, @PathVariable UUID id, @Valid @RequestBody BillingInput input) {
        return console.changeBilling(grant, id, input.exempt);
    }

    @GetMapping("/accounts/{id}/features")
    Object features(@RequestHeader(value = GRANT, required = false) String grant, @PathVariable UUID id) {
        return console.features(grant, id);
    }

    @PutMapping("/accounts/{id}/features/{key}")
    Object changeFeature(@RequestHeader(value = GRANT, required = false) String grant, @PathVariable UUID id, @PathVariable String key,
                         @Valid @RequestBody FeatureInput input) {
        return console.changeFeature(grant, id, key, input);
    }

    record Code(@NotNull @Pattern(regexp = "[0-9]{6}") String code) {
    }

    record BrandInput(@NotBlank @Size(max = 160) String name,
                      @Pattern(regexp = "[a-z][a-z0-9-]{1,94}[a-z0-9]") String slug,
                      @Size(max = 253) String domain, @Size(max = 800) String logoUrl,
                      @NotNull @Pattern(regexp = "#[A-Fa-f0-9]{6}") String primaryColor) {
    }

    record DomainInput(@NotBlank @Size(max = 253) String hostname) {
    }

    record AccountInput(@NotNull @Pattern(regexp = "ACTIVE|SUSPENDED") String status) {
    }

    record BillingInput(@NotNull Boolean exempt) {
    }

    record FeatureInput(@NotNull Boolean enabled, @Min(1) @Max(10000) Integer workspaceLimit,
                        @Min(1) @Max(100000) Integer seatLimit) {
    }
}

@Service
@Transactional
class PlatformConsole {
    private static final String BRAND_FIELDS = "id,name,slug,primary_domain,verified_domain,logo_url,primary_color,status";
    private static final String DOMAIN_FIELDS = "id,hostname,challenge,verified_at";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final PlatformAccess access;
    private final SqlStore store;
    private final Audit audit;
    private final BillingService billing;

    PlatformConsole(PlatformAccess access, SqlStore store, Audit audit, BillingService billing) {
        this.billing = billing;
        this.access = access;
        this.store = store;
        this.audit = audit;
    }

    private static String hostname(String value) {
        String host;
        try {
            host = IDN.toASCII(value.strip().toLowerCase(Locale.ROOT), IDN.USE_STD3_ASCII_RULES);
        } catch (IllegalArgumentException ex) {
            throw ApiError.bad("Domínio inválido.");
        }
        if (host.length() > 247 || !host.matches("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{1,62}")
                || host.endsWith(".local") || host.endsWith(".localhost") || host.endsWith(".internal"))
            throw ApiError.bad("Informe um domínio público.");
        return host;
    }

    private static String logo(String value) {
        if (value == null || value.isBlank()) return null;
        if (value.matches("/brand/[A-Za-z0-9_.-]+\\.(png|webp|svg|jpe?g)")) return value;
        try {
            URI uri = URI.create(value);
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null
                    && (uri.getPort() == -1 || uri.getPort() == 443)) return uri.toASCIIString();
        } catch (IllegalArgumentException ignored) {
        }
        throw ApiError.bad("Use uma URL HTTPS para o logo.");
    }

    private static boolean hasTxt(String host, String challenge) {
        var config = new Hashtable<String, String>();
        config.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
        config.put("com.sun.jndi.dns.timeout.initial", "1500");
        config.put("com.sun.jndi.dns.timeout.retries", "1");
        InitialDirContext resolver = null;
        try {
            resolver = new InitialDirContext(config);
            var txt = resolver.getAttributes("_almach." + host + ".", new String[]{"TXT"}).get("TXT");
            if (txt == null) return false;
            for (int i = 0; i < txt.size(); i++) {
                if (String.valueOf(txt.get(i)).replace("\"", "").replace(" ", "").equals(challenge)) return true;
            }
            return false;
        } catch (NamingException ignored) {
            return false;
        } finally {
            if (resolver != null) try {
                resolver.close();
            } catch (NamingException ignored) {
            }
        }
    }

    Object brands(String grant) {
        access.require(grant);
        return store.rows("select " + BRAND_FIELDS + " from whitelabels order by name,id limit 500");
    }

    Object saveBrand(String grant, UUID id, PlatformController.BrandInput input) {
        var actor = access.require(grant);
        String logo = logo(input.logoUrl());
        Map<String, Object> result;
        if (id == null) {
            if (input.slug() == null || input.domain() == null)
                throw ApiError.bad("Informe identificador e domínio principal.");
            var domain = hostname(input.domain());
            result = store.require("""
                    with ids as (select uuidv7() as id)
                    insert into whitelabels(id,tenant,tenant_owner,name,slug,primary_domain,logo_url,primary_color)
                    select id,?,id,?,?,?,?,? from ids returning
                    """ + BRAND_FIELDS, PlatformAccess.TENANT, input.name().strip(), input.slug(), domain, logo, input.primaryColor());
            id = (UUID) result.get("id");
            createDomain(id, domain);
            audit.record(actor, "CREATE", "whitelabel", id);
        } else {
            result = store.require("""
                    update whitelabels set name=?,logo_url=?,primary_color=?,updated_at=now() where id=? returning
                    """ + BRAND_FIELDS, input.name().strip(), logo, input.primaryColor(), id);
            audit.record(actor, "UPDATE", "whitelabel", id);
        }
        return result;
    }

    Object domains(String grant, UUID id) {
        access.require(grant);
        store.require("select id from whitelabels where id=?", id);
        return store.rows("select " + DOMAIN_FIELDS + " from whitelabel_domains where tenant_owner=? order by hostname limit 100", id);
    }

    Object addDomain(String grant, UUID id, String value) {
        var actor = access.require(grant);
        store.require("select id from whitelabels where id=? for update", id);
        if (store.scalar("select count(*) from whitelabel_domains where tenant_owner=?", Long.class, id) >= 100) {
            throw ApiError.conflict("O limite de domínios foi atingido.");
        }
        var domain = createDomain(id, hostname(value));
        audit.record(actor, "CREATE", "whitelabel_domain", (UUID) domain.get("id"));
        return domain;
    }

    Object verifyDomain(String grant, UUID id, UUID domainId) {
        var actor = access.require(grant);
        var domain = store.require("select " + DOMAIN_FIELDS + " from whitelabel_domains where tenant_owner=? and id=?", id, domainId);
        if (domain.get("verifiedAt") != null) return domain;
        String host = (String) domain.get("hostname");
        String challenge = (String) domain.get("challenge");
        if (!hasTxt(host, challenge))
            throw ApiError.invalid("Registro TXT ainda não encontrado. Confira o DNS e tente novamente.");
        var verified = store.require("""
                update whitelabel_domains set verified_at=coalesce(verified_at,now()),updated_at=now()
                where tenant_owner=? and id=? returning
                """ + DOMAIN_FIELDS, id, domainId);
        store.update("update whitelabels set verified_domain=true,updated_at=now() where id=? and primary_domain=?", id, host);
        audit.record(actor, "VERIFY", "whitelabel_domain", domainId);
        return verified;
    }

    Object accounts(String grant) {
        access.require(grant);
        return store.rows("""
                select a.id,a.name,a.slug,a.status,coalesce(s.plan_code,a.plan_code) as plan_code,
                    s.status as subscription_status,s.trial_ends_at,w.name as brand
                from accounts a join whitelabels w on w.id=a.tenant_owner
                left join subscriptions s on s.tenant=a.id where a.plan_code<>'PLATFORM'
                order by a.name,a.id limit 500
                """);
    }

    Object changeAccount(String grant, UUID id, String state) {
        var actor = access.require(grant);
        var result = store.require("""
                update accounts set status=?,updated_at=now() where id=? and plan_code<>'PLATFORM' and status<>'CLOSED'
                returning id,name,slug,status,plan_code
                """, state, id);
        if (state.equals("SUSPENDED")) {
            UUID owner = (UUID) store.require("select tenant_owner from accounts where id=?", id).get("tenantOwner");
            // Mark refresh families revoked under the affected tenant, then restore the operator's scope.
            store.row("select set_config('app.tenant_id',?,true),set_config('app.tenant_owner_id',?,true)", id.toString(), owner.toString());
            store.update("update refresh_sessions set revoked_at=now(),updated_at=now() where tenant=? and revoked_at is null", id);
            store.row("select set_config('app.tenant_id',?,true),set_config('app.tenant_owner_id',?,true)",
                    actor.tenant().toString(), actor.owner().toString());
        }
        audit.record(actor, state, "account", id);
        return result;
    }

    Object changeBilling(String grant, UUID id, boolean exempt) {
        var actor = access.require(grant);
        var account = store.require("select tenant_owner from accounts where id=? and plan_code<>'PLATFORM' and status<>'CLOSED'", id);
        billing.setExempt(id, (UUID) account.get("tenantOwner"), exempt);
        store.row("select set_config('app.tenant_id',?,true),set_config('app.tenant_owner_id',?,true)",
                actor.tenant().toString(), actor.owner().toString());
        audit.record(actor, exempt ? "EXEMPT_BILLING" : "RESUME_BILLING", "account", id);
        return store.require("select status as subscription_status,trial_ends_at from subscriptions where tenant=?", id);
    }

    Object features(String grant, UUID id) {
        access.require(grant);
        return featureRows(id);
    }

    Object changeFeature(String grant, UUID id, String key, PlatformController.FeatureInput input) {
        var actor = access.require(grant);
        var account = store.require("select tenant_owner from accounts where id=? and plan_code<>'PLATFORM' and status<>'CLOSED'", id);
        var feature = store.require("select id from almach_feature_catalog() where feature_key=?", key);
        if ((input.workspaceLimit() != null || input.seatLimit() != null) && !key.equals("MULTI_WORKSPACE")) {
            throw ApiError.bad("Limites de empresas e usuários pertencem ao recurso Múltiplas empresas.");
        }
        Map<String, Integer> limits = new LinkedHashMap<>();
        if (input.workspaceLimit() != null) limits.put("maxWorkspaces", input.workspaceLimit());
        if (input.seatLimit() != null) limits.put("maxSeats", input.seatLimit());
        store.update("""
                insert into account_features(tenant,tenant_owner,account_id,feature_id,enabled,limits_json)
                values(?,?,?,?,?,cast(? as jsonb)) on conflict(tenant,feature_id)
                do update set enabled=excluded.enabled,limits_json=excluded.limits_json,updated_at=now(),expires_at=null
                """, id, account.get("tenantOwner"), id, feature.get("id"), input.enabled(), store.json(limits));
        audit.record(actor, input.enabled() ? "ENABLE_FEATURE" : "DISABLE_FEATURE", "account", id);
        return featureRows(id);
    }

    private Object featureRows(UUID id) {
        store.require("select id from accounts where id=? and plan_code<>'PLATFORM'", id);
        return store.rows("""
                select f.feature_key,coalesce(e.enabled and (e.expires_at is null or e.expires_at>now()),false) as enabled,
                       coalesce(e.limits_json,'{}'::jsonb) as limits
                from almach_feature_catalog() f left join account_features e on e.feature_id=f.id and e.tenant=?
                order by f.feature_key
                """, id);
    }

    private Map<String, Object> createDomain(UUID owner, String hostname) {
        byte[] entropy = new byte[24];
        RANDOM.nextBytes(entropy);
        return store.require("""
                insert into whitelabel_domains(tenant,tenant_owner,hostname,challenge) values(?,?,?,?) returning
                """ + DOMAIN_FIELDS, PlatformAccess.TENANT, owner, hostname, "almach-" + Base64.getUrlEncoder().withoutPadding().encodeToString(entropy));
    }
}
