package com.andromeda.almach.messaging;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.*;

/**
 * Receives what Meta reports. Each event is stored first, so an error or a restart never loses a message, and repeated or
 * late events end in the same state.
 */
@Component
class InboundEvents {
    private static final Logger LOG = LoggerFactory.getLogger(InboundEvents.class);
    private static final Set<String> FIELDS = Set.of("messages", "smb_message_echoes", "history");
    /** Order of the delivery states: a late notice never moves a message back. */
    private static final List<String> PROGRESS = List.of("PENDING", "UNCONFIRMED", "SENT", "DELIVERED", "READ");
    private final SqlStore store;
    private final Scope scope;
    private final Threads threads;
    private final MessageViews views;
    private final MessageChannels channels;
    private final WhatsAppGateway whatsApp;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;

    InboundEvents(SqlStore store, Scope scope, Threads threads, MessageViews views, MessageChannels channels, WhatsAppGateway whatsApp, ObjectMapper json,
                  PlatformTransactionManager manager) {
        this.store = store;
        this.scope = scope;
        this.threads = threads;
        this.views = views;
        this.channels = channels;
        this.whatsApp = whatsApp;
        this.json = json;
        this.transaction = new TransactionTemplate(manager);
    }

    void receive(byte[] body, String signature) {
        if (!whatsApp.signed(body, signature)) throw ApiError.forbidden();
        JsonNode event;
        try {
            event = json.readTree(body);
        } catch (JacksonException invalid) {
            throw ApiError.bad("Evento inválido.");
        }
        if (!"whatsapp_business_account".equals(WhatsAppGateway.text(event, "object"))) return;
        for (JsonNode entry : event.path("entry")) {
            for (JsonNode change : entry.path("changes")) {
                String field = WhatsAppGateway.text(change, "field");
                String number = WhatsAppGateway.text(change.path("value").path("metadata"), "phone_number_id");
                if (field == null || number == null || !FIELDS.contains(field)) continue;
                var channel = store.row("select * from almach_message_channel(?,?)", MessageChannels.WHATSAPP, number);
                if (channel == null) continue;
                UUID id = transaction.execute(status -> {
                    scope.bind((UUID) channel.get("tenant"), (UUID) channel.get("tenantOwner"), (UUID) channel.get("workspaceId"));
                    return (UUID) store.require("""
                            insert into message_events (tenant,tenant_owner,workspace_id,channel_id,field,payload,available_at)
                            values (?,?,?,?,?,cast(? as jsonb),now()) returning id
                            """, channel.get("tenant"), channel.get("tenantOwner"), channel.get("workspaceId"), channel.get("id"), field,
                            // PostgreSQL cannot keep this character, and no message needs it.
                            json.writeValueAsString(change.path("value")).replace("\\u0000", "")).get("id");
                });
                // A history can have thousands of messages, so it waits for the worker and the reply goes out in time.
                if (!field.equals("history")) attempt(id, channel);
            }
        }
    }

    @Scheduled(initialDelayString = "${ALMACH_MESSAGE_EVENTS_INITIAL_DELAY_MS:20000}", fixedDelayString = "${ALMACH_MESSAGE_EVENTS_DELAY_MS:3000}")
    void retry() {
        if (!whatsApp.enabled()) return;
        for (var target : store.rows("select * from almach_message_event_targets()")) attempt((UUID) target.get("id"), target);
    }

    @Scheduled(initialDelay = 300_000, fixedDelay = 3_600_000)
    void purge() {
        store.row("select almach_purge_message_events()");
    }

    private void attempt(UUID id, Map<String, Object> target) {
        UUID tenant = (UUID) target.get("tenant");
        UUID owner = (UUID) target.get("tenantOwner");
        UUID workspace = (UUID) target.get("workspaceId");
        try {
            transaction.executeWithoutResult(status -> {
                scope.bind(tenant, owner, workspace);
                var event = store.row("select channel_id,field,payload::text as body from message_events where tenant=? and id=? for update skip locked", tenant, id);
                if (event == null) return;
                process(new Scope.Context(tenant, owner, null, workspace, null, null), id, (UUID) event.get("channelId"),
                        (String) event.get("field"), json.readTree((String) event.get("body")));
                store.update("delete from message_events where tenant=? and id=?", tenant, id);
            });
        } catch (RuntimeException failure) {
            LOG.warn("Message event deferred id={} error={}", id, failure.getClass().getSimpleName());
            transaction.executeWithoutResult(status -> {
                scope.bind(tenant, owner, workspace);
                store.update("""
                        update message_events set attempts=attempts+1,available_at=now()+make_interval(secs => least(3600,5*power(2,attempts)::integer))
                        where tenant=? and id=?
                        """, tenant, id);
            });
        }
    }

    private void process(Scope.Context context, UUID event, UUID channel, String field, JsonNode value) {
        threads.lock(channel);
        var contacts = new HashMap<String, JsonNode>();
        for (JsonNode contact : value.path("contacts")) {
            for (String key : List.of("user_id", "wa_id")) {
                if (WhatsAppGateway.text(contact, key) != null) contacts.put(WhatsAppGateway.text(contact, key), contact);
            }
        }
        for (JsonNode message : value.path("messages")) {
            if (message.has("group_id")) continue;
            String user = WhatsAppGateway.text(message, "from_user_id");
            String phone = WhatsAppGateway.text(message, "from");
            if ("system".equals(WhatsAppGateway.text(message, "type"))) changeIdentity(context, channel, message, user, phone);
            else record(context, channel, contact(contacts, user, phone), message, "IN", false, null);
        }
        for (JsonNode echo : value.path("message_echoes")) {
            record(context, channel, contact(contacts, WhatsAppGateway.text(echo, "to_user_id"), WhatsAppGateway.text(echo, "to")), echo, "OUT", false, "SENT");
        }
        for (JsonNode status : value.path("statuses")) status(context, channel, status);
        if (field.equals("history")) {
            history(context, channel, value);
            views.reload(context, event.toString());
        }
    }

    private static Threads.Contact contact(Map<String, JsonNode> contacts, String user, String phone) {
        JsonNode known = contacts.get(user) != null ? contacts.get(user) : contacts.get(phone);
        String number = phone == null && known != null ? WhatsAppGateway.text(known, "wa_id") : phone;
        if (number != null) number = number.replaceAll("\\D", "");
        return new Threads.Contact(user, number == null || !number.matches("[0-9]{6,20}") ? null : number,
                known == null ? null : WhatsAppGateway.text(known.path("profile"), "name"),
                known == null ? null : WhatsAppGateway.text(known.path("profile"), "username"));
    }

    private void history(Scope.Context context, UUID channel, JsonNode value) {
        String business = Objects.requireNonNullElse(WhatsAppGateway.text(value.path("metadata"), "display_phone_number"), "").replaceAll("\\D", "");
        for (JsonNode part : value.path("history")) {
            for (JsonNode thread : part.path("threads")) {
                JsonNode about = thread.path("context");
                String phone = Objects.requireNonNullElse(WhatsAppGateway.text(thread, "id"), Objects.requireNonNullElse(WhatsAppGateway.text(about, "wa_id"), ""));
                var contact = new Threads.Contact(WhatsAppGateway.text(about, "user_id"), phone.matches("[0-9]{6,20}") ? phone : null, null,
                        WhatsAppGateway.text(about, "username"));
                for (JsonNode message : thread.path("messages")) {
                    boolean sent = business.equals(Objects.requireNonNullElse(WhatsAppGateway.text(message, "from"), "").replaceAll("\\D", ""));
                    String state = Objects.requireNonNullElse(WhatsAppGateway.text(message.path("history_context"), "status"), "sent");
                    record(context, channel, contact, message, sent ? "OUT" : "IN", true, switch (state.toLowerCase(Locale.ROOT)) {
                        case "delivered" -> "DELIVERED";
                        case "read", "played" -> "READ";
                        case "error" -> "FAILED";
                        default -> "SENT";
                    });
                }
            }
        }
    }

    private void record(Scope.Context context, UUID channel, Threads.Contact contact, JsonNode message, String direction, boolean past, String state) {
        String external = WhatsAppGateway.text(message, "id");
        if (external == null || contact.userId() == null && contact.phone() == null) return;
        String type = Objects.requireNonNullElse(WhatsAppGateway.text(message, "type"), "unsupported");
        // Removals and edits made in the phone app refer to a message that already exists.
        if (type.equals("revoke") || type.equals("edit")) {
            amend(context, channel, message, type);
            return;
        }
        var content = Content.read(type, message);
        Instant when = instant(WhatsAppGateway.text(message, "timestamp"));
        // Meta informs whole seconds. A new message goes after what was written here in the same second.
        if (!past) when = when.plusMillis(999).isAfter(Instant.now()) ? Instant.now() : when.plusMillis(999);
        var conversation = threads.resolve(context, channel, contact);
        UUID id = (UUID) conversation.get("id");
        boolean incoming = direction.equals("IN");
        var added = store.row("""
                insert into messages (tenant,tenant_owner,workspace_id,channel_id,conversation_id,direction,kind,body,status,external_id,
                    reply_to_external_id,occurred_at,media_id,media_type,media_name,media_status)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) on conflict (channel_id,external_id) do nothing returning id
                """, context.tenant(), context.owner(), context.workspaceId(), channel, id, direction, content.kind(), content.body(),
                incoming ? "RECEIVED" : state, external, content.replyTo() != null ? content.replyTo() : WhatsAppGateway.text(message.path("context"), "id"), when,
                content.mediaId(), content.mediaType(), content.mediaName(), content.mediaId() == null ? null : "WAITING");
        if (added == null) return;
        store.update("""
                update conversations set unread_count=unread_count+?,status=case when ? then 'OPEN' else status end,
                    last_inbound_at=case when ? then greatest(last_inbound_at,?) else last_inbound_at end,
                    last_message_preview=case when last_message_direction is null or ?>=last_message_at then ? else last_message_preview end,
                    last_message_direction=case when last_message_direction is null or ?>=last_message_at then ? else last_message_direction end,
                    last_message_at=case when last_message_direction is null then ? else greatest(last_message_at,?) end,updated_at=now()
                where tenant=? and id=?
                """, incoming && !past ? 1 : 0, incoming && !past, incoming, when, when, Conversations.preview(content.kind(), content.body()),
                when, direction, when, when, context.tenant(), id);
        if (!past) views.changed(context, id, (UUID) added.get("id"));
    }

    private void amend(Scope.Context context, UUID channel, JsonNode message, String type) {
        JsonNode change = message.path(type);
        String original = WhatsAppGateway.text(change, "original_message_id");
        if (original == null) return;
        String text = type.equals("revoke") ? "Mensagem apagada" : WhatsAppGateway.text(change.path("message").path("text"), "body");
        if (text == null) return;
        var amended = store.row("""
                update messages set body=?,kind=case when ? then 'TEXT' else kind end,media_id=case when ? then null else media_id end,
                    media_status=case when ? then null else media_status end,updated_at=now() where tenant=? and channel_id=? and external_id=? returning id
                """, text, type.equals("revoke"), type.equals("revoke"), type.equals("revoke"), context.tenant(), channel, original);
        if (amended != null) views.changed(context, null, (UUID) amended.get("id"));
    }

    /** A new phone creates a new user id. The conversation continues with the same person. */
    private void changeIdentity(Scope.Context context, UUID channel, JsonNode message, String user, String phone) {
        JsonNode system = message.path("system");
        String previous = Objects.requireNonNullElse(WhatsAppGateway.text(system, "previous_user_id"), user == null ? "" : user);
        String nextUser = WhatsAppGateway.text(system, "user_id");
        String nextPhone = WhatsAppGateway.text(system, "wa_id");
        var conversation = store.row("select id from conversations where channel_id=? and (contact_user_id=? or contact_phone=?) order by (contact_user_id=?) desc nulls last limit 1 for update",
                channel, previous, phone, previous);
        if (conversation == null || nextUser == null && nextPhone == null) return;
        if (store.row("select id from conversations where channel_id=? and id<>? and (contact_user_id=? or contact_phone=?)",
                channel, conversation.get("id"), nextUser, nextPhone) != null) return;
        store.update("update conversations set contact_user_id=coalesce(?,contact_user_id),contact_phone=?,updated_at=now() where tenant=? and id=?",
                nextUser, nextPhone, context.tenant(), conversation.get("id"));
        views.changed(context, (UUID) conversation.get("id"), null);
    }

    private void status(Scope.Context context, UUID channel, JsonNode status) {
        String external = WhatsAppGateway.text(status, "id");
        String state = switch (Objects.requireNonNullElse(WhatsAppGateway.text(status, "status"), "")) {
            case "sent" -> "SENT";
            case "delivered" -> "DELIVERED";
            case "read", "played" -> "READ";
            case "failed" -> "FAILED";
            default -> null;
        };
        if (external == null || state == null) return;
        String ours = WhatsAppGateway.text(status, "biz_opaque_callback_data");
        UUID id = null;
        try {
            if (ours != null) id = UUID.fromString(ours);
        } catch (IllegalArgumentException another) {
            // Set by some other tool that uses the same number.
        }
        var message = store.row("select id,status,external_id from messages where tenant=? and channel_id=? and direction='OUT' and (external_id=? or id=?) order by (external_id=?) desc nulls last limit 1 for update",
                context.tenant(), channel, external, id, external);
        if (message == null) return;
        String current = (String) message.get("status");
        JsonNode error = status.path("errors").path(0);
        boolean fails = state.equals("FAILED") && !List.of("DELIVERED", "READ").contains(current);
        boolean advances = !state.equals("FAILED") && PROGRESS.indexOf(state) > PROGRESS.indexOf(current) && !current.equals("FAILED");
        if (fails || advances) {
            store.update("update messages set status=?,error_detail=?,external_id=coalesce(external_id,?),updated_at=now() where tenant=? and id=?",
                    state, fails ? WhatsAppErrors.describe(error.path("code").asInt(0)) : null, external, context.tenant(), message.get("id"));
            views.changed(context, null, (UUID) message.get("id"));
        }
    }

    private static Instant instant(String seconds) {
        try {
            var value = Instant.ofEpochSecond(Long.parseLong(seconds));
            return value.isAfter(Instant.now()) ? Instant.now() : value;
        } catch (NumberFormatException | java.time.DateTimeException invalid) {
            return Instant.now();
        }
    }

    /** What is kept of each kind of message. */
    private record Content(String kind, String body, String mediaId, String mediaType, String mediaName, String replyTo) {
        static Content read(String type, JsonNode message) {
            JsonNode part = message.path(type);
            return switch (type) {
                case "text" -> text(WhatsAppGateway.text(part, "body"));
                case "button" -> text(WhatsAppGateway.text(part, "text"));
                case "interactive" -> text(Objects.requireNonNullElse(WhatsAppGateway.text(part.path("button_reply"), "title"),
                        Objects.requireNonNullElse(WhatsAppGateway.text(part.path("list_reply"), "title"), "Resposta de formulário")));
                case "image", "audio", "video", "document", "sticker" -> new Content(type.toUpperCase(Locale.ROOT),
                        Objects.requireNonNullElse(WhatsAppGateway.text(part, "caption"), ""), limit(WhatsAppGateway.text(part, "id"), 128),
                        limit(WhatsAppGateway.text(part, "mime_type"), 128), limit(WhatsAppGateway.text(part, "filename"), 240), null);
                case "location" -> new Content("LOCATION", String.join("\n", java.util.stream.Stream.of(WhatsAppGateway.text(part, "name"),
                        WhatsAppGateway.text(part, "address"), part.path("latitude").asDouble(0) + "," + part.path("longitude").asDouble(0))
                        .filter(Objects::nonNull).toList()), null, null, null, null);
                case "contacts" -> new Content("CONTACTS", contacts(part), null, null, null, null);
                case "reaction" -> new Content("REACTION", Objects.requireNonNullElse(WhatsAppGateway.text(part, "emoji"), ""), null, null, null,
                        WhatsAppGateway.text(part, "message_id"));
                case "media_placeholder" -> new Content("UNSUPPORTED", "Arquivo antigo, disponível só no celular", null, null, null, null);
                default -> new Content("UNSUPPORTED", "", null, null, null, null);
            };
        }

        private static Content text(String body) {
            return new Content("TEXT", body == null ? "" : body, null, null, null, null);
        }

        private static String limit(String value, int length) {
            return value == null ? null : MessageChannels.cut(value, length);
        }

        private static String contacts(JsonNode list) {
            var lines = new ArrayList<String>();
            for (JsonNode contact : list) {
                String name = WhatsAppGateway.text(contact.path("name"), "formatted_name");
                String phone = WhatsAppGateway.text(contact.path("phones").path(0), "phone");
                lines.add(String.join(" ", java.util.stream.Stream.of(name, phone).filter(Objects::nonNull).toList()));
            }
            return String.join("\n", lines);
        }
    }
}
