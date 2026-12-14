package com.andromeda.almach.sales;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Audit;
import com.andromeda.almach.shared.ObjectStorage;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import com.andromeda.almach.shared.WorkspaceRecords;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

/**
 * Picture of a catalog item, kept in the private object storage and read through short-lived signed URLs.
 * Tenant scope needs a transaction, but uploads must not hold one open: each database step runs in its own
 * short transaction and the storage call happens between them.
 */
@Service
class CatalogImages {
    static final int MAX_BYTES = 512 * 1024;
    private static final String FEATURE = "SALES";
    private static final Duration URL_VALIDITY = Duration.ofMinutes(10);

    private final Scope scope;
    private final SqlStore store;
    private final WorkspaceRecords records;
    private final ObjectStorage storage;
    private final Audit audit;
    private final TransactionTemplate transaction;

    CatalogImages(Scope scope, SqlStore store, WorkspaceRecords records, ObjectStorage storage, Audit audit,
                  PlatformTransactionManager transactions) {
        this.scope = scope;
        this.store = store;
        this.records = records;
        this.storage = storage;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactions);
    }

    record Upload(String data) {
    }

    Map<String, Object> url(UUID id) {
        String key = transaction.execute(status -> {
            var context = scope.workspace("catalog.read", FEATURE);
            Object value = records.find("catalog_items", context, id, false).get("imageKey");
            if (value == null) throw ApiError.missing();
            return value.toString();
        });
        return signed(key);
    }

    Map<String, Object> upload(UUID id, Upload input) {
        byte[] content = decode(input == null ? null : input.data());
        String[] type = type(content);
        var context = transaction.execute(status -> {
            var scoped = scope.workspace("catalog.write", FEATURE);
            records.find("catalog_items", scoped, id, false);
            return scoped;
        });
        String key = "catalog-items/" + context.tenant() + "/" + context.workspaceId() + "/" + id + "/"
                + UUID.randomUUID() + "." + type[1];
        storage.put(key, content, type[0]);
        Object previous;
        try {
            previous = transaction.execute(status -> {
                var scoped = scope.workspace("catalog.write", FEATURE);
                Object old = records.find("catalog_items", scoped, id, true).get("imageKey");
                store.require("update catalog_items set image_key=?, updated_at=now() where tenant=? and workspace_id=? and id=? returning id",
                        key, scoped.tenant(), scoped.workspaceId(), id);
                audit.record(scoped, "UPDATE", "CATALOG_ITEM", id);
                return old;
            });
        } catch (RuntimeException error) {
            storage.delete(key);
            throw error;
        }
        if (previous != null) storage.delete(previous.toString());
        return signed(key);
    }

    void remove(UUID id) {
        Object previous = transaction.execute(status -> {
            var context = scope.workspace("catalog.write", FEATURE);
            Object old = records.find("catalog_items", context, id, true).get("imageKey");
            if (old == null) return null;
            store.require("update catalog_items set image_key=null, updated_at=now() where tenant=? and workspace_id=? and id=? returning id",
                    context.tenant(), context.workspaceId(), id);
            audit.record(context, "UPDATE", "CATALOG_ITEM", id);
            return old;
        });
        if (previous != null) storage.delete(previous.toString());
    }

    private Map<String, Object> signed(String key) {
        return Map.of("url", storage.signedUrl(key, URL_VALIDITY),
                "expiresAt", Instant.now().plus(URL_VALIDITY).toString());
    }

    private static byte[] decode(String data) {
        if (data == null || data.isBlank()) throw ApiError.bad("Envie a imagem.");
        if (data.length() > (MAX_BYTES / 3 + 1) * 4) throw ApiError.invalid("A imagem deve ter até 512 KB.");
        try {
            return Base64.getDecoder().decode(data.strip());
        } catch (IllegalArgumentException error) {
            throw ApiError.bad("Imagem inválida.");
        }
    }

    /** Content type and extension read from the file signature, never from what the client claims. */
    private static String[] type(byte[] content) {
        if (content.length > MAX_BYTES) throw ApiError.invalid("A imagem deve ter até 512 KB.");
        if (starts(content, 0, 0xFF, 0xD8, 0xFF)) return new String[]{"image/jpeg", "jpg"};
        if (starts(content, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) return new String[]{"image/png", "png"};
        if (starts(content, 0, 'R', 'I', 'F', 'F') && starts(content, 8, 'W', 'E', 'B', 'P')) {
            return new String[]{"image/webp", "webp"};
        }
        throw ApiError.invalid("Envie uma imagem JPG, PNG ou WebP.");
    }

    private static boolean starts(byte[] content, int offset, int... signature) {
        if (content.length < offset + signature.length) return false;
        int[] head = new int[signature.length];
        for (int index = 0; index < signature.length; index++) head[index] = content[offset + index] & 0xFF;
        return Arrays.equals(head, signature);
    }
}
