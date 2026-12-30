package com.oppshan.securedoc.dto;

import com.google.common.base.MoreObjects;
import com.oppshan.securedoc.model.Staff;
import jakarta.annotation.Nullable;

import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/**
 * Input of {@code RevocationService.revokeDocument}: the owner revokes one
 * issued document, found again by its reference number.
 */
public class DocumentRevocationCreate implements Serializable {

    @Serial
    private static final long serialVersionUID = 882459365902960918L;

    private UUID organizationId;

    private String referenceNumber;

    // Optional, at most RevocationService.MAX_NOTE_LENGTH characters.
    @Nullable
    private String note;

    private UUID actorId;

    private Staff.Role actorRole;

    @Nullable
    private String ipAddress;

    public DocumentRevocationCreate() {
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public DocumentRevocationCreate setOrganizationId(UUID organizationId) {
        this.organizationId = organizationId;
        return this;
    }

    public String getReferenceNumber() {
        return referenceNumber;
    }

    public DocumentRevocationCreate setReferenceNumber(String referenceNumber) {
        this.referenceNumber = referenceNumber;
        return this;
    }

    @Nullable
    public String getNote() {
        return note;
    }

    public DocumentRevocationCreate setNote(@Nullable String note) {
        this.note = note;
        return this;
    }

    public UUID getActorId() {
        return actorId;
    }

    public DocumentRevocationCreate setActorId(UUID actorId) {
        this.actorId = actorId;
        return this;
    }

    public Staff.Role getActorRole() {
        return actorRole;
    }

    public DocumentRevocationCreate setActorRole(Staff.Role actorRole) {
        this.actorRole = actorRole;
        return this;
    }

    @Nullable
    public String getIpAddress() {
        return ipAddress;
    }

    public DocumentRevocationCreate setIpAddress(@Nullable String ipAddress) {
        this.ipAddress = ipAddress;
        return this;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof final DocumentRevocationCreate that)) {
            return false;
        }

        return Objects.equals(organizationId, that.organizationId)
                && Objects.equals(referenceNumber, that.referenceNumber)
                && Objects.equals(note, that.note)
                && Objects.equals(actorId, that.actorId)
                && Objects.equals(actorRole, that.actorRole)
                && Objects.equals(ipAddress, that.ipAddress);
    }

    @Override
    public int hashCode() {
        return Objects.hash(organizationId, referenceNumber, note, actorId, actorRole, ipAddress);
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("organizationId", organizationId)
                .add("referenceNumber", referenceNumber)
                .add("note", note)
                .add("actorId", actorId)
                .add("actorRole", actorRole)
                .add("ipAddress", ipAddress)
                .toString();
    }
}
