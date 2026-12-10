package com.andromeda.almach.persistence;

import com.andromeda.almach.shared.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "financial_movements")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class FinancialMovementEntity extends BaseEntity {
    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "transaction_id", nullable = false)
    private UUID transactionId;

    @Column(name = "financial_account_id", nullable = false)
    private UUID financialAccountId;

    @Column(name = "amount_signed", nullable = false, precision = 19, scale = 4)
    private BigDecimal amountSigned;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "posted_at", nullable = false)
    private Instant postedAt;

    @Column(name = "movement_type", nullable = false, length = 32)
    private String movementType;
}
