package com.oppshan.securedoc.pki.api;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/**
 * One automatic renewal: the organization's intermediate that was retired
 * and the one issued to replace it.
 *
 * @param organizationId the organization both belong to
 * @param retired        the old intermediate, now retired
 * @param issued         the new intermediate, now the one that signs
 */
public record CertificateRenewal(UUID organizationId,
                                 CertificateSummary retired,
                                 CertificateSummary issued) implements Serializable {

    public CertificateRenewal {
        Objects.requireNonNull(organizationId, "organizationId");
        Objects.requireNonNull(retired, "retired");
        Objects.requireNonNull(issued, "issued");
    }
}
