package com.oppshan.securedoc.pki.api;

import java.io.Serializable;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * What {@link SignatureVerifier#verify} needs to check one document's
 * signature.
 *
 * @param organizationId      the organization the document belongs to
 * @param leafCertificateId   the leaf stored with the document
 * @param signedContentDigest the SHA-256 digest of the bytes the signature
 *                            covers: for a PDF, its signature field's byte
 *                            range
 * @param cmsSignature        the detached CMS signature, DER-encoded; zero
 *                            padding after it, as in a PDF signature field,
 *                            is allowed
 * @param signedAt            when the document was signed
 */
public record VerifyRequest(UUID organizationId,
                            UUID leafCertificateId,
                            byte[] signedContentDigest,
                            byte[] cmsSignature,
                            Instant signedAt) implements Serializable {

    public VerifyRequest {
        Objects.requireNonNull(organizationId, "organizationId");
        Objects.requireNonNull(leafCertificateId, "leafCertificateId");
        Objects.requireNonNull(signedContentDigest, "signedContentDigest");
        Objects.requireNonNull(cmsSignature, "cmsSignature");
        Objects.requireNonNull(signedAt, "signedAt");
        signedContentDigest = signedContentDigest.clone();
        cmsSignature = cmsSignature.clone();
    }

    @Override
    public byte[] signedContentDigest() {
        return signedContentDigest.clone();
    }

    @Override
    public byte[] cmsSignature() {
        return cmsSignature.clone();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof VerifyRequest that)) {
            return false;
        }
        return organizationId.equals(that.organizationId)
                && leafCertificateId.equals(that.leafCertificateId)
                && Arrays.equals(signedContentDigest, that.signedContentDigest)
                && Arrays.equals(cmsSignature, that.cmsSignature)
                && signedAt.equals(that.signedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(organizationId, leafCertificateId, Arrays.hashCode(signedContentDigest),
                Arrays.hashCode(cmsSignature), signedAt);
    }

    @Override
    public String toString() {
        return "VerifyRequest[organizationId=" + organizationId
                + ", leafCertificateId=" + leafCertificateId
                + ", cmsSignature=" + cmsSignature.length + " bytes"
                + ", signedAt=" + signedAt + "]";
    }
}
