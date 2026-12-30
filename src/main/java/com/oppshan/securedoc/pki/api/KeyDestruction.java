package com.oppshan.securedoc.pki.api;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The private key of an expired intermediate, deleted. The certificate
 * itself is kept, so the documents it signed still verify.
 *
 * @param organizationId the organization the intermediate belongs to
 * @param certificateId  the intermediate whose key was deleted
 * @param expiredAt      the end of the intermediate's validity
 */
public record KeyDestruction(UUID organizationId,
                             UUID certificateId,
                             Instant expiredAt) implements Serializable {

    public KeyDestruction {
        Objects.requireNonNull(organizationId, "organizationId");
        Objects.requireNonNull(certificateId, "certificateId");
        Objects.requireNonNull(expiredAt, "expiredAt");
    }
}
