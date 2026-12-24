package com.andromeda.almach.messaging;

import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/** Finds the conversation of a contact. Callers hold the lock of the channel, so a contact never gets two conversations. */
@Component
class Threads {
    private final SqlStore store;
    private final MessageViews views;

    Threads(SqlStore store, MessageViews views) {
        this.store = store;
        this.views = views;
    }

    /** Digits with country code. Brazilian numbers without it are completed. */
    static String phone(String value) {
        if (value == null) return null;
        String digits = value.replaceAll("\\D", "");
        if (!value.strip().startsWith("+") && digits.matches("[1-9][0-9]{9,10}")) digits = "55" + digits;
        return digits.matches("[0-9]{8,15}") ? digits : null;
    }

    /** WhatsApp may identify a Brazilian mobile without the ninth digit. */
    static String variant(String phone) {
        if (phone == null) return null;
        if (phone.matches("55[1-9][0-9]9[0-9]{8}")) return phone.substring(0, 4) + phone.substring(5);
        if (phone.matches("55[1-9][0-9][6-9][0-9]{7}")) return phone.substring(0, 4) + "9" + phone.substring(4);
        return phone;
    }

    void lock(UUID channel) {
        store.row("select pg_advisory_xact_lock(hashtextextended(?,0))", "message-channel:" + channel);
    }

    Map<String, Object> resolve(Scope.Context context, UUID channel, Contact contact) {
        var byUser = contact.userId() == null ? null
                : store.row("select * from conversations where channel_id=? and contact_user_id=? for update", channel, contact.userId());
        var byPhone = contact.phone() == null ? null
                : store.row("select * from conversations where channel_id=? and contact_phone in (?,?) order by contact_phone=? desc limit 1 for update",
                channel, contact.phone(), variant(contact.phone()), contact.phone());
        if (byUser != null && byPhone != null && !byUser.get("id").equals(byPhone.get("id"))) {
            byUser = byPhone.get("contactUserId") == null ? merge(context, byUser, byPhone) : byUser;
            byPhone = null;
        }
        var found = byUser != null ? byUser : byPhone;
        if (found == null) {
            var created = store.insert("conversations", context, "channel_id", channel, "contact_phone", contact.phone(),
                    "contact_user_id", contact.userId(), "contact_username", contact.username(),
                    "contact_name", contact.name() == null ? "" : MessageChannels.cut(contact.name(), 160));
            linkCustomer(context, created);
            return store.require("select * from conversations where id=?", created.get("id"));
        }
        boolean phoneIsFree = found.get("contactPhone") == null && contact.phone() != null && byPhone == null
                && store.row("select id from conversations where channel_id=? and contact_phone=?", channel, contact.phone()) == null;
        return store.require("""
                update conversations set contact_user_id=coalesce(?,contact_user_id),contact_phone=coalesce(contact_phone,?),
                    contact_username=coalesce(?,contact_username),contact_name=coalesce(nullif(?,''),contact_name)
                where id=? returning *
                """, contact.userId(), phoneIsFree ? contact.phone() : null, contact.username(),
                contact.name() == null ? "" : MessageChannels.cut(contact.name(), 160), found.get("id"));
    }

    /** The same person was known by the phone in one conversation and by the user id in another. */
    private Map<String, Object> merge(Scope.Context context, Map<String, Object> kept, Map<String, Object> removed) {
        store.update("update messages set conversation_id=?,client_key=null where conversation_id=?", kept.get("id"), removed.get("id"));
        store.update("delete from conversations where id=?", removed.get("id"));
        views.reload(context, "merge." + removed.get("id"));
        return store.require("""
                update conversations set contact_phone=?,customer_id=coalesce(customer_id,?),assigned_user_id=coalesce(assigned_user_id,?),
                    unread_count=unread_count+?,last_inbound_at=greatest(last_inbound_at,?),last_message_at=greatest(last_message_at,?)
                where id=? returning *
                """, removed.get("contactPhone"), removed.get("customerId"), removed.get("assignedUserId"), removed.get("unreadCount"),
                removed.get("lastInboundAt"), removed.get("lastMessageAt"), kept.get("id"));
    }

    /** Links the registered customer when exactly one has this phone. */
    void linkCustomer(Scope.Context context, Map<String, Object> conversation) {
        String phone = (String) conversation.get("contactPhone");
        if (phone == null || conversation.get("customerId") != null) return;
        String local = phone.startsWith("55") ? phone.substring(2) : phone;
        String other = variant(phone).startsWith("55") ? variant(phone).substring(2) : variant(phone);
        var customers = store.rows("""
                select id from customers where tenant=? and workspace_id=? and status='ACTIVE' and not is_default_consumer
                  and exists (select 1 from unnest(array[phone,mobile_phone,whatsapp]) as number
                    where regexp_replace(regexp_replace(number,'\\D','','g'),'^55(?=[0-9]{10,11}$)','') in (?,?))
                limit 2
                """, context.tenant(), context.workspaceId(), local, other);
        if (customers.size() == 1)
            store.update("update conversations set customer_id=? where id=?", customers.getFirst().get("id"), conversation.get("id"));
    }

    record Contact(String userId, String phone, String name, String username) {
    }
}
