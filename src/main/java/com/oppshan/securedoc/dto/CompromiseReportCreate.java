package com.oppshan.securedoc.dto;

import com.google.common.base.MoreObjects;
import com.oppshan.securedoc.model.Staff;
import jakarta.annotation.Nullable;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Input of {@code RevocationService.reportCompromise}: the owner reports the
 * organization's signing key compromised from {@code compromisedAt} on.
 */
public class CompromiseReportCreate implements Serializable {

    @Serial
    private static final long serialVersionUID = 6537298188148265884L;

    private UUID organizationId;

    // Required; null is refused as an invalid time.
    @Nullable
    private Instant compromisedAt;

    // Optional, at most RevocationService.MAX_NOTE_LENGTH characters.
    @Nullable
    private String note;

    private UUID actorId;

    private Staff.Role actorRole;

    @Nullable
    private String ipAddress;

    public CompromiseReportCreate() {
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public CompromiseReportCreate setOrganizationId(UUID organizationId) {
        this.organizationId = organizationId;
        return this;
    }

    @Nullable
    public Instant getCompromisedAt() {
        return compromisedAt;
    }

    public CompromiseReportCreate setCompromisedAt(@Nullable Instant compromisedAt) {
        this.compromisedAt = compromisedAt;
        return this;
    }

    @Nullable
    public String getNote() {
        return note;
    }

    public CompromiseReportCreate setNote(@Nullable String note) {
        this.note = note;
        return this;
    }

    public UUID getActorId() {
        return actorId;
    }

    public CompromiseReportCreate setActorId(UUID actorId) {
        this.actorId = actorId;
        return this;
    }

    public Staff.Role getActorRole() {
        return actorRole;
    }

    public CompromiseReportCreate setActorRole(Staff.Role actorRole) {
        this.actorRole = actorRole;
        return this;
    }

    @Nullable
    public String getIpAddress() {
        return ipAddress;
    }

    public CompromiseReportCreate setIpAddress(@Nullable String ipAddress) {
        this.ipAddress = ipAddress;
        return this;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof final CompromiseReportCreate that)) {
            return false;
        }

        return Objects.equals(organizationId, that.organizationId)
                && Objects.equals(compromisedAt, that.compromisedAt)
                && Objects.equals(note, that.note)
                && Objects.equals(actorId, that.actorId)
                && Objects.equals(actorRole, that.actorRole)
                && Objects.equals(ipAddress, that.ipAddress);
    }

    @Override
    public int hashCode() {
        return Objects.hash(organizationId, compromisedAt, note, actorId, actorRole, ipAddress);
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("organizationId", organizationId)
                .add("compromisedAt", compromisedAt)
                .add("note", note)
                .add("actorId", actorId)
                .add("actorRole", actorRole)
                .add("ipAddress", ipAddress)
                .toString();
    }
}
