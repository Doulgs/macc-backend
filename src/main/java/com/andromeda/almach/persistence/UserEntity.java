package com.andromeda.almach.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "users")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserEntity {
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "full_name", nullable = false, length = 160)
    private String fullName;

    @Column(name = "display_name", length = 160)
    private String displayName;

    @Column(name = "legal_name", length = 160)
    private String legalName;

    @Column(name = "trade_name", length = 160)
    private String tradeName;

    @Column(name = "person_type", length = 16)
    private String personType;

    @Column(name = "document", length = 50)
    private String document;

    @Column(name = "document_type", length = 30)
    private String documentType;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "document_country", length = 2)
    private String documentCountry;

    @Column(name = "birth_date")
    private LocalDate birthDate;

    @Column(name = "email", nullable = false, length = 254)
    private String email;

    @Column(name = "normalized_email", nullable = false, length = 254)
    private String normalizedEmail;

    @Column(name = "phone_number", length = 32)
    private String phoneNumber;

    @Column(name = "phone_country_code", length = 6)
    private String phoneCountryCode;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "country", length = 2)
    private String country;

    @Column(name = "state", length = 100)
    private String state;

    @Column(name = "city", length = 120)
    private String city;

    @Column(name = "postal_code", length = 24)
    private String postalCode;

    @Column(name = "street", length = 160)
    private String street;

    @Column(name = "street_number", length = 24)
    private String streetNumber;

    @Column(name = "neighborhood", length = 120)
    private String neighborhood;

    @Column(name = "address_complement", length = 160)
    private String addressComplement;

    @Column(name = "avatar_url", length = 500)
    private String avatarUrl;

    @Column(name = "locale", nullable = false, length = 16)
    private String locale;

    @Column(name = "timezone", nullable = false, length = 64)
    private String timezone;

    @Column(name = "theme", nullable = false, length = 8)
    private String theme;

    @Column(name = "password_hash", nullable = false, length = 128)
    @Getter(AccessLevel.NONE)
    private String passwordHash;

    @Column(name = "email_verified_at")
    private Instant emailVerifiedAt;

    @Column(name = "password_changed_at")
    private Instant passwordChangedAt;

    @Column(name = "password_reset_token_hash", length = 64)
    @Getter(AccessLevel.NONE)
    private String passwordResetTokenHash;

    @Column(name = "password_reset_expires_at")
    private Instant passwordResetExpiresAt;

    @Column(name = "email_verification_token_hash", length = 64)
    @Getter(AccessLevel.NONE)
    private String emailVerificationTokenHash;

    @Column(name = "email_verification_expires_at")
    private Instant emailVerificationExpiresAt;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @Column(name = "session_version", nullable = false)
    private Integer sessionVersion;
}
