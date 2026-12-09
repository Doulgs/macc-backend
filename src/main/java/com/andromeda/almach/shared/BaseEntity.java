package com.andromeda.almach.shared;

import jakarta.persistence.*;
import lombok.Getter;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Getter
@MappedSuperclass
public abstract class BaseEntity {
    @Id
    @Column(nullable = false, updatable = false)
    protected UUID id;

    @Column(nullable = false, updatable = false)
    protected UUID tenant;

    @Column(name = "tenant_owner", nullable = false, updatable = false)
    protected UUID tenantOwner;

    @Column(name = "created_at", nullable = false, updatable = false)
    protected Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    protected Instant updatedAt;

    protected BaseEntity() {
    }

    protected BaseEntity(UUID id, UUID tenant, UUID tenantOwner) {
        this.id = Objects.requireNonNull(id);
        this.tenant = Objects.requireNonNull(tenant);
        this.tenantOwner = Objects.requireNonNull(tenantOwner);
    }

    @PrePersist
    protected void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }
}
