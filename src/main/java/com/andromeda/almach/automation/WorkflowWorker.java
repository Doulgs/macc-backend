package com.andromeda.almach.automation;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "almach.workflows.worker-enabled", matchIfMissing = true)
class WorkflowScheduling {
}

@Component
class WorkflowWorker {
    private static final Logger LOG = LoggerFactory.getLogger(WorkflowWorker.class);
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private UUID cursor;

    WorkflowWorker(JdbcClient jdbc, TransactionTemplate transaction, ObjectMapper json, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.json = json;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${almach.workflows.poll-ms:15000}")
    void tick() {
        var targets = jdbc.sql("select * from almach_workflow_targets(:after)")
                .param("after", cursor, Types.OTHER).query((r, i) -> new Target(r.getObject(1, UUID.class),
                        r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getObject(4, UUID.class), r.getString(5))).list();
        for (var target : targets) {
            try {
                var outcomes = transaction.execute(status -> process(target));
                if (outcomes != null) outcomes.forEach((state, count) ->
                        metrics.counter("almach.workflow.attempts", "status", state).increment(count));
            } catch (RuntimeException ex) {
                metrics.counter("almach.workflow.attempts", "status", "DEFERRED").increment();
                LOG.warn("Workflow execution deferred for {} ({})", target.id, ex.getClass().getSimpleName());
            }
        }
        cursor = targets.size() == 32 ? targets.getLast().id : null;
    }

    private Map<String, Integer> process(Target target) {
        jdbc.sql("""
                        select set_config('app.tenant_id',:tenant,true),
                               set_config('app.tenant_owner_id',:owner,true),
                               set_config('app.workspace_id',:workspace,true)
                        """).param("tenant", target.tenant.toString()).param("owner", target.owner.toString())
                .param("workspace", target.workspace.toString()).query().singleRow();
        var version = sql("""
                select v.id,w.name,v.definition_json::text,v.published_at
                from workflows w join workflow_versions v on v.workflow_id=w.id and v.version_number=w.published_version
                where w.id=:workflow and w.tenant=:tenant and w.workspace_id=:workspace and w.status='PUBLISHED'
                for update of w skip locked
                """, target).param("workflow", target.id).query((r, i) -> new Version(r.getObject(1, UUID.class), r.getString(2),
                json.readValue(r.getString(3), WorkflowGraph.class).plan(true), r.getObject(4, OffsetDateTime.class))).optional();
        if (version.isEmpty()) return Map.of();
        var v = version.get();
        var trigger = v.graph.trigger();
        String candidates;
        var today = LocalDate.now(ZoneId.of(target.timezone));
        if (trigger.kind().equals("PAYABLE_DUE")) {
            candidates = """
                    select p.id,p.id as source_id,p.outstanding_amount as amount,true as is_open
                    from payables p where p.tenant=:tenant and p.workspace_id=:workspace and p.status in ('OPEN','PARTIAL')
                        and p.due_date between :today and :until
                    """;
        } else {
            candidates = """
                    select e.id,e.source_id,e.amount,
                       coalesce(case when e.kind='BUDGET_SUBMITTED' then b.status='SUBMITTED' else t.status='CONFIRMED' end,false) as is_open
                    from workflow_source_events e
                    left join budgets b on e.kind='BUDGET_SUBMITTED' and b.id=e.source_id and b.tenant=e.tenant and b.workspace_id=e.workspace_id
                    left join financial_transactions t on e.kind='EXPENSE_CONFIRMED' and t.id=e.source_id and t.tenant=e.tenant and t.workspace_id=e.workspace_id
                    where e.tenant=:tenant and e.workspace_id=:workspace and e.kind=:kind and e.created_at>=:published
                    """;
        }
        var events = sql("with candidate as (" + candidates + """
                )
                select c.id,c.source_id,c.amount,c.is_open
                from candidate c left join workflow_runs r on r.workflow_version_id=:version and r.event_id=c.id
                where r.id is null or r.status='PENDING' and r.updated_at<=now()-interval '1 minute'
                order by c.id limit 32
                """, target).param("version", v.id);
        if (trigger.kind().equals("PAYABLE_DUE"))
            events.param("today", today).param("until", today.plusDays(trigger.days()));
        else events.param("kind", trigger.kind()).param("published", v.publishedAt);
        Map<String, Integer> outcomes = new HashMap<>();
        for (var event : events.query((r, i) -> new Event(r.getObject(1, UUID.class), r.getObject(2, UUID.class),
                r.getBigDecimal(3), r.getBoolean(4))).list()) {
            outcomes.merge(run(target, v, trigger.kind(), event), 1, Integer::sum);
        }
        return outcomes;
    }

    private String run(Target target, Version version, String kind, Event event) {
        var actions = version.graph.actions(event.amount, event.open);
        int sent = 0;
        for (String action : actions) {
            sent += sql("""
                    insert into notification_events(tenant,tenant_owner,user_id,type,payload_json)
                    select :tenant,:owner,uc.user_id,:action,jsonb_build_object(
                       'workspaceId',upper(replace(cast(:workspace as text),'-','')),'sourceId',upper(replace(cast(:source as text),'-','')),
                       'workflowId',upper(replace(cast(:workflow as text),'-','')),'workflow',cast(:name as text),'trigger',cast(:kind as text))
                    from workspace_members uc
                    join users u on u.id=uc.user_id and u.status='ACTIVE'
                    join accounts_users au on au.user_id=uc.user_id and au.tenant=uc.tenant and au.status='ACTIVE'
                    where uc.tenant=:tenant and uc.workspace_id=:workspace and uc.status='ACTIVE'
                      and (uc.workspace_role in ('OWNER','ADMIN') or uc.workspace_role='FINANCE' and :action='NOTIFY_FINANCE')
                    """, target).param("owner", target.owner).param("action", action).param("source", event.source)
                    .param("workflow", target.id).param("name", version.name).param("kind", kind).update();
        }
        String state = actions.isEmpty() ? "SKIPPED" : sent == 0 ? "PENDING" : "COMPLETED";
        return sql("""
                insert into workflow_runs(tenant,tenant_owner,workspace_id,workflow_version_id,trigger_kind,event_id,source_id,
                    status,attempts,error_code,finished_at)
                values(:tenant,:owner,:workspace,:version,:kind,:event,:source,:state,1,
                    case when :state='PENDING' then 'NO_ACTIVE_RECIPIENT' end,
                    case when :state<>'PENDING' then now() end)
                on conflict(workflow_version_id,event_id) do update set
                    status=case when excluded.status='PENDING' and workflow_runs.attempts>=4 then 'FAILED' else excluded.status end,
                    attempts=workflow_runs.attempts+1,error_code=excluded.error_code,
                    finished_at=case when workflow_runs.attempts>=4 then now() else excluded.finished_at end,
                    updated_at=now()
                returning status
                """, target).param("owner", target.owner).param("version", version.id).param("kind", kind)
                .param("event", event.id).param("source", event.source).param("state", state).query(String.class).single();
    }

    private JdbcClient.StatementSpec sql(String statement, Target target) {
        return jdbc.sql(statement).param("tenant", target.tenant).param("workspace", target.workspace);
    }

    record Target(UUID id, UUID tenant, UUID owner, UUID workspace, String timezone) {
    }

    record Version(UUID id, String name, WorkflowGraph.Plan graph, OffsetDateTime publishedAt) {
    }

    record Event(UUID id, UUID source, BigDecimal amount, boolean open) {
    }
}
