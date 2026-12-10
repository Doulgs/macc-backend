package com.andromeda.almach.platform;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Audit;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Service
class PlatformAccess implements ApplicationRunner {
    static final UUID TENANT = UUID.fromString("019aa000-0000-7000-8000-000000000002");
    static final UUID OWNER = UUID.fromString("019aa000-0000-7000-8000-000000000001");
    private final SqlStore store;
    private final Scope scope;
    private final Audit audit;
    private final TransactionTemplate transaction;
    private final PasswordEncoder passwordEncoder;
    private final String email;
    private final String bootstrapPassword;
    private final byte[] key;
    private final SecureRandom random = new SecureRandom();

    PlatformAccess(SqlStore store, Scope scope, Audit audit, TransactionTemplate transaction, PasswordEncoder passwordEncoder,
                   @Value("${PLATFORM_ADMIN_EMAIL:}") String email, @Value("${PLATFORM_BOOTSTRAP_PASSWORD:}") String bootstrapPassword,
                   @Value("${PLATFORM_ADMIN_TOTP_SECRET:}") String secret) {
        this.store = store;
        this.scope = scope;
        this.audit = audit;
        this.transaction = transaction;
        this.passwordEncoder = passwordEncoder;
        this.email = email.strip().toLowerCase(Locale.ROOT);
        this.bootstrapPassword = bootstrapPassword;
        this.key = secret.isBlank() ? new byte[0] : decodeBase32(secret);
        if (key.length > 0 && (key.length < 20 || this.email.length() > 254 || !this.email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))) {
            throw new IllegalStateException("Configure PLATFORM_ADMIN_EMAIL and a Base32 TOTP secret of at least 20 bytes");
        }
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static byte[] decodeBase32(String secret) {
        String value = secret.strip().replaceFirst("=+$", "").toUpperCase(Locale.ROOT);
        if (!value.matches("[A-Z2-7]{32,128}")) throw new IllegalStateException("Invalid PLATFORM_ADMIN_TOTP_SECRET");
        var out = new ByteArrayOutputStream();
        int buffer = 0, bits = 0;
        for (char c : value.toCharArray()) {
            buffer = (buffer << 5) | "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c);
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >> bits) & 255);
            }
        }
        return out.toByteArray();
    }

    @Override
    public void run(ApplicationArguments args) {
        if (bootstrapPassword.isEmpty()) return;
        int length = bootstrapPassword.getBytes(StandardCharsets.UTF_8).length;
        if (key.length == 0 || length < 16 || length > 72)
            throw new IllegalStateException("Platform bootstrap needs MFA and a password of 16 to 72 bytes");
        transaction.executeWithoutResult(status -> {
            scope.bind(TENANT, OWNER, null);
            store.row("select pg_advisory_xact_lock(9008372201)");
            scope.authenticateEmail(email);
            if (store.row("select u.id from users u join accounts_users m on u.id=m.user_id where m.tenant=? and u.normalized_email=?", TENANT, email) != null) return;
            if (Boolean.TRUE.equals(store.scalar("select exists(select 1 from accounts_users where tenant=? and membership_role='OWNER')", Boolean.class, TENANT))) {
                throw new IllegalStateException("An operator already exists; rotate credentials instead of provisioning another");
            }
            var user = (UUID) store.require("""
                    insert into users(full_name,email,normalized_email,password_hash,email_verified_at)
                    values ('Operador HourTech',?,?,?,now()) returning id
                    """, email, email, passwordEncoder.encode(bootstrapPassword)).get("id");
            store.update("""
                    insert into accounts_users(tenant,tenant_owner,account_id,user_id,membership_role,is_owner)
                    values(?,?,?,?,'OWNER',true)
                    """, TENANT, OWNER, TENANT, user);
            audit.record(new Scope.Context(TENANT, OWNER, user, null, null, "OWNER"), "BOOTSTRAP", "platform", user);
        });
    }

    @Transactional(noRollbackFor = ApiError.class)
    Unlock unlock(String code) {
        var actor = operator();
        store.update("insert into platform_mfa_state(tenant,tenant_owner,user_id) values(?,?,?) on conflict(user_id) do nothing", TENANT, OWNER, actor.userId());
        var state = store.require("""
                update platform_mfa_state
                set attempts=case when window_start<now()-interval '1 minute' then 1 else least(attempts+1,100) end,
                    window_start=case when window_start<now()-interval '1 minute' then now() else window_start end,
                    updated_at=now()
                where user_id=? returning attempts,last_tick
                """, actor.userId());
        if (((Number) state.get("attempts")).intValue() > 6) {
            throw new ApiError(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Aguarde um minuto e tente novamente.");
        }
        long last = ((Number) state.get("lastTick")).longValue();
        long now = Instant.now().getEpochSecond() / 30;
        long matched = -1;
        for (long tick = now - 1; tick <= now + 1; tick++) {
            if (MessageDigest.isEqual(totp(tick).getBytes(StandardCharsets.US_ASCII), code.getBytes(StandardCharsets.US_ASCII)) && tick > last)
                matched = tick;
        }
        if (matched < 0)
            throw new ApiError(HttpStatus.FORBIDDEN, "INVALID_MFA", "Código de verificação inválido ou já usado.");
        store.update("update platform_mfa_state set last_tick=?,attempts=0 where user_id=?", matched, actor.userId());
        store.update("delete from platform_grants where user_id=? and (expires_at<=now() or family_id=?)", actor.userId(), family());
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String grant = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        store.update("insert into platform_grants(tenant,tenant_owner,user_id,family_id,token_hash) values(?,?,?,?,?)",
                TENANT, OWNER, actor.userId(), family(), hash(grant));
        audit.record(actor, "MFA_UNLOCK", "platform", actor.userId());
        return new Unlock(grant, 600);
    }

    Scope.Context require(String grant) {
        var actor = operator();
        if (grant == null || !grant.matches("[A-Za-z0-9_-]{43}") ||
                store.row("select id from platform_grants where user_id=? and family_id=? and token_hash=? and expires_at>now()",
                        actor.userId(), family(), hash(grant)) == null) {
            throw new ApiError(HttpStatus.FORBIDDEN, "PLATFORM_MFA_REQUIRED", "Desbloqueie o console com seu código de verificação.");
        }
        store.row("select set_config('app.platform_access','true',true)");
        return actor;
    }

    private Scope.Context operator() {
        var actor = scope.account();
        if (key.length == 0 || !TENANT.equals(actor.tenant()) || !OWNER.equals(actor.owner()) || !actor.membershipRole().equals("OWNER")
                || store.row("select id from users where id=? and normalized_email=? and email_verified_at is not null",
                actor.userId(), email) == null) throw ApiError.forbidden();
        return actor;
    }

    private UUID family() {
        var jwt = (Jwt) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return Scope.uuid(jwt.getClaimAsString("family"));
    }

    private String totp(long tick) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] bytes = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(tick).array());
            int offset = bytes[bytes.length - 1] & 0xf;
            int code = (ByteBuffer.wrap(bytes, offset, 4).getInt() & 0x7fffffff) % 1_000_000;
            return String.format(Locale.ROOT, "%06d", code);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    record Unlock(String grant, int expiresIn) {
    }
}
