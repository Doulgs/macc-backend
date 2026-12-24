package com.andromeda.almach.assistant;

import com.andromeda.almach.realtime.Realtime;
import com.andromeda.almach.shared.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.function.Function;

/** Conversations of each person with the assistant. The database lets a person see only their own. */
@Component
class AssistantChats {
    private static final int HISTORY = 20;
    private static final String MESSAGE = "id,conversation_id,role,body,status,steps,pending,model,credits,client_key,created_at,version";
    private static final String CONVERSATION = "c.id,c.title,c.last_message_at,(select m.status from assistant_messages m where m.conversation_id=c.id order by m.id desc limit 1) as status";
    /** An answer that stopped reporting was lost with a restart of the server. */
    private static final String ABANDONED = "status='RUNNING' and updated_at<now()-interval '5 minutes'";
    private final SqlStore store;
    private final Scope scope;
    private final Realtime realtime;
    private final AssistantSettings settings;
    private final Credits credits;
    private final TransactionTemplate transaction;

    AssistantChats(SqlStore store, Scope scope, Realtime realtime, AssistantSettings settings, Credits credits, TransactionTemplate transaction) {
        this.store = store;
        this.scope = scope;
        this.realtime = realtime;
        this.settings = settings;
        this.credits = credits;
        this.transaction = transaction;
    }

    /** From a request: checks the session and the access. */
    <T> T asPerson(Function<Scope.Context, T> work) {
        return transaction.execute(status -> work.apply(scope.workspace(null, AssistantSettings.FEATURE)));
    }

    /** From the background: the same scope, already checked when the request arrived. */
    <T> T inScope(Scope.Context context, Function<Scope.Context, T> work) {
        return transaction.execute(status -> {
            scope.bind(context.tenant(), context.owner(), context.workspaceId());
            scope.authenticateUser(context.userId());
            return work.apply(context);
        });
    }

    Map<String, Object> overview() {
        return asPerson(context -> {
            var choice = settings.choice(context);
            var result = new LinkedHashMap<String, Object>();
            result.put("available", choice != null);
            result.put("model", choice == null ? null : choice.model());
            result.put("canManage", scope.permissions(context).contains("workspaces.manage"));
            result.put("credits", credits.balance(context));
            return result;
        });
    }

    PageResponse<Map<String, Object>> list(int page, int size) {
        return asPerson(context -> {
            if (page < 0 || size < 1 || size > 100) throw ApiError.bad("Paginação inválida.");
            Object[] person = {context.tenant(), context.workspaceId(), context.userId()};
            long total = store.scalar("select count(*) from assistant_conversations where tenant=? and workspace_id=? and user_id=?", Long.class, person);
            return PageResponse.of(store.rows("select " + CONVERSATION + " from assistant_conversations c where c.tenant=? and c.workspace_id=? and c.user_id=?"
                    + " order by c.last_message_at desc,c.id desc limit ? offset ?", person[0], person[1], person[2], size, page * size), page, size, total);
        });
    }

    Map<String, Object> messages(UUID conversation, UUID before) {
        return asPerson(context -> {
            conversation(context, conversation);
            for (var lost : store.rows("select id from assistant_messages where conversation_id=? and " + ABANDONED, conversation))
                update(context, (UUID) lost.get("id"), "status='FAILED',body='A resposta foi interrompida. Pergunte de novo.',state=null");
            var rows = store.rows("select " + MESSAGE + " from assistant_messages where conversation_id=? and (?::uuid is null or id<?) order by id desc limit 51",
                    conversation, before, before);
            boolean more = rows.size() > 50;
            return Map.of("items", (more ? rows.subList(0, 50) : rows).reversed(), "hasMore", more);
        });
    }

    void delete(UUID id) {
        asPerson(context -> {
            conversation(context, id);
            store.update("delete from assistant_conversations where id=?", id);
            return null;
        });
    }

    /** Stores the question and the place of the answer. Repeating the key returns the same two messages. */
    Started start(AssistantController.Question input, String key) {
        return asPerson(context -> {
            if (key != null) {
                store.row("select pg_advisory_xact_lock(hashtextextended(?,0))", "assistant:" + context.userId() + ":" + key);
                var previous = store.row("select " + MESSAGE + " from assistant_messages where user_id=? and workspace_id=? and client_key=?",
                        context.userId(), context.workspaceId(), key);
                if (previous != null) {
                    var answer = store.require("select " + MESSAGE + " from assistant_messages where conversation_id=? and id>? order by id limit 1",
                            previous.get("conversationId"), previous.get("id"));
                    return new Started(context, null, reply(context, previous, answer), null);
                }
            }
            var choice = settings.choice(context);
            if (choice == null) throw ApiError.invalid("A Hour.IA ainda não foi configurada. Conecte um provedor em Configurações, Hour.IA.");
            if ((Integer) credits.balance(context).get("balance") <= 0) throw exhausted();
            String text = input.text().strip();
            UUID conversation = input.conversationId();
            if (conversation == null) {
                conversation = (UUID) store.insert("assistant_conversations", context, "user_id", context.userId(), "title", title(text)).get("id");
            } else {
                store.require("select id from assistant_conversations where id=? and tenant=? and workspace_id=? and user_id=? for update",
                        conversation, context.tenant(), context.workspaceId(), context.userId());
                store.update("update assistant_messages set status='FAILED',state=null,version=version+1 where conversation_id=? and " + ABANDONED, conversation);
                if (store.row("select 1 from assistant_messages where conversation_id=? and status='RUNNING'", conversation) != null)
                    throw ApiError.conflict("Aguarde a resposta anterior terminar.");
                // Asking something else is a way of not approving.
                for (var waiting : store.rows("select id from assistant_messages where conversation_id=? and status='WAITING'", conversation))
                    update(context, (UUID) waiting.get("id"), "status='STOPPED',pending=null,state=null");
            }
            var question = store.insert("assistant_messages", context, "user_id", context.userId(), "conversation_id", conversation,
                    "role", "USER", "body", text, "client_key", key);
            var answer = store.insert("assistant_messages", context, "user_id", context.userId(), "conversation_id", conversation, "role", "ASSISTANT",
                    "status", "RUNNING", "provider", choice.provider().name(), "model", choice.model(), "own_key", choice.ownKey());
            store.update("update assistant_conversations set last_message_at=now() where id=?", conversation);
            var questionView = message(context, (UUID) question.get("id"));
            var answerView = message(context, (UUID) answer.get("id"));
            announce(context, conversation, questionView);
            announce(context, conversation, answerView);
            return new Started(context, (UUID) answer.get("id"), reply(context, questionView, answerView), choice);
        });
    }

    /** What was said before, up to the last 20 interactions. Actions are named, so the model knows what it already did. */
    List<Map<String, Object>> history(UUID conversation, UUID answer) {
        var rows = store.rows("""
                select role,body,steps from assistant_messages where conversation_id=? and id<? and (role='USER' or body<>'')
                order by id desc limit ?
                """, conversation, answer, HISTORY * 2 + 1).reversed();
        int first = 0;
        while (first < rows.size() && !"USER".equals(rows.get(first).get("role"))) first++;
        return rows.subList(first, rows.size());
    }

    Map<String, Object> profile(Scope.Context context) {
        return store.require("""
                select coalesce(u.display_name,u.full_name) as person,coalesce(nullif(w.trade_name,''),w.legal_name) as company,w.timezone,w.currency
                from workspaces w cross join users u where w.id=? and u.id=?
                """, context.workspaceId(), context.userId());
    }

    boolean running(UUID message) {
        return store.row("select 1 from assistant_messages where id=? and status='RUNNING'", message) != null;
    }

    /** Changes the answer and shows it at once. */
    void update(Scope.Context context, UUID id, String change, Object... values) {
        var arguments = new ArrayList<>(Arrays.asList(values));
        arguments.add(id);
        store.update("update assistant_messages set " + change + ",version=version+1,updated_at=now() where id=?", arguments.toArray());
        var view = message(context, id);
        announce(context, (UUID) view.get("conversationId"), view);
    }

    /** Takes the decision once: a second click finds nothing waiting. */
    Map<String, Object> take(Scope.Context context, UUID id) {
        var row = store.require("select * from assistant_messages where id=? and tenant=? and workspace_id=? and user_id=? for update",
                id, context.tenant(), context.workspaceId(), context.userId());
        if (!"WAITING".equals(row.get("status"))) throw ApiError.conflict("Esta ação já foi respondida.");
        update(context, id, "status='RUNNING',pending=null");
        return row;
    }

    Map<String, Object> stop(UUID id) {
        return asPerson(context -> {
            store.require("select id from assistant_messages where id=? and tenant=? and workspace_id=? and user_id=? for update",
                    id, context.tenant(), context.workspaceId(), context.userId());
            if (store.row("select 1 from assistant_messages where id=? and status in ('RUNNING','WAITING')", id) != null)
                update(context, id, "status='STOPPED',pending=null,state=null");
            return message(context, id);
        });
    }

    Map<String, Object> message(Scope.Context context, UUID id) {
        return store.require("select " + MESSAGE + " from assistant_messages where id=? and tenant=? and workspace_id=? and user_id=?",
                id, context.tenant(), context.workspaceId(), context.userId());
    }

    private Map<String, Object> conversation(Scope.Context context, UUID id) {
        return store.require("select " + CONVERSATION + " from assistant_conversations c where c.id=? and c.tenant=? and c.workspace_id=? and c.user_id=?",
                id, context.tenant(), context.workspaceId(), context.userId());
    }

    private Map<String, Object> reply(Scope.Context context, Map<String, Object> question, Map<String, Object> answer) {
        return Map.of("conversation", conversation(context, (UUID) question.get("conversationId")), "messages", List.of(question, answer));
    }

    private void announce(Scope.Context context, UUID conversation, Map<String, Object> message) {
        realtime.publish("assistant", context.workspaceId(), context.userId(), "assistant.changed", message.get("id") + "." + message.get("version"),
                Map.of("conversation", conversation(context, conversation), "message", message));
    }

    private static String title(String text) {
        String line = text.lines().findFirst().orElse(text).strip();
        return line.length() <= 60 ? line : line.substring(0, 60).strip() + "…";
    }

    static ApiError exhausted() {
        return ApiError.invalid("Os créditos da Hour.IA deste mês acabaram. Eles voltam no dia 1º, ou na hora com um plano maior.");
    }

    /**
     * @param message the answer to prepare, or null when the question was already received
     */
    record Started(Scope.Context context, UUID message, Map<String, Object> view, AssistantSettings.Choice choice) {
    }
}
