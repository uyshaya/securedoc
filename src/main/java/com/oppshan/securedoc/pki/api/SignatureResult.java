package com.oppshan.securedoc.pki.api;

import java.io.Serializable;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * A document's signature and the leaf certificate that made it.
 *
 * @param cmsSignature      the detached CMS {@code SignedData}, DER-encoded,
 *                          ready to embed in a PDF signature field
 *                          ({@code ETSI.CAdES.detached}); it carries the
 *                          leaf, intermediate and root certificates
 * @param leafCertificateId the id of the leaf certificate, to store with the
 *                          document
 * @param signedAt          the signing time, the start of the leaf's validity
 */
public record SignatureResult(byte[] cmsSignature,
                              UUID leafCertificateId,
                              Instant signedAt) implements Serializable {

    public SignatureResult {
        Objects.requireNonNull(cmsSignature, "cmsSignature");
        Objects.requireNonNull(leafCertificateId, "leafCertificateId");
        Objects.requireNonNull(signedAt, "signedAt");
        cmsSignature = cmsSignature.clone();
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
        if (!(other instanceof SignatureResult that)) {
            return false;
        }
        return Arrays.equals(cmsSignature, that.cmsSignature)
                && leafCertificateId.equals(that.leafCertificateId)
                && signedAt.equals(that.signedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(Arrays.hashCode(cmsSignature), leafCertificateId, signedAt);
    }

    @Override
    public String toString() {
        return "SignatureResult[cmsSignature=" + cmsSignature.length + " bytes"
                + ", leafCertificateId=" + leafCertificateId
                + ", signedAt=" + signedAt + "]";
    }
}
