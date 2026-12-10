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
@Table(name = "budget_approvals")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BudgetApprovalEntity extends BaseEntity {
    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "budget_id", nullable = false)
    private UUID budgetId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "decision", nullable = false, length = 32)
    private String decision;

    @Column(name = "comment", length = 500)
    private String comment;

    @Column(name = "decided_at", nullable = false)
    private Instant decidedAt;
}
