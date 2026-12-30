package com.oppshan.securedoc.pki.api;

import jakarta.annotation.Nullable;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/**
 * An OCSP responder certificate issued by the daily job.
 *
 * @param organizationId the organization of the intermediate
 * @param intermediateId the intermediate that issued it, about whose
 *                       certificates it answers
 * @param issued         the new responder certificate
 * @param replacedId     the responder it replaces, now retired; null for
 *                       the intermediate's first
 */
public record OcspResponderRenewal(UUID organizationId,
                                   UUID intermediateId,
                                   CertificateSummary issued,
                                   @Nullable UUID replacedId) implements Serializable {

    public OcspResponderRenewal {
        Objects.requireNonNull(organizationId, "organizationId");
        Objects.requireNonNull(intermediateId, "intermediateId");
        Objects.requireNonNull(issued, "issued");
    }
}
