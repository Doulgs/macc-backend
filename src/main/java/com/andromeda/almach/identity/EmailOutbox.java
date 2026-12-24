package com.andromeda.almach.identity;

import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import com.nimbusds.jose.jwk.RSAKey;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

@Component
public class EmailOutbox {
    private final SqlStore store;
    private final Scope scope;
    private final ObjectProvider<JavaMailSender> mail;
    private final String from;
    private final TransactionTemplate transaction;
    private final SecretKeySpec encryptionKey;
    private final SecureRandom random = new SecureRandom();

    public EmailOutbox(SqlStore store, Scope scope, ObjectProvider<JavaMailSender> mail,
                       @Value("${almach.mail-from}") String from, RSAKey signingKey,
                       @Value("${almach.mail-key:}") String mailKey,
                       PlatformTransactionManager manager) throws Exception {
        this.store = store;
        this.scope = scope;
        this.mail = mail;
        this.from = from;
        this.transaction = new TransactionTemplate(manager);
        byte[] key = mailKey.isBlank() ? Tokens.digest(signingKey.toRSAPrivateKey().getEncoded())
                : Base64.getDecoder().decode(mailKey);
        if (key.length != 32) throw new IllegalStateException("ALMACH_MAIL_KEY requires 32 bytes encoded in Base64");
        encryptionKey = new SecretKeySpec(key, "AES");
    }

    public void enqueue(UUID tenant, UUID owner, String entityType, UUID entityId, String to, String subject, String url) {
        enqueue(tenant, owner, entityType, entityId, to, subject, subject, url);
    }

    public void enqueue(UUID tenant, UUID owner, String entityType, UUID entityId, String to, String subject, String text, String url) {
        String payload = store.json(Map.of("to", to, "subject", subject, "text", text, "url", encrypt(url)));
        store.update("""
                insert into outbox_events (tenant,tenant_owner,aggregate_type,aggregate_id,event_type,payload_json)
                values (?,?,?,?,'EMAIL',cast(? as jsonb))
                """, tenant, owner, entityType, entityId, payload);
    }

    @Scheduled(fixedDelayString = "${ALMACH_OUTBOX_DELAY_MS:15000}")
    public void deliver() {
        if (from.isBlank()) return;
        JavaMailSender sender = mail.getIfAvailable();
        if (sender == null) return;
        for (Map<String, Object> target : store.rows("select * from almach_outbox_scopes()")) {
            transaction.executeWithoutResult(status -> deliverBatch(sender,
                    (UUID) target.get("tenant"), (UUID) target.get("tenantOwner")));
        }
    }

    @SuppressWarnings("unchecked")
    private void deliverBatch(JavaMailSender sender, UUID tenant, UUID owner) {
        scope.bind(tenant, owner, null);
        var rows = store.rows("""
                select id,payload_json from outbox_events where tenant=? and event_type='EMAIL'
                and published_at is null and available_at<=now() order by available_at limit 8 for update skip locked
                """, tenant);
        for (Map<String, Object> row : rows) {
            Map<String, String> data = (Map<String, String>) row.get("payloadJson");
            try {
                var message = new SimpleMailMessage();
                message.setFrom(from);
                message.setTo(data.get("to"));
                message.setSubject(data.get("subject"));
                message.setText(data.getOrDefault("text", data.get("subject")) + "\n\n" + decrypt(data.get("url")));
                sender.send(message);
                store.update("""
                        update outbox_events set published_at=now(),updated_at=now(),
                            payload_json=payload_json - 'url' - 'to' where id=?
                        """, row.get("id"));
            } catch (RuntimeException failure) {
                store.update("""
                        update outbox_events set attempts=attempts+1,updated_at=now(),
                            available_at=now()+make_interval(secs=>least(3600,15*power(2,least(attempts,8))::integer))
                        where id=?
                        """, row.get("id"));
                LoggerFactory.getLogger(EmailOutbox.class).warn("Email outbox delivery failed id={} error={}",
                        row.get("id"), failure.getClass().getSimpleName());
            }
        }
    }

    private String encrypt(String value) {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        return Base64.getEncoder().encodeToString(nonce) + "." +
                Base64.getEncoder().encodeToString(crypt(Cipher.ENCRYPT_MODE, nonce, value.getBytes(StandardCharsets.UTF_8)));
    }

    private String decrypt(String value) {
        String[] parts = value.split("\\.", 2);
        byte[] bytes = crypt(Cipher.DECRYPT_MODE, Base64.getDecoder().decode(parts[0]), Base64.getDecoder().decode(parts[1]));
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private byte[] crypt(int mode, byte[] nonce, byte[] data) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, encryptionKey, new GCMParameterSpec(128, nonce));
            return cipher.doFinal(data);
        } catch (Exception failure) {
            throw new IllegalStateException("Outbox encryption failure", failure);
        }
    }
}
