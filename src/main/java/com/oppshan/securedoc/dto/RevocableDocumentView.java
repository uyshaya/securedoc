package com.oppshan.securedoc.dto;

import com.google.common.base.MoreObjects;
import jakarta.annotation.Nullable;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * An issued document as the owner's "Revoke a document" search shows it.
 * The query fills the document's own fields through the constructor; the
 * service adds what its leaf says.
 */
public class RevocableDocumentView implements Serializable {

    @Serial
    private static final long serialVersionUID = 8406591640083137536L;

    private String referenceNumber;

    // The template's name, e.g. Barangay Clearance.
    private String documentName;

    private String holderName;

    private Instant issuedAt;

    // The leaf; null for a document issued before signing.
    @Nullable
    private UUID certificateId;

    // From the leaf.
    @Nullable
    private String approverName;

    private boolean revoked;

    @Nullable
    private Instant revokedAt;

    public RevocableDocumentView() {
    }

    /**
     * Projection constructor for {@code DocumentRepository}: the holder's
     * name is joined from its parts, skipping blank ones.
     */
    public RevocableDocumentView(String referenceNumber,
                                 String documentName,
                                 String holderFirstName,
                                 @Nullable String holderMiddleName,
                                 String holderLastName,
                                 Instant issuedAt,
                                 @Nullable UUID certificateId) {
        this.referenceNumber = referenceNumber;
        this.documentName = documentName;
        this.holderName = Stream.of(holderFirstName, holderMiddleName, holderLastName)
                .filter(part -> part != null && !part.isBlank())
                .map(String::trim)
                .collect(Collectors.joining(" "));
        this.issuedAt = issuedAt;
        this.certificateId = certificateId;
    }

    public String getReferenceNumber() {
        return referenceNumber;
    }

    public RevocableDocumentView setReferenceNumber(String referenceNumber) {
        this.referenceNumber = referenceNumber;
        return this;
    }

    public String getDocumentName() {
        return documentName;
    }

    public RevocableDocumentView setDocumentName(String documentName) {
        this.documentName = documentName;
        return this;
    }

    public String getHolderName() {
        return holderName;
    }

    public RevocableDocumentView setHolderName(String holderName) {
        this.holderName = holderName;
        return this;
    }

    public Instant getIssuedAt() {
        return issuedAt;
    }

    public RevocableDocumentView setIssuedAt(Instant issuedAt) {
        this.issuedAt = issuedAt;
        return this;
    }

    @Nullable
    public UUID getCertificateId() {
        return certificateId;
    }

    public RevocableDocumentView setCertificateId(@Nullable UUID certificateId) {
        this.certificateId = certificateId;
        return this;
    }

    @Nullable
    public String getApproverName() {
        return approverName;
    }

    public RevocableDocumentView setApproverName(@Nullable String approverName) {
        this.approverName = approverName;
        return this;
    }

    public boolean isRevoked() {
        return revoked;
    }

    public RevocableDocumentView setRevoked(boolean revoked) {
        this.revoked = revoked;
        return this;
    }

    @Nullable
    public Instant getRevokedAt() {
        return revokedAt;
    }

    public RevocableDocumentView setRevokedAt(@Nullable Instant revokedAt) {
        this.revokedAt = revokedAt;
        return this;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof final RevocableDocumentView that)) {
            return false;
        }

        return Objects.equals(referenceNumber, that.referenceNumber)
                && Objects.equals(documentName, that.documentName)
                && Objects.equals(holderName, that.holderName)
                && Objects.equals(issuedAt, that.issuedAt)
                && Objects.equals(certificateId, that.certificateId)
                && Objects.equals(approverName, that.approverName)
                && revoked == that.revoked
                && Objects.equals(revokedAt, that.revokedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(referenceNumber, documentName, holderName, issuedAt, certificateId, approverName, revoked, revokedAt);
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("referenceNumber", referenceNumber)
                .add("documentName", documentName)
                .add("holderName", holderName)
                .add("issuedAt", issuedAt)
                .add("certificateId", certificateId)
                .add("approverName", approverName)
                .add("revoked", revoked)
                .add("revokedAt", revokedAt)
                .toString();
    }
}
