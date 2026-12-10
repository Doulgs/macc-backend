package com.andromeda.almach.persistence;

import com.andromeda.almach.shared.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AccountEntity extends BaseEntity {
    @Column(name = "name", nullable = false, length = 160)
    private String name;

    @Column(name = "slug", nullable = false, length = 96)
    private String slug;

    @Column(name = "role", nullable = false, length = 10)
    private String role;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "plan_code", nullable = false, length = 32)
    private String planCode;

    @Column(name = "locale", nullable = false, length = 16)
    private String locale;

    @Column(name = "timezone", nullable = false, length = 64)
    private String timezone;

    @Column(name = "onboarding_status", nullable = false, length = 24)
    private String onboardingStatus;
}
