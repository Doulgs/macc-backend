package com.andromeda.almach.messaging;

import com.andromeda.almach.shared.*;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.UUID;

/** Meta deletes received files after seven days, so a copy goes to the private storage. Without storage, they last that long. */
@Component
class MessageMedia {
    private static final int MAX_ATTEMPTS = 6;
    private final SqlStore store;
    private final Scope scope;
    private final ObjectStorage storage;
    private final MessageChannels channels;
    private final WhatsAppGateway whatsApp;
    private final WorkspaceRecords records;
    private final TransactionTemplate transaction;

    MessageMedia(SqlStore store, Scope scope, ObjectStorage storage, MessageChannels channels, WhatsAppGateway whatsApp, WorkspaceRecords records,
                 PlatformTransactionManager manager) {
        this.store = store;
        this.scope = scope;
        this.storage = storage;
        this.channels = channels;
        this.whatsApp = whatsApp;
        this.records = records;
        this.transaction = new TransactionTemplate(manager);
    }

    void authorize(UUID id) {
        var source = transaction.execute(status -> {
            var context = scope.workspace("messages.read", MessageChannels.FEATURE);
            return source(context.tenant(), records.find("messages", context, id, false));
        });
        // A message erased by its author loses the file.
        if (source.key == null && source.mediaId == null) throw ApiError.missing();
    }

    File read(UUID id) {
        var source = transaction.execute(status -> {
            var context = scope.workspace("messages.read", MessageChannels.FEATURE);
            return source(context.tenant(), records.find("messages", context, id, false));
        });
        byte[] content;
        if (source.key != null) content = storage.get(source.key);
        else if (source.mediaId == null || source.token == null) throw ApiError.missing();
        else try {
            content = whatsApp.download(source.mediaId, source.token);
        } catch (WhatsAppGateway.Refused refused) {
            throw refused.asApiError();
        } catch (WhatsAppGateway.Unavailable unavailable) {
            throw unavailable.asApiError();
        } catch (WhatsAppGateway.TooLarge large) {
            throw ApiError.invalid("O arquivo é grande demais para abrir aqui. Veja no celular.");
        }
        return new File(MediaFile.base(source.type), source.name, content);
    }

    @Scheduled(initialDelayString = "${ALMACH_MESSAGE_MEDIA_INITIAL_DELAY_MS:30000}", fixedDelayString = "${ALMACH_MESSAGE_MEDIA_DELAY_MS:10000}")
    void keep() {
        if (!whatsApp.enabled() || !storage.enabled()) return;
        for (var target : store.rows("select * from almach_message_media_targets()")) {
            UUID id = (UUID) target.get("id");
            UUID tenant = (UUID) target.get("tenant");
            UUID owner = (UUID) target.get("tenantOwner");
            UUID workspace = (UUID) target.get("workspaceId");
            var source = transaction.execute(status -> {
                scope.bind(tenant, owner, workspace);
                return source(tenant, store.require("select * from messages where tenant=? and id=?", tenant, id));
            });
            String key = null;
            boolean finished = source.token == null || source.mediaId == null;
            if (!finished) try {
                byte[] content = whatsApp.download(source.mediaId, source.token);
                key = "messages/" + tenant + "/" + workspace + "/" + id;
                storage.put(key, content, MediaFile.base(source.type));
            } catch (WhatsAppGateway.TooLarge large) {
                finished = true;
            } catch (RuntimeException failure) {
                key = null;
                LoggerFactory.getLogger(MessageMedia.class).warn("Message file not kept yet id={} error={}", id, failure.getClass().getSimpleName());
            }
            String stored = key;
            boolean stop = finished;
            transaction.executeWithoutResult(status -> {
                scope.bind(tenant, owner, workspace);
                store.update("""
                        update messages set media_key=coalesce(?,media_key),media_attempts=media_attempts+1,updated_at=now(),
                            media_status=case when cast(? as text) is not null then 'STORED' when ? or media_attempts+1>=? then 'FAILED' else 'WAITING' end
                        where tenant=? and id=? and media_status='WAITING'
                        """, stored, stored, stop, MAX_ATTEMPTS, tenant, id);
            });
        }
    }

    private Source source(UUID tenant, Map<String, Object> message) {
        var channel = store.require("select id,status,access_token from message_channels where tenant=? and id=?", tenant, message.get("channelId"));
        return new Source((String) message.get("mediaKey"), (String) message.get("mediaId"), (String) message.get("mediaType"), (String) message.get("mediaName"),
                channel.get("accessToken") == null ? null : channels.token(channel));
    }

    record File(String type, String name, byte[] content) {
    }

    private record Source(String key, String mediaId, String type, String name, String token) {
    }
}
