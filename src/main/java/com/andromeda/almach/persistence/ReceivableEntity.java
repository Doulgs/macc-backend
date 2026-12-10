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
@Table(name = "receivables")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ReceivableEntity extends BaseEntity {
    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "customer_id")
    private UUID customerId;

    @Column(name = "sale_id")
    private UUID saleId;

    @Column(name = "installment_number")
    private Integer installmentNumber;

    @Column(name = "description", nullable = false, length = 240)
    private String description;

    @Column(name = "original_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal originalAmount;

    @Column(name = "outstanding_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal outstandingAmount;

    @Column(name = "due_date", nullable = false)
    private LocalDate dueDate;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "category_id")
    private UUID categoryId;
}
