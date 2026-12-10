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
@Table(name = "platform_mfa_state")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PlatformMfaStateEntity extends BaseEntity {
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "last_tick", nullable = false)
    private Long lastTick;

    @Column(name = "attempts", nullable = false)
    private Integer attempts;

    @Column(name = "window_start", nullable = false)
    private Instant windowStart;
}
