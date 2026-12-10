package com.andromeda.almach.persistence;

import com.andromeda.almach.shared.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "workflow_source_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WorkflowSourceEventEntity extends BaseEntity {
    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "kind", nullable = false, length = 32)
    private String kind;

    @Column(name = "source_id", nullable = false)
    private UUID sourceId;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;
}
