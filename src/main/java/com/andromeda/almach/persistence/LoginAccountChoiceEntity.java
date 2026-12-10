package com.andromeda.almach.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "login_account_choices")
@IdClass(LoginAccountChoiceEntity.Key.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LoginAccountChoiceEntity {
    @Id
    @Column(name = "tenant_owner", nullable = false, updatable = false)
    private UUID tenantOwner;

    @Id
    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "credential_version", nullable = false)
    private Integer credentialVersion;

    @Column(name = "token_hash", nullable = false, length = 64)
    @Getter(AccessLevel.NONE)
    private String tokenHash;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "account_ids", nullable = false)
    private String accountIds;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    public record Key(UUID tenantOwner, UUID userId) implements Serializable {}
}
