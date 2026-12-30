package com.oppshan.securedoc.dto;

import com.google.common.base.MoreObjects;
import com.oppshan.securedoc.model.AuditLog;
import jakarta.annotation.Nullable;

import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/**
 * Input of {@code AuditLogService.record}: one audit entry, built by the
 * service that performed the action.
 */
public class AuditLogCreate implements Serializable {

    @Serial
    private static final long serialVersionUID = 2716511473007281394L;

    @Nullable
    private UUID organizationId;

    // Null for a SYSTEM action.
    @Nullable
    private UUID actorId;

    @Nullable
    private AuditLog.ActorRole actorRole;

    // One of the AuditLog.ACTION_* names.
    private String action;

    @Nullable
    private String entityType;

    @Nullable
    private UUID entityId;

    // Plain text, at most 500 characters.
    @Nullable
    private String details;

    @Nullable
    private String ipAddress;

    public AuditLogCreate() {
    }

    @Nullable
    public UUID getOrganizationId() {
        return organizationId;
    }

    public AuditLogCreate setOrganizationId(@Nullable UUID organizationId) {
        this.organizationId = organizationId;
        return this;
    }

    @Nullable
    public UUID getActorId() {
        return actorId;
    }

    public AuditLogCreate setActorId(@Nullable UUID actorId) {
        this.actorId = actorId;
        return this;
    }

    @Nullable
    public AuditLog.ActorRole getActorRole() {
        return actorRole;
    }

    public AuditLogCreate setActorRole(@Nullable AuditLog.ActorRole actorRole) {
        this.actorRole = actorRole;
        return this;
    }

    public String getAction() {
        return action;
    }

    public AuditLogCreate setAction(String action) {
        this.action = action;
        return this;
    }

    @Nullable
    public String getEntityType() {
        return entityType;
    }

    public AuditLogCreate setEntityType(@Nullable String entityType) {
        this.entityType = entityType;
        return this;
    }

    @Nullable
    public UUID getEntityId() {
        return entityId;
    }

    public AuditLogCreate setEntityId(@Nullable UUID entityId) {
        this.entityId = entityId;
        return this;
    }

    @Nullable
    public String getDetails() {
        return details;
    }

    public AuditLogCreate setDetails(@Nullable String details) {
        this.details = details;
        return this;
    }

    @Nullable
    public String getIpAddress() {
        return ipAddress;
    }

    public AuditLogCreate setIpAddress(@Nullable String ipAddress) {
        this.ipAddress = ipAddress;
        return this;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof final AuditLogCreate that)) {
            return false;
        }

        return Objects.equals(organizationId, that.organizationId)
                && Objects.equals(actorId, that.actorId)
                && Objects.equals(actorRole, that.actorRole)
                && Objects.equals(action, that.action)
                && Objects.equals(entityType, that.entityType)
                && Objects.equals(entityId, that.entityId)
                && Objects.equals(details, that.details)
                && Objects.equals(ipAddress, that.ipAddress);
    }

    @Override
    public int hashCode() {
        return Objects.hash(organizationId, actorId, actorRole, action, entityType, entityId, details, ipAddress);
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("organizationId", organizationId)
                .add("actorId", actorId)
                .add("actorRole", actorRole)
                .add("action", action)
                .add("entityType", entityType)
                .add("entityId", entityId)
                .add("details", details)
                .add("ipAddress", ipAddress)
                .toString();
    }
}
