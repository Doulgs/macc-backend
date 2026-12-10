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
@Table(name = "accounts_users")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AccountUserEntity extends BaseEntity {
    @Column(name = "account_id", nullable = false)
    private UUID accountId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "membership_role", nullable = false, length = 32)
    private String membershipRole;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "is_owner", nullable = false)
    private Boolean isOwner;

    @Column(name = "invited_at")
    private Instant invitedAt;

    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt;
}
