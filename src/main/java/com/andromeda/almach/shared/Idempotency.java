package com.andromeda.almach.shared;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.function.Supplier;

@Component
public class Idempotency {
    private final SqlStore store;

    public Idempotency(SqlStore store) {
        this.store = store;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> apply(Scope.Context context, String operation, String key, Object payload,
                                     Supplier<Map<String, Object>> execute) {
        if (key == null) return execute.get();
        if (key.isBlank() || key.length() > 180) throw ApiError.bad("Chave de idempotência inválida.");
        String endpoint = context.workspaceId() + ":" + operation;
        String hash = digest(store.json(payload));
        store.row("select pg_advisory_xact_lock(hashtextextended(?,0))",
                context.tenant() + ":" + context.userId() + ":" + endpoint + ":" + key);
        var previous = store.row("""
                select payload_hash,response_json from idempotency_keys
                where tenant=? and actor_user_id=? and endpoint=? and key=?
                """, context.tenant(), context.userId(), endpoint, key);
        if (previous != null) {
            if (!hash.equals(previous.get("payloadHash"))) {
                throw ApiError.conflict("Chave de idempotência já utilizada com outros dados.");
            }
            return (Map<String, Object>) previous.get("responseJson");
        }
        Map<String, Object> result = execute.get();
        store.update("""
                insert into idempotency_keys (tenant,tenant_owner,actor_user_id,endpoint,key,payload_hash,response_json)
                values (?,?,?,?,?,?,cast(? as jsonb))
                """, context.tenant(), context.owner(), context.userId(), endpoint, key, hash, store.json(result));
        return result;
    }

    private String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
