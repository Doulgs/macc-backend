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

@Entity
@Immutable
@Table(name = "whitelabel_domains")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WhitelabelDomainEntity extends BaseEntity {
    @Column(name = "hostname", nullable = false, length = 253)
    private String hostname;

    @Column(name = "challenge", length = 64)
    private String challenge;

    @Column(name = "verified_at")
    private Instant verifiedAt;
}
