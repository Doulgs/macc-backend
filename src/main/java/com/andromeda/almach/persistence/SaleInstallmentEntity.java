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
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "sale_installments")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SaleInstallmentEntity extends BaseEntity {
    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "sale_id", nullable = false)
    private UUID saleId;

    @Column(name = "sequence", nullable = false)
    private Integer sequence;

    @Column(name = "due_date", nullable = false)
    private LocalDate dueDate;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "receivable_id", nullable = false)
    private UUID receivableId;
}
