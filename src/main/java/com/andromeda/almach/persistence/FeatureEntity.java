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
@Table(name = "features")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class FeatureEntity extends BaseEntity {
    @Column(name = "feature_key", nullable = false, length = 64)
    private String featureKey;

    @Column(name = "description", nullable = false, columnDefinition = "text")
    private String description;

    @Column(name = "category", nullable = false, length = 48)
    private String category;

    @Column(name = "default_enabled", nullable = false)
    private Boolean defaultEnabled;

    @Column(name = "status", nullable = false, length = 32)
    private String status;
}
