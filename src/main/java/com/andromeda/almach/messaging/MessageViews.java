package com.andromeda.almach.messaging;

import com.andromeda.almach.realtime.Realtime;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** The same shape for the API and for the events, so a screen can put an event straight in its cache. */
@Component
class MessageViews {
    static final String CONVERSATION = """
            c.id,c.channel_id,h.provider,h.display_name as channel_name,h.status as channel_status,c.customer_id,
            (select k.name from customers k where k.id=c.customer_id) as customer_name,c.contact_name,c.contact_username,c.contact_phone,
            c.status,c.assigned_user_id,(select coalesce(u.display_name,u.full_name) from users u where u.id=c.assigned_user_id) as assigned_name,
            c.unread_count,c.last_message_at,c.last_message_preview,c.last_message_direction,c.last_inbound_at + interval '24 hours' as window_ends_at,c.version
            """;
    static final String CONVERSATIONS = " from conversations c join message_channels h on h.id=c.channel_id ";
    static final String MESSAGE = """
            m.id,m.conversation_id,m.direction,m.kind,m.body,m.status,m.error_detail,m.occurred_at,m.media_type,m.media_name,m.media_status,
            (m.media_id is not null or m.media_key is not null) as has_media,
            (select coalesce(u.display_name,u.full_name) from users u where u.id=m.sent_by) as sender_name,
            (select r.id from messages r where r.channel_id=m.channel_id and r.external_id=m.reply_to_external_id) as reply_to,
            (select left(r.body,160) from messages r where r.channel_id=m.channel_id and r.external_id=m.reply_to_external_id) as reply_to_body,m.client_key,m.version
            """;
    private static final String TOPIC = "messages";
    private final SqlStore store;
    private final Realtime realtime;

    MessageViews(SqlStore store, Realtime realtime) {
        this.store = store;
        this.realtime = realtime;
    }

    Map<String, Object> conversation(Scope.Context context, UUID id) {
        return store.require("select " + CONVERSATION + CONVERSATIONS + " where c.tenant=? and c.workspace_id=? and c.id=?",
                context.tenant(), context.workspaceId(), id);
    }

    Map<String, Object> message(Scope.Context context, UUID id) {
        return store.require("select " + MESSAGE + " from messages m where m.tenant=? and m.workspace_id=? and m.id=?",
                context.tenant(), context.workspaceId(), id);
    }

    long unread(Scope.Context context) {
        return store.scalar("select count(*) from conversations where tenant=? and workspace_id=? and unread_count>0", Long.class,
                context.tenant(), context.workspaceId());
    }

    /** Called inside the transaction of the change, after it. */
    void changed(Scope.Context context, UUID conversation, UUID message) {
        if (!realtime.enabled()) return;
        var data = new LinkedHashMap<String, Object>();
        String key = "";
        if (conversation != null) {
            var row = conversation(context, conversation);
            data.put("conversation", row);
            data.put("unreadConversations", unread(context));
            key = conversation + "." + row.get("version");
        }
        if (message != null) {
            var row = message(context, message);
            data.put("message", row);
            key += "/" + message + "." + row.get("version");
        }
        realtime.publish(TOPIC, context.workspaceId(), "message.changed", key, data);
    }

    /** Too many changes for one event each: the screens read the lists again. */
    void reload(Scope.Context context, String reason) {
        realtime.publish(TOPIC, context.workspaceId(), "messages.reload", reason, Map.of());
    }
}
