package com.andromeda.almach.persistence;

import com.andromeda.almach.shared.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "workflow_runs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WorkflowRunEntity extends BaseEntity {
    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "workflow_version_id", nullable = false)
    private UUID workflowVersionId;

    @Column(name = "trigger_kind", nullable = false, length = 32)
    private String triggerKind;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "source_id", nullable = false)
    private UUID sourceId;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "error_code", length = 60)
    private String errorCode;

    @Column(name = "attempts", nullable = false)
    private Integer attempts;
}
