package com.andromeda.almach.automation;

import com.andromeda.almach.shared.Scope;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
@Transactional
class WorkflowService {
    private static final String COLUMNS = """
            id,name,status,published_version,definition_json::text as definition,revision,updated_at
            """;
    private final Scope scope;
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    WorkflowService(Scope scope, JdbcClient jdbc, ObjectMapper json) {
        this.scope = scope;
        this.jdbc = jdbc;
        this.json = json;
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Registro não encontrado.");
    }

    List<View> list() {
        var c = scope.workspace("workflows.read", "WORKFLOWS");
        return scoped("select " + COLUMNS + " from workflows where tenant=:tenant and workspace_id=:workspace order by created_at desc,id limit 100", c)
                .query((r, i) -> new View(r.getObject("id", UUID.class), r.getString("name"), r.getString("status"),
                        r.getObject("published_version", Integer.class), graph(r.getString("definition")), r.getInt("revision"),
                        r.getObject("updated_at", OffsetDateTime.class))).list();
    }

    View get(UUID id) {
        return load(scope.workspace("workflows.read", "WORKFLOWS"), id, false);
    }

    View create(Input input) {
        var c = scope.workspace("workflows.write", "WORKFLOWS");
        input.definition.plan(false);
        var id = scoped("""
                insert into workflows(tenant,tenant_owner,workspace_id,name,definition_json)
                values(:tenant,:owner,:workspace,:name,cast(:definition as jsonb)) returning id
                """, c).param("owner", c.owner()).param("name", input.name.strip()).param("definition", json.writeValueAsString(input.definition))
                .query(UUID.class).single();
        return load(c, id, false);
    }

    View update(UUID id, Input input) {
        var c = scope.workspace("workflows.write", "WORKFLOWS");
        var current = load(c, id, true);
        if (input.revision != null && input.revision != current.revision) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "O fluxo mudou. Recarregue antes de salvar.");
        }
        input.definition.plan(false);
        scoped("""
                update workflows set name=:name,definition_json=cast(:definition as jsonb),revision=revision+1,updated_at=now()
                where tenant=:tenant and workspace_id=:workspace and id=:id
                """, c).param("id", id).param("name", input.name.strip()).param("definition", json.writeValueAsString(input.definition)).update();
        return load(c, id, false);
    }

    View publish(UUID id) {
        var c = scope.workspace("workflows.publish", "WORKFLOWS");
        var current = load(c, id, true);
        current.definition.plan(true);
        int version = current.publishedVersion == null ? 1 : current.publishedVersion + 1;
        scoped("""
                insert into workflow_versions(tenant,tenant_owner,workspace_id,workflow_id,version_number,definition_json)
                values(:tenant,:owner,:workspace,:id,:version,cast(:definition as jsonb))
                """, c).param("owner", c.owner()).param("id", id).param("version", version)
                .param("definition", json.writeValueAsString(current.definition)).update();
        scoped("""
                update workflows set status='PUBLISHED',published_version=:version,revision=revision+1,updated_at=now()
                where tenant=:tenant and workspace_id=:workspace and id=:id
                """, c).param("version", version).param("id", id).update();
        audit(c, id, "PUBLISH", version);
        return load(c, id, false);
    }

    View pause(UUID id) {
        var c = scope.workspace("workflows.publish", "WORKFLOWS");
        var current = load(c, id, true);
        if (!current.status.equals("PUBLISHED"))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "O fluxo não está publicado.");
        scoped("""
                update workflows set status='PAUSED',revision=revision+1,updated_at=now()
                where tenant=:tenant and workspace_id=:workspace and id=:id
                """, c).param("id", id).update();
        audit(c, id, "PAUSE", current.publishedVersion);
        return load(c, id, false);
    }

    List<Run> runs(UUID id) {
        var c = scope.workspace("workflows.read", "WORKFLOWS");
        load(c, id, false);
        return scoped("""
                select r.id,v.version_number,r.status,r.trigger_kind,r.source_id,r.started_at,r.finished_at,r.error_code,r.attempts
                from workflow_runs r join workflow_versions v on v.id=r.workflow_version_id
                where r.tenant=:tenant and r.workspace_id=:workspace and v.workflow_id=:id order by r.started_at desc,r.id desc limit 100
                """, c).param("id", id).query((r, i) -> new Run(r.getObject(1, UUID.class), r.getInt(2), r.getString(3), r.getString(4),
                r.getObject(5, UUID.class), r.getObject(6, OffsetDateTime.class), r.getObject(7, OffsetDateTime.class),
                r.getString(8), r.getInt(9))).list();
    }

    List<Notice> notifications() {
        var c = scope.workspace(null, null);
        return scoped("""
                select id,type,payload_json::text,created_at,read_at from notification_events
                where tenant=:tenant and user_id=:user and payload_json->>'workspaceId'=cast(:workspace as text)
                order by created_at desc,id desc limit 100
                """, c).param("user", c.userId()).query((r, i) -> new Notice(r.getObject(1, UUID.class), r.getString(2), json.readTree(r.getString(3)),
                r.getObject(4, OffsetDateTime.class), r.getObject(5, OffsetDateTime.class))).list();
    }

    void readNotice(UUID id) {
        var c = scope.workspace(null, null);
        int count = scoped("""
                update notification_events set read_at=coalesce(read_at,now()),status='READ',updated_at=now()
                where tenant=:tenant and user_id=:user and payload_json->>'workspaceId'=cast(:workspace as text) and id=:id
                """, c).param("user", c.userId()).param("id", id).update();
        if (count == 0) throw missing();
    }

    private View load(Scope.Context c, UUID id, boolean lock) {
        return scoped("select " + COLUMNS + " from workflows where tenant=:tenant and workspace_id=:workspace and id=:id" + (lock ? " for update" : ""), c)
                .param("id", id).query((r, i) -> new View(r.getObject("id", UUID.class), r.getString("name"), r.getString("status"),
                        r.getObject("published_version", Integer.class), graph(r.getString("definition")), r.getInt("revision"),
                        r.getObject("updated_at", OffsetDateTime.class))).optional().orElseThrow(WorkflowService::missing);
    }

    private void audit(Scope.Context c, UUID id, String action, int version) {
        scoped("""
                insert into audit_logs(tenant,tenant_owner,workspace_id,actor_user_id,action,entity_type,entity_id,after_json)
                values(:tenant,:owner,:workspace,:user,:action,'workflows',:id,jsonb_build_object('version',cast(:version as int)))
                """, c).param("owner", c.owner()).param("user", c.userId()).param("action", action).param("id", id).param("version", version).update();
    }

    private JdbcClient.StatementSpec scoped(String sql, Scope.Context c) {
        return jdbc.sql(sql).param("tenant", c.tenant()).param("workspace", c.workspaceId());
    }

    private WorkflowGraph graph(String definition) {
        return json.readValue(definition, WorkflowGraph.class);
    }

    record Input(@NotBlank @Size(max = 120) String name, @NotNull WorkflowGraph definition, Integer revision) {
    }

    record View(UUID id, String name, String status, Integer publishedVersion,
                WorkflowGraph definition, int revision, OffsetDateTime updatedAt) {
    }

    record Run(UUID id, int version, String status, String triggerKind, UUID sourceId,
               OffsetDateTime startedAt, OffsetDateTime finishedAt, String errorCode, int attempts) {
    }

    record Notice(UUID id, String type, Object payload, OffsetDateTime createdAt, OffsetDateTime readAt) {
    }
}
