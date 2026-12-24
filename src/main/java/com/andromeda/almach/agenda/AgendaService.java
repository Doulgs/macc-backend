package com.andromeda.almach.agenda;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Idempotency;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Personal events and tasks: scoped by company and by the authenticated user, in the queries and in the RLS policy. */
@Service
@Transactional
class AgendaService {
    private static final int MAX_ITEMS = 5_000;
    private static final Set<String> EVENT_STATUSES = Set.of("CONFIRMED", "BUSY", "DECLINED");
    private static final String FIELDS = "id,kind,title,item_date as date,status,all_day,start_time,end_time,location";
    private static final String MEMBER = "tenant=? and workspace_id=? and user_id=?";
    private final Scope scope;
    private final SqlStore store;
    private final Idempotency idempotency;

    AgendaService(Scope scope, SqlStore store, Idempotency idempotency) {
        this.scope = scope;
        this.store = store;
        this.idempotency = idempotency;
    }

    @Transactional(readOnly = true)
    List<Map<String, Object>> list() {
        var context = scope.workspace(null, null);
        return store.rows("select " + FIELDS + " from agenda_items where " + MEMBER + " order by item_date,start_time,id limit " + MAX_ITEMS,
                context.tenant(), context.workspaceId(), context.userId());
    }

    Map<String, Object> create(AgendaController.Item input, String key) {
        validate(input);
        var context = scope.workspace(null, null);
        return idempotency.apply(context, "agenda:create", key, input, () -> {
            long items = store.scalar("select count(*) from agenda_items where " + MEMBER, Long.class,
                    context.tenant(), context.workspaceId(), context.userId());
            if (items >= MAX_ITEMS) throw ApiError.conflict("A agenda chegou ao limite de itens. Exclua os antigos para continuar.");
            boolean event = input.kind().equals("EVENT");
            return store.require("""
                    insert into agenda_items (tenant,tenant_owner,workspace_id,user_id,kind,title,item_date,status,all_day,start_time,end_time,location)
                    values (?,?,?,?,?,?,?,?,?,?,?,?) returning
                    """ + FIELDS, context.tenant(), context.owner(), context.workspaceId(), context.userId(), input.kind(),
                    input.title().strip(), input.date(), input.status(), event && input.allDay(),
                    event ? input.startTime() : null, event ? input.endTime() : null, location(input));
        });
    }

    Map<String, Object> replace(UUID id, AgendaController.Item input) {
        validate(input);
        var context = scope.workspace(null, null);
        boolean event = input.kind().equals("EVENT");
        return store.require("""
                update agenda_items set title=?,item_date=?,status=?,all_day=?,start_time=?,end_time=?,location=?,updated_at=now()
                where tenant=? and workspace_id=? and user_id=? and id=? and kind=? returning
                """ + FIELDS, input.title().strip(), input.date(), input.status(), event && input.allDay(),
                event ? input.startTime() : null, event ? input.endTime() : null, location(input),
                context.tenant(), context.workspaceId(), context.userId(), id, input.kind());
    }

    void delete(UUID id) {
        var context = scope.workspace(null, null);
        int removed = store.update("delete from agenda_items where " + MEMBER + " and id=?",
                context.tenant(), context.workspaceId(), context.userId(), id);
        if (removed == 0) throw ApiError.missing();
    }

    private static String location(AgendaController.Item input) {
        return input.location() == null ? "" : input.location().strip();
    }

    private static void validate(AgendaController.Item input) {
        boolean event = input.kind().equals("EVENT");
        if (event != EVENT_STATUSES.contains(input.status())) throw ApiError.invalid("Situação incompatível com o item.");
        if (!event) return;
        if (input.date() == null) throw ApiError.invalid("Informe a data do evento.");
        if (input.startTime() == null || input.endTime() == null) throw ApiError.invalid("Informe o horário do evento.");
        if (!input.allDay() && input.endTime().compareTo(input.startTime()) <= 0)
            throw ApiError.invalid("O término precisa ser depois do início.");
    }
}
