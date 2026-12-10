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
@Table(name = "whitelabels")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WhitelabelEntity extends BaseEntity {
    @Column(name = "name", nullable = false, length = 160)
    private String name;

    @Column(name = "slug", nullable = false, length = 96)
    private String slug;

    @Column(name = "primary_domain", nullable = false, length = 253)
    private String primaryDomain;

    @Column(name = "verified_domain", nullable = false)
    private Boolean verifiedDomain;

    @Column(name = "logo_url", columnDefinition = "text")
    private String logoUrl;

    @Column(name = "primary_color", nullable = false, length = 7)
    private String primaryColor;

    @Column(name = "status", nullable = false, length = 16)
    private String status;
}
