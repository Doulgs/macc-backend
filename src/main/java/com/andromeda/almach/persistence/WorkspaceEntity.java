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

@Entity
@Immutable
@Table(name = "workspaces")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WorkspaceEntity extends BaseEntity {
    @Column(name = "legal_name", nullable = false, length = 160)
    private String legalName;

    @Column(name = "trade_name", length = 160)
    private String tradeName;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "person_type", length = 16)
    private String personType;

    @Column(name = "document_type", length = 30)
    private String documentType;

    @Column(name = "document", length = 50)
    private String document;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "document_country", length = 2)
    private String documentCountry;

    @Column(name = "state_registration", length = 32)
    private String stateRegistration;

    @Column(name = "municipal_registration", length = 32)
    private String municipalRegistration;

    @Column(name = "cnae", length = 16)
    private String cnae;

    @Column(name = "email", length = 254)
    private String email;

    @Column(name = "phone_number", length = 32)
    private String phoneNumber;

    @Column(name = "phone_country_code", length = 6)
    private String phoneCountryCode;

    @Column(name = "website", length = 500)
    private String website;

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

    @Column(name = "logo_url", length = 500)
    private String logoUrl;

    @Column(name = "locale", nullable = false, length = 16)
    private String locale;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "timezone", nullable = false, length = 64)
    private String timezone;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "is_primary", nullable = false)
    private Boolean isPrimary;
}
