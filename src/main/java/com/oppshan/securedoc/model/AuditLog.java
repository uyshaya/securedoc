package com.oppshan.securedoc.model;

import com.google.common.base.MoreObjects;
import com.oppshan.securedoc.dto.AuditLogCreate;
import jakarta.annotation.Nullable;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.annotations.UuidGenerator.Style;
import org.hibernate.type.SqlTypes;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One entry of the audit trail: who did what to which row, and when.
 * Append-only: rows are inserted and never changed, so there is no
 * {@code updated_at} and this isn't an {@code AuditableEntity}; the service
 * sets {@code createdAt}. Actor, organization and entity are plain ids, so
 * an entry outlives what it describes.
 */
@Entity
@Table(name = "audit_log",
        indexes = {
                @Index(
                        name = "idx_audit_log_organization_created",
                        columnList = "organization_id, created_at"
                )
        }
)
public class AuditLog implements Serializable {

    /**
     * An owner revoked a certificate: a document's leaf, or the
     * organization's intermediate after a key compromise.
     */
    public static final String ACTION_CERTIFICATE_REVOKED = "CERTIFICATE_REVOKED";

    /**
     * The renewal job replaced an organization's intermediate before it
     * expired; the entity is the new intermediate.
     */
    public static final String ACTION_CERTIFICATE_RENEWED = "CERTIFICATE_RENEWED";

    /**
     * The renewal job deleted the private key of an expired intermediate or
     * OCSP responder; the entity is that certificate, which is kept.
     */
    public static final String ACTION_CERTIFICATE_KEY_DESTROYED = "CERTIFICATE_KEY_DESTROYED";

    /**
     * The renewal job issued an OCSP responder certificate for an
     * intermediate; the entity is the new responder.
     */
    public static final String ACTION_OCSP_RESPONDER_ISSUED = "OCSP_RESPONDER_ISSUED";

    public static final String ENTITY_TYPE_CERTIFICATE = "certificate";

    @Serial
    private static final long serialVersionUID = 3361947205518823640L;

    @Id
    @Basic(optional = false)
    @Column(name = "id",
            nullable = false,
            updatable = false,
            columnDefinition = "CHAR(36) NOT NULL")
    @JdbcTypeCode(SqlTypes.CHAR)
    @UuidGenerator(style = Style.VERSION_7)
    private UUID id;

    // The staff member who acted; null for a SYSTEM action.
    @Column(name = "actor_id",
            updatable = false,
            columnDefinition = "CHAR(36)")
    @JdbcTypeCode(SqlTypes.CHAR)
    @Nullable
    private UUID actorId;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_role",
            updatable = false,
            columnDefinition = "ENUM('STAFF','ADMIN','SYSTEM','OWNER')")
    @Nullable
    private ActorRole actorRole;

    @Column(name = "organization_id",
            updatable = false,
            columnDefinition = "CHAR(36)")
    @JdbcTypeCode(SqlTypes.CHAR)
    @Nullable
    private UUID organizationId;

    @Basic(optional = false)
    @Column(name = "action",
            nullable = false,
            updatable = false,
            length = 100)
    @NotEmpty
    private String action;

    @Column(name = "entity_type",
            updatable = false,
            length = 50)
    @Nullable
    private String entityType;

    @Column(name = "entity_id",
            updatable = false,
            columnDefinition = "CHAR(36)")
    @JdbcTypeCode(SqlTypes.CHAR)
    @Nullable
    private UUID entityId;

    @Column(name = "ip_address",
            updatable = false,
            length = 45)
    @Nullable
    private String ipAddress;

    @Column(name = "details",
            updatable = false,
            length = 500)
    @Nullable
    private String details;

    @Basic(optional = false)
    @Column(name = "created_at",
            updatable = false)
    @NotNull
    private Instant createdAt;

    public AuditLog() {
    }

    /**
     * A new entry from the service's input, stamped {@code createdAt}.
     */
    public static AuditLog recorded(AuditLogCreate auditLogCreate, Instant createdAt) {
        return new AuditLog()
                .setActorId(auditLogCreate.getActorId())
                .setActorRole(auditLogCreate.getActorRole())
                .setOrganizationId(auditLogCreate.getOrganizationId())
                .setAction(auditLogCreate.getAction())
                .setEntityType(auditLogCreate.getEntityType())
                .setEntityId(auditLogCreate.getEntityId())
                .setIpAddress(auditLogCreate.getIpAddress())
                .setDetails(auditLogCreate.getDetails())
                .setCreatedAt(createdAt);
    }

    public UUID getId() {
        return id;
    }

    public AuditLog setId(UUID id) {
        this.id = id;
        return this;
    }

    @Nullable
    public UUID getActorId() {
        return actorId;
    }

    public AuditLog setActorId(@Nullable UUID actorId) {
        this.actorId = actorId;
        return this;
    }

    @Nullable
    public ActorRole getActorRole() {
        return actorRole;
    }

    public AuditLog setActorRole(@Nullable ActorRole actorRole) {
        this.actorRole = actorRole;
        return this;
    }

    @Nullable
    public UUID getOrganizationId() {
        return organizationId;
    }

    public AuditLog setOrganizationId(@Nullable UUID organizationId) {
        this.organizationId = organizationId;
        return this;
    }

    public String getAction() {
        return action;
    }

    public AuditLog setAction(String action) {
        this.action = action;
        return this;
    }

    @Nullable
    public String getEntityType() {
        return entityType;
    }

    public AuditLog setEntityType(@Nullable String entityType) {
        this.entityType = entityType;
        return this;
    }

    @Nullable
    public UUID getEntityId() {
        return entityId;
    }

    public AuditLog setEntityId(@Nullable UUID entityId) {
        this.entityId = entityId;
        return this;
    }

    @Nullable
    public String getIpAddress() {
        return ipAddress;
    }

    public AuditLog setIpAddress(@Nullable String ipAddress) {
        this.ipAddress = ipAddress;
        return this;
    }

    @Nullable
    public String getDetails() {
        return details;
    }

    public AuditLog setDetails(@Nullable String details) {
        this.details = details;
        return this;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public AuditLog setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
        return this;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof final AuditLog that)) {
            return false;
        }

        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("id", id)
                .add("actorId", actorId)
                .add("actorRole", actorRole)
                .add("organizationId", organizationId)
                .add("action", action)
                .add("entityType", entityType)
                .add("entityId", entityId)
                .add("createdAt", createdAt)
                .toString();
    }

    /**
     * Who acted: a staff member in one of their roles, or the system itself
     * (a scheduled job).
     */
    public enum ActorRole {
        STAFF,
        ADMIN,
        SYSTEM,
        OWNER;

        /**
         * The audit role of a staff member acting in {@code role}.
         */
        public static ActorRole of(Staff.Role role) {
            return switch (role) {
                case STAFF -> STAFF;
                case ADMIN -> ADMIN;
                case OWNER -> OWNER;
            };
        }
    }
}
