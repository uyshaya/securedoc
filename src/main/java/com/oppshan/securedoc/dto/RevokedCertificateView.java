package com.oppshan.securedoc.dto;

import com.google.common.base.MoreObjects;
import com.oppshan.securedoc.pki.api.RevocationReason;
import jakarta.annotation.Nullable;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One row of the owner's "Revoked certificates" table.
 */
public class RevokedCertificateView implements Serializable {

    @Serial
    private static final long serialVersionUID = 7119995546819417769L;

    private UUID certificateId;

    // Null for the organization's issuing certificate.
    @Nullable
    private String documentReference;

    private RevocationReason reason;

    private Instant revokedAt;

    @Nullable
    private Instant compromisedAt;

    // The staff member named by the audit entry; null when there is none.
    @Nullable
    private String revokedBy;

    public RevokedCertificateView() {
    }

    public UUID getCertificateId() {
        return certificateId;
    }

    public RevokedCertificateView setCertificateId(UUID certificateId) {
        this.certificateId = certificateId;
        return this;
    }

    @Nullable
    public String getDocumentReference() {
        return documentReference;
    }

    public RevokedCertificateView setDocumentReference(@Nullable String documentReference) {
        this.documentReference = documentReference;
        return this;
    }

    public RevocationReason getReason() {
        return reason;
    }

    public RevokedCertificateView setReason(RevocationReason reason) {
        this.reason = reason;
        return this;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public RevokedCertificateView setRevokedAt(Instant revokedAt) {
        this.revokedAt = revokedAt;
        return this;
    }

    @Nullable
    public Instant getCompromisedAt() {
        return compromisedAt;
    }

    public RevokedCertificateView setCompromisedAt(@Nullable Instant compromisedAt) {
        this.compromisedAt = compromisedAt;
        return this;
    }

    @Nullable
    public String getRevokedBy() {
        return revokedBy;
    }

    public RevokedCertificateView setRevokedBy(@Nullable String revokedBy) {
        this.revokedBy = revokedBy;
        return this;
    }

    /**
     * True for the organization's issuing certificate, false for a
     * document's.
     */
    public boolean isIssuingCertificate() {
        return documentReference == null;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof final RevokedCertificateView that)) {
            return false;
        }

        return Objects.equals(certificateId, that.certificateId)
                && Objects.equals(documentReference, that.documentReference)
                && Objects.equals(reason, that.reason)
                && Objects.equals(revokedAt, that.revokedAt)
                && Objects.equals(compromisedAt, that.compromisedAt)
                && Objects.equals(revokedBy, that.revokedBy);
    }

    @Override
    public int hashCode() {
        return Objects.hash(certificateId, documentReference, reason, revokedAt, compromisedAt, revokedBy);
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("certificateId", certificateId)
                .add("documentReference", documentReference)
                .add("reason", reason)
                .add("revokedAt", revokedAt)
                .add("compromisedAt", compromisedAt)
                .add("revokedBy", revokedBy)
                .toString();
    }
}
