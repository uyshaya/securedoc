package com.oppshan.securedoc.pki.api;

import java.io.Serializable;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * What {@link DocumentSigner#sign} needs to sign one document.
 *
 * @param organizationId    the organization whose intermediate signs
 * @param sha256Digest      the SHA-256 digest of what the signature covers,
 *                          32 bytes: for a PDF, the bytes of its signature
 *                          field's byte range
 * @param documentReference the document's reference number, the leaf's
 *                          common name
 * @param approverName      the official who approved it, named in the leaf
 * @param signedAt          the signing time, which starts the leaf's
 *                          validity; whole seconds
 */
public record SignRequest(UUID organizationId,
                          byte[] sha256Digest,
                          String documentReference,
                          String approverName,
                          Instant signedAt) implements Serializable {

    public SignRequest {
        Objects.requireNonNull(organizationId, "organizationId");
        Objects.requireNonNull(sha256Digest, "sha256Digest");
        Objects.requireNonNull(documentReference, "documentReference");
        Objects.requireNonNull(approverName, "approverName");
        Objects.requireNonNull(signedAt, "signedAt");
        sha256Digest = sha256Digest.clone();
    }

    @Override
    public byte[] sha256Digest() {
        return sha256Digest.clone();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof SignRequest that)) {
            return false;
        }
        return organizationId.equals(that.organizationId)
                && Arrays.equals(sha256Digest, that.sha256Digest)
                && documentReference.equals(that.documentReference)
                && approverName.equals(that.approverName)
                && signedAt.equals(that.signedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(organizationId, Arrays.hashCode(sha256Digest), documentReference, approverName, signedAt);
    }

    @Override
    public String toString() {
        return "SignRequest[organizationId=" + organizationId
                + ", documentReference=" + documentReference
                + ", approverName=" + approverName
                + ", signedAt=" + signedAt + "]";
    }
}
