package com.andromeda.almach.messaging;

import com.andromeda.almach.shared.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;

/** Conversations with customers. A message is stored before it is sent, and Meta is called with no transaction open. */
@Service
class Conversations {
    private static final String FEATURE = MessageChannels.FEATURE;
    private static final String TABLE = "conversations";
    private static final Duration WINDOW = Duration.ofHours(24);
    private static final String FIELDS = MessageViews.CONVERSATION;
    private static final String FROM = MessageViews.CONVERSATIONS;
    private final SqlStore store;
    private final Scope scope;
    private final Audit audit;
    private final MessageChannels channels;
    private final Threads threads;
    private final MessageViews views;
    private final WhatsAppGateway whatsApp;
    private final WorkspaceRecords records;
    private final TransactionTemplate transaction;

    Conversations(SqlStore store, Scope scope, Audit audit, MessageChannels channels, Threads threads, MessageViews views, WhatsAppGateway whatsApp,
                  WorkspaceRecords records, PlatformTransactionManager manager) {
        this.store = store;
        this.scope = scope;
        this.audit = audit;
        this.channels = channels;
        this.threads = threads;
        this.views = views;
        this.whatsApp = whatsApp;
        this.records = records;
        this.transaction = new TransactionTemplate(manager);
    }

    private <T> T read(Function<Scope.Context, T> work) {
        return transaction.execute(status -> work.apply(scope.workspace("messages.read", FEATURE)));
    }

    private <T> T write(Function<Scope.Context, T> work) {
        return transaction.execute(status -> work.apply(scope.workspace("messages.write", FEATURE)));
    }

    PageResponse<Map<String, Object>> list(int page, int size, String status, String assignee, String q, UUID customerId) {
        long offset = PageResponse.offset(page, size);
        return read(context -> {
            var where = new StringBuilder(" where c.tenant=? and c.workspace_id=?");
            var args = new ArrayList<Object>(List.of(context.tenant(), context.workspaceId()));
            if (status != null && !status.isBlank()) {
                where.append(" and c.status=?");
                args.add(status);
            }
            if ("me".equals(assignee)) {
                where.append(" and c.assigned_user_id=?");
                args.add(context.userId());
            } else if ("none".equals(assignee)) {
                where.append(" and c.assigned_user_id is null");
            }
            if (customerId != null) {
                where.append(" and c.customer_id=?");
                args.add(customerId);
            }
            if (q != null && !q.isBlank()) {
                if (q.length() > 100) throw ApiError.bad("Busca muito longa.");
                String term = "%" + q.strip().replaceAll("([\\\\%_])", "\\\\$1") + "%";
                where.append(" and (c.contact_name ilike ? or c.contact_username ilike ? or exists (select 1 from customers k where k.id=c.customer_id and k.name ilike ?)");
                args.addAll(List.of(term, term, term));
                String digits = q.replaceAll("\\D", "");
                if (digits.length() >= 4) {
                    where.append(" or c.contact_phone like ?");
                    args.add("%" + digits + "%");
                }
                where.append(")");
            }
            long count = store.scalar("select count(*)" + FROM + where, Long.class, args.toArray());
            args.add(size);
            args.add(offset);
            return PageResponse.of(store.rows("select " + FIELDS + FROM + where + " order by c.last_message_at desc,c.id desc limit ? offset ?", args.toArray()),
                    page, size, count);
        });
    }

    Map<String, Object> unread() {
        return read(context -> Map.of("conversations", views.unread(context)));
    }

    Map<String, Object> get(UUID id) {
        return read(context -> views.conversation(context, id));
    }

    /** Current state, also sent to the other open screens. */
    private Map<String, Object> changed(Scope.Context context, UUID id) {
        views.changed(context, id, null);
        return views.conversation(context, id);
    }

    /** Newest first. The cursor is the oldest message already on the screen. */
    Map<String, Object> messages(UUID id, UUID before, int size) {
        if (size < 1 || size > 100) throw ApiError.bad("Quantidade inválida.");
        return read(context -> {
            records.find(TABLE, context, id, false);
            var args = new ArrayList<Object>(List.of(context.tenant(), context.workspaceId(), id));
            String cursor = "";
            if (before != null) {
                cursor = " and (m.occurred_at,m.id)<(select x.occurred_at,x.id from messages x where x.tenant=? and x.conversation_id=? and x.id=?)";
                args.addAll(List.of(context.tenant(), id, before));
            }
            args.add(size + 1);
            var rows = store.rows("select " + MessageViews.MESSAGE + " from messages m where m.tenant=? and m.workspace_id=? and m.conversation_id=?"
                    + cursor + " order by m.occurred_at desc,m.id desc limit ?", args.toArray());
            boolean more = rows.size() > size;
            return Map.of("items", more ? rows.subList(0, size) : rows, "hasMore", more);
        });
    }

    List<Map<String, Object>> assignees() {
        return write(context -> store.rows("""
                select u.id,coalesce(u.display_name,u.full_name) as name from workspace_members m join users u on u.id=m.user_id
                where m.tenant=? and m.workspace_id=? and m.status='ACTIVE' and u.status='ACTIVE' and m.workspace_role<>'VIEWER' order by name,u.id limit 200
                """, context.tenant(), context.workspaceId()));
    }

    Map<String, Object> start(MessagingRequests.NewConversation input) {
        return write(context -> {
            var channel = records.find(MessageChannels.TABLE, context, input.channelId(), false);
            if (!"ACTIVE".equals(channel.get("status"))) throw ApiError.conflict("O canal está desconectado.");
            String name = input.name();
            String number = input.phone();
            if (input.customerId() != null) {
                var customer = records.active("customers", context, input.customerId());
                name = (String) customer.get("name");
                if (number == null || number.isBlank()) number = java.util.stream.Stream.of("whatsapp", "mobilePhone", "phone")
                        .map(key -> (String) customer.get(key)).filter(value -> value != null && !value.isBlank()).findFirst().orElse(null);
            }
            String phone = Threads.phone(number);
            if (phone == null) throw ApiError.invalid("Informe um telefone com DDD.");
            threads.lock(input.channelId());
            var conversation = threads.resolve(context, input.channelId(), new Threads.Contact(null, phone, null, null));
            UUID id = (UUID) conversation.get("id");
            store.update("update conversations set status='OPEN',contact_name=case when contact_name='' then ? else contact_name end,customer_id=coalesce(customer_id,?),updated_at=now() where id=?",
                    name == null ? "" : name.strip(), input.customerId(), id);
            return changed(context, id);
        });
    }

    Map<String, Object> changeStatus(UUID id, String status) {
        return write(context -> {
            records.find(TABLE, context, id, true);
            store.update("update conversations set status=?,updated_at=now() where tenant=? and id=?", status, context.tenant(), id);
            audit.record(context, status.equals("OPEN") ? "REOPEN" : "CLOSE", "CONVERSATION", id);
            return changed(context, id);
        });
    }

    Map<String, Object> assign(UUID id, UUID user) {
        return write(context -> {
            records.find(TABLE, context, id, true);
            if (user != null) store.require("""
                    select id from workspace_members where tenant=? and workspace_id=? and user_id=? and status='ACTIVE' and workspace_role<>'VIEWER'
                    """, context.tenant(), context.workspaceId(), user);
            store.update("update conversations set assigned_user_id=?,updated_at=now() where tenant=? and id=?", user, context.tenant(), id);
            audit.record(context, "ASSIGN", "CONVERSATION", id);
            return changed(context, id);
        });
    }

    Map<String, Object> linkCustomer(UUID id, UUID customer) {
        return write(context -> {
            records.find(TABLE, context, id, true);
            if (customer != null) records.active("customers", context, customer);
            store.update("update conversations set customer_id=?,updated_at=now() where tenant=? and id=?", customer, context.tenant(), id);
            audit.record(context, "LINK_CUSTOMER", "CONVERSATION", id);
            return changed(context, id);
        });
    }

    /** Clears the counter and tells the customer that the messages were read. */
    void markRead(UUID id) {
        var pending = write(context -> {
            var conversation = records.find(TABLE, context, id, true);
            if (Integer.valueOf(0).equals(conversation.get("unreadCount"))) return null;
            store.update("update conversations set unread_count=0 where tenant=? and id=?", context.tenant(), id);
            views.changed(context, id, null);
            var channel = records.find(MessageChannels.TABLE, context, (UUID) conversation.get("channelId"), false);
            var last = store.row("""
                    select external_id from messages where tenant=? and conversation_id=? and direction='IN' and external_id is not null
                    order by occurred_at desc,id desc limit 1
                    """, context.tenant(), id);
            return last == null || !"ACTIVE".equals(channel.get("status")) ? null
                    : new Object[]{channel.get("externalId"), channels.token(channel), last.get("externalId")};
        });
        if (pending == null) return;
        try {
            whatsApp.post(pending[0] + "/messages", Map.of("messaging_product", "whatsapp", "status", "read", "message_id", pending[2]), (String) pending[1]);
        } catch (WhatsAppGateway.Refused | WhatsAppGateway.Unavailable ignored) {
            // The blue ticks are a courtesy; the conversation is read here either way.
        }
    }

    Map<String, Object> sendText(UUID id, MessagingRequests.Text input, String key) {
        String text = input.text().strip();
        return send(id, key, false, "TEXT", text, null, input.replyTo(), target -> {
            target.put("type", "text");
            target.put("text", Map.of("body", text, "preview_url", true));
        });
    }

    Map<String, Object> sendTemplate(UUID id, MessagingRequests.TemplateMessage input, String key) {
        UUID channel = read(context -> (UUID) records.find(TABLE, context, id, false).get("channelId"));
        var template = channels.templates(channel).stream()
                .filter(item -> item.name().equals(input.name()) && item.language().equals(input.language())).findFirst()
                .orElseThrow(() -> ApiError.invalid("O modelo não está mais disponível. Atualize a lista."));
        var payload = template.payload(input.values());
        return send(id, key, true, "TEMPLATE", template.render(input.values()), null, null, target -> {
            target.put("type", "template");
            target.put("template", payload);
        });
    }

    Map<String, Object> sendAttachment(UUID id, MessagingRequests.Attachment input, String key) {
        var file = MediaFile.decode(input.name(), input.data());
        String caption = input.caption() == null ? "" : input.caption().strip();
        return send(id, key, false, file.kind(), caption, file, null, target -> {
            String type = file.kind().toLowerCase(Locale.ROOT);
            var media = new LinkedHashMap<String, Object>();
            media.put("id", target.remove("uploaded"));
            if (!caption.isEmpty()) media.put("caption", caption);
            if (type.equals("document")) media.put("filename", file.name());
            target.put("type", type);
            target.put(type, media);
        });
    }

    private Map<String, Object> send(UUID id, String key, boolean template, String kind, String body, MediaFile file, UUID replyTo,
                                     java.util.function.Consumer<Map<String, Object>> content) {
        if (key != null && !key.matches("[A-Za-z0-9_-]{8,128}")) throw ApiError.bad("Chave de envio inválida.");
        var draft = write(context -> {
            var conversation = records.find(TABLE, context, id, true);
            if (key != null) {
                // A repeated request returns the message that already exists and never sends it twice.
                var existing = store.row("select id from messages where conversation_id=? and client_key=?", id, key);
                if (existing != null) return new Draft((UUID) existing.get("id"), context, null, null, null);
            }
            var channel = records.find(MessageChannels.TABLE, context, (UUID) conversation.get("channelId"), false);
            if (!"ACTIVE".equals(channel.get("status")))
                throw ApiError.conflict("O canal está desconectado. Conecte o WhatsApp novamente para enviar.");
            Instant inbound = (Instant) conversation.get("lastInboundAt");
            if (!template && (inbound == null || inbound.plus(WINDOW).isBefore(Instant.now())))
                throw new ApiError(HttpStatus.UNPROCESSABLE_CONTENT, "MESSAGE_WINDOW_CLOSED",
                        "Passaram 24 horas da última mensagem do cliente. Use um modelo aprovado.");
            String reply = replyTo == null ? null : (String) store.require("select external_id from messages where tenant=? and conversation_id=? and id=? and external_id is not null",
                    context.tenant(), id, replyTo).get("externalId");
            var message = store.insert("messages", context, "channel_id", channel.get("id"), "conversation_id", id, "direction", "OUT",
                    "kind", kind, "body", body, "status", "PENDING", "client_key", key, "sent_by", context.userId(), "reply_to_external_id", reply,
                    "media_type", file == null ? null : file.type(), "media_name", file == null ? null : file.name());
            UUID messageId = (UUID) message.get("id");
            store.update("""
                    update conversations set status='OPEN',unread_count=0,last_message_at=now(),last_message_preview=?,last_message_direction='OUT',
                        assigned_user_id=coalesce(assigned_user_id,?),updated_at=now() where tenant=? and id=?
                    """, preview(kind, body), context.userId(), context.tenant(), id);
            views.changed(context, id, messageId);
            var target = new LinkedHashMap<String, Object>();
            target.put("messaging_product", "whatsapp");
            target.put("recipient_type", "individual");
            if (conversation.get("contactPhone") != null) target.put("to", "+" + conversation.get("contactPhone"));
            else target.put("recipient", conversation.get("contactUserId"));
            if (reply != null) target.put("context", Map.of("message_id", reply));
            // Comes back in every delivery notice, which may arrive before the reply below.
            target.put("biz_opaque_callback_data", messageId.toString());
            return new Draft(messageId, context, channel, channels.token(channel), target);
        });
        if (draft.target != null) deliver(draft, file, content);
        return read(context -> views.message(context, draft.id));
    }

    private void deliver(Draft draft, MediaFile file, java.util.function.Consumer<Map<String, Object>> content) {
        String number = (String) draft.channel.get("externalId");
        String media = null;
        try {
            if (file != null) {
                try {
                    media = whatsApp.upload(number, file.content(), file.type(), file.name(), draft.token);
                } catch (WhatsAppGateway.Unavailable unavailable) {
                    // Only the file was at stake, so it is certain that the customer received nothing.
                    throw new WhatsAppGateway.Refused(0, "O arquivo não foi enviado. Tente novamente.");
                }
                draft.target.put("uploaded", media);
            }
            content.accept(draft.target);
            var reply = whatsApp.post(number + "/messages", draft.target, draft.token);
            settle(draft, "SENT", WhatsAppGateway.text(reply.path("messages").path(0), "id"), null, media, reply.path("contacts").path(0));
        } catch (WhatsAppGateway.Refused refused) {
            settle(draft, "FAILED", null, refused.getMessage(), media, null);
            if (refused.code == WhatsAppErrors.TOKEN) transaction.executeWithoutResult(status -> {
                bind(draft.context);
                channels.failed(draft.context, (UUID) draft.channel.get("id"), refused.getMessage());
            });
        } catch (WhatsAppGateway.Unavailable unavailable) {
            settle(draft, "UNCONFIRMED", null, "O WhatsApp não confirmou o envio. Verifique antes de mandar de novo.", media, null);
        }
    }

    private void settle(Draft draft, String status, String externalId, String error, String media, JsonNode contact) {
        transaction.executeWithoutResult(ignored -> {
            bind(draft.context);
            // A delivery notice may have come first; it is never replaced by an older state.
            store.update("""
                    update messages set status=case when status='PENDING' then ? else status end,external_id=coalesce(external_id,?),
                        error_detail=case when status='PENDING' then ? else error_detail end,media_id=?,
                        media_status=case when cast(? as text) is null then null else 'WAITING' end,updated_at=now()
                    where tenant=? and id=?
                    """, status, externalId, error, media, media, draft.context.tenant(), draft.id);
            String phone = contact == null ? null : WhatsAppGateway.text(contact, "wa_id");
            if (phone != null && phone.matches("[0-9]{6,20}")) {
                UUID channel = (UUID) draft.channel.get("id");
                threads.lock(channel);
                // WhatsApp answers with the number it really uses, which is the one in the next events.
                store.update("""
                        update conversations c set contact_phone=? where c.id=(select conversation_id from messages where id=?) and c.contact_phone is not null
                          and not exists (select 1 from conversations o where o.channel_id=c.channel_id and o.contact_phone=? and o.id<>c.id)
                        """, phone, draft.id, phone);
            }
            views.changed(draft.context, null, draft.id);
        });
    }

    private void bind(Scope.Context context) {
        scope.bind(context.tenant(), context.owner(), context.workspaceId());
    }

    static String preview(String kind, String body) {
        String text = body.strip().replaceAll("\\s+", " ");
        String label = switch (kind) {
            case "IMAGE" -> "Foto";
            case "AUDIO" -> "Áudio";
            case "VIDEO" -> "Vídeo";
            case "DOCUMENT" -> "Documento";
            case "STICKER" -> "Figurinha";
            case "LOCATION" -> "Localização";
            case "CONTACTS" -> "Contato";
            case "REACTION" -> "Reagiu";
            case "UNSUPPORTED" -> "Mensagem não suportada";
            default -> "";
        };
        return MessageChannels.cut(label.isEmpty() ? text : text.isEmpty() ? label : label + ": " + text, 160);
    }

    private record Draft(UUID id, Scope.Context context, Map<String, Object> channel, String token, Map<String, Object> target) {
    }
}
