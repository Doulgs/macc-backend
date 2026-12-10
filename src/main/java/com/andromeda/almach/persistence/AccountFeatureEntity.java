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

import java.time.Instant;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "account_features")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AccountFeatureEntity extends BaseEntity {
    @Column(name = "account_id", nullable = false)
    private UUID accountId;

    @Column(name = "feature_id", nullable = false)
    private UUID featureId;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "limits_json", nullable = false)
    private String limitsJson;

    @Column(name = "expires_at")
    private Instant expiresAt;
}
