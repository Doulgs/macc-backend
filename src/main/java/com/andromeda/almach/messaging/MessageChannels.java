package com.andromeda.almach.messaging;

import com.andromeda.almach.shared.*;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Numbers connected by each company. Meta is always called outside the database transactions. */
@Service
class MessageChannels {
    static final String FEATURE = "MESSAGING";
    static final String TABLE = "message_channels";
    static final String WHATSAPP = "WHATSAPP";
    private static final String FIELDS = "id,provider,display_name,display_address,status,status_detail,shared_with_app,token_expires_at,created_at";
    private static final String PHONE_FIELDS = "id,display_phone_number,verified_name,is_on_biz_app,platform_type";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long TEMPLATE_CACHE_MS = 300_000;
    private final SqlStore store;
    private final Scope scope;
    private final Audit audit;
    private final SecretBox secrets;
    private final WhatsAppGateway whatsApp;
    private final MessageViews views;
    private final WorkspaceRecords records;
    private final TransactionTemplate transaction;
    private final Map<UUID, CachedTemplates> templates = new ConcurrentHashMap<>();

    MessageChannels(SqlStore store, Scope scope, Audit audit, SecretBox secrets, WhatsAppGateway whatsApp, MessageViews views,
                    WorkspaceRecords records, PlatformTransactionManager manager) {
        this.views = views;
        this.store = store;
        this.scope = scope;
        this.audit = audit;
        this.secrets = secrets;
        this.whatsApp = whatsApp;
        this.records = records;
        this.transaction = new TransactionTemplate(manager);
    }

    Map<String, Object> list() {
        return transaction.execute(status -> {
            var context = scope.workspace("messages.read", FEATURE);
            var result = new LinkedHashMap<String, Object>();
            result.put("available", whatsApp.enabled());
            if (whatsApp.signupEnabled() && scope.permissions(context).contains("messages.manage"))
                result.put("signup", Map.of("appId", whatsApp.appId(), "configurationId", whatsApp.configurationId(), "version", whatsApp.version()));
            result.put("channels", store.rows("select " + FIELDS + " from message_channels where tenant=? and workspace_id=? and status<>'DISCONNECTED' order by created_at",
                    context.tenant(), context.workspaceId()));
            return result;
        });
    }

    Map<String, Object> connectWithSignup(MessagingRequests.Signup input) {
        authorize();
        try {
            var reply = whatsApp.exchange(input.code());
            String token = WhatsAppGateway.text(reply, "access_token");
            if (token == null) throw new WhatsAppGateway.Refused(0, "A Meta não confirmou a conexão. Tente conectar de novo.");
            long lifetime = reply.path("expires_in").asLong(0);
            return connect(input.accountId(), input.phoneNumberId(), token, lifetime > 0 ? Instant.now().plusSeconds(lifetime) : null);
        } catch (WhatsAppGateway.Refused refused) {
            throw refused.asApiError();
        } catch (WhatsAppGateway.Unavailable unavailable) {
            throw unavailable.asApiError();
        }
    }

    Map<String, Object> connectWithToken(MessagingRequests.TokenConnection input) {
        authorize();
        try {
            return connect(input.accountId(), input.phoneNumberId(), input.accessToken().strip(), null);
        } catch (WhatsAppGateway.Refused refused) {
            if (refused.code == WhatsAppErrors.TOKEN) throw ApiError.invalid("A Meta não aceitou este token. Confira se ele é permanente e foi gerado para o aplicativo deste sistema.");
            throw refused.asApiError();
        } catch (WhatsAppGateway.Unavailable unavailable) {
            throw unavailable.asApiError();
        }
    }

    private Scope.Context authorize() {
        if (!whatsApp.enabled()) throw new ApiError(HttpStatus.SERVICE_UNAVAILABLE, "CHANNEL_UNAVAILABLE", "A conexão com o WhatsApp ainda não foi configurada neste sistema.");
        return transaction.execute(status -> scope.workspace("messages.manage", FEATURE));
    }

    private Map<String, Object> connect(String accountId, String phoneNumberId, String token, Instant expires) {
        // The identifiers come from the browser. Only the token proves which numbers the person controls.
        JsonNode number = null;
        for (JsonNode candidate : whatsApp.get(accountId + "/phone_numbers", Map.of("fields", PHONE_FIELDS, "limit", "100"), token).path("data")) {
            // The connection of a number that stays in the phone app does not say which number it was.
            if (phoneNumberId == null ? candidate.path("is_on_biz_app").asBoolean(false) : phoneNumberId.equals(WhatsAppGateway.text(candidate, "id")))
                number = candidate;
        }
        if (number == null) throw new WhatsAppGateway.Refused(0, "Esta conexão não dá acesso ao número informado.");
        String id = WhatsAppGateway.text(number, "id");
        boolean shared = number.path("is_on_biz_app").asBoolean(false);
        var taken = store.row("select workspace_id from almach_message_channel(?,?)", WHATSAPP, id);
        var context = transaction.execute(status -> scope.workspace("messages.manage", FEATURE));
        if (taken != null && !context.workspaceId().equals(taken.get("workspaceId")))
            throw ApiError.conflict("Este número já está conectado a outra empresa no HourTech.");

        whatsApp.post(accountId + "/subscribed_apps", Map.of(), token);
        if (!shared && !"CLOUD_API".equals(WhatsAppGateway.text(number, "platform_type"))) {
            whatsApp.post(id + "/register", Map.of("messaging_product", "whatsapp", "pin", String.format("%06d", RANDOM.nextInt(1_000_000))), token);
        }
        var channel = save(accountId, id, number, shared, token, expires);
        if (shared) synchronize(id, token);
        return channel;
    }

    private Map<String, Object> save(String accountId, String phoneNumberId, JsonNode number, boolean shared, String token, Instant expires) {
        String name = Objects.requireNonNullElse(WhatsAppGateway.text(number, "verified_name"), "WhatsApp");
        String address = Objects.requireNonNullElse(WhatsAppGateway.text(number, "display_phone_number"), "");
        try {
            return transaction.execute(status -> {
                var context = scope.workspace("messages.manage", FEATURE);
                // A number that comes back keeps its conversations.
                var previous = store.row("""
                        select id from message_channels where tenant=? and workspace_id=? and provider=? and external_id=?
                        order by (status<>'DISCONNECTED') desc,updated_at desc limit 1 for update
                        """, context.tenant(), context.workspaceId(), WHATSAPP, phoneNumberId);
                UUID id = previous == null ? store.scalar("select uuidv7()", UUID.class) : (UUID) previous.get("id");
                String sealed = secrets.seal(token, id.toString());
                if (previous == null) {
                    store.insert(TABLE, context, "id", id, "provider", WHATSAPP, "external_id", phoneNumberId, "external_account_id", accountId,
                            "display_name", cut(name, 160), "display_address", cut(address, 40), "shared_with_app", shared,
                            "access_token", sealed, "token_expires_at", expires, "connected_by", context.userId());
                } else {
                    store.update("""
                            update message_channels set external_account_id=?,display_name=?,display_address=?,shared_with_app=?,access_token=?,
                                token_expires_at=?,connected_by=?,status='ACTIVE',status_detail=null,updated_at=now() where tenant=? and id=?
                            """, accountId, cut(name, 160), cut(address, 40), shared, sealed, expires, context.userId(), context.tenant(), id);
                }
                templates.remove(id);
                audit.record(context, "CONNECT", "MESSAGE_CHANNEL", id);
                views.reload(context, UUID.randomUUID().toString());
                return store.require("select " + FIELDS + " from message_channels where tenant=? and id=?", context.tenant(), id);
            });
        } catch (DuplicateKeyException taken) {
            throw ApiError.conflict("Este número já está conectado a outra empresa no HourTech.");
        }
    }

    /** Asks for the contacts and the past messages of the phone app. Meta accepts this only in the first 24 hours. */
    private void synchronize(String phoneNumberId, String token) {
        for (String type : List.of("smb_app_state_sync", "history")) {
            try {
                whatsApp.post(phoneNumberId + "/smb_app_data", Map.of("messaging_product", "whatsapp", "sync_type", type), token);
            } catch (WhatsAppGateway.Refused | WhatsAppGateway.Unavailable failure) {
                // The channel already works for new messages; only the past is missing.
                LoggerFactory.getLogger(MessageChannels.class).warn("WhatsApp synchronization {} was not started", type);
            }
        }
    }

    void disconnect(UUID id) {
        var removed = transaction.execute(status -> {
            var context = scope.workspace("messages.manage", FEATURE);
            var channel = records.find(TABLE, context, id, true);
            // Asking again for something already done is not an error.
            if ("DISCONNECTED".equals(channel.get("status"))) return null;
            store.update("update message_channels set status='DISCONNECTED',status_detail=null,access_token=null,token_expires_at=null,updated_at=now() where tenant=? and id=?",
                    context.tenant(), id);
            audit.record(context, "DISCONNECT", "MESSAGE_CHANNEL", id);
            views.reload(context, UUID.randomUUID().toString());
            return channel;
        });
        if (removed == null) return;
        templates.remove(id);
        String account = (String) removed.get("externalAccountId");
        if (Boolean.TRUE.equals(store.scalar("select almach_message_account_in_use(?,?)", Boolean.class, WHATSAPP, account))) return;
        try {
            whatsApp.unsubscribe(account, token(removed));
        } catch (WhatsAppGateway.Refused | WhatsAppGateway.Unavailable | IllegalStateException ignored) {
            // The number is already off here. Events that still arrive have no destination and are dropped.
        }
    }

    String token(Map<String, Object> channel) {
        return secrets.open((String) channel.get("accessToken"), channel.get("id").toString());
    }

    /** Called with the scope already bound. */
    void failed(Scope.Context context, UUID id, String detail) {
        store.update("update message_channels set status='ERROR',status_detail=?,updated_at=now() where tenant=? and id=? and status='ACTIVE'",
                cut(detail, 300), context.tenant(), id);
        views.reload(context, UUID.randomUUID().toString());
    }

    List<Template> templates(UUID id) {
        var channel = transaction.execute(status -> {
            var context = scope.workspace("messages.read", FEATURE);
            return records.find(TABLE, context, id, false);
        });
        if (!"ACTIVE".equals(channel.get("status"))) throw ApiError.conflict("O canal está desconectado.");
        var cached = templates.get(id);
        if (cached != null && cached.until > System.currentTimeMillis()) return cached.items;
        try {
            var result = new ArrayList<Template>();
            for (JsonNode item : whatsApp.get(channel.get("externalAccountId") + "/message_templates",
                    Map.of("status", "APPROVED", "fields", "name,language,category,parameter_format,components", "limit", "200"), token(channel)).path("data")) {
                var template = Template.read(item);
                if (template != null) result.add(template);
            }
            result.sort(Comparator.comparing(Template::name));
            templates.put(id, new CachedTemplates(List.copyOf(result), System.currentTimeMillis() + TEMPLATE_CACHE_MS));
            return result;
        } catch (WhatsAppGateway.Refused refused) {
            throw refused.asApiError();
        } catch (WhatsAppGateway.Unavailable unavailable) {
            throw unavailable.asApiError();
        }
    }

    static String cut(String value, int length) {
        return value.length() <= length ? value : value.substring(0, Character.isHighSurrogate(value.charAt(length - 1)) ? length - 1 : length);
    }

    private record CachedTemplates(List<Template> items, long until) {
    }
}
