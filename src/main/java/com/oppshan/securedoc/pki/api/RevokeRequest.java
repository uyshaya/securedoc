package com.oppshan.securedoc.pki.api;

import jakarta.annotation.Nullable;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Input of {@link PkiAdministration#revoke}.
 *
 * @param organizationId the organization the certificate must belong to
 * @param certificateId  the leaf or intermediate to revoke
 * @param reason         {@code PRIVILEGE_WITHDRAWN} for a leaf,
 *                       {@code KEY_COMPROMISE} for an intermediate
 * @param compromisedAt  required for {@code KEY_COMPROMISE}, absent
 *                       otherwise: from when the key may have leaked
 * @param revokedAt      the moment of revocation
 */
public record RevokeRequest(UUID organizationId,
                            UUID certificateId,
                            RevocationReason reason,
                            @Nullable Instant compromisedAt,
                            Instant revokedAt) implements Serializable {

    public RevokeRequest {
        Objects.requireNonNull(organizationId, "organizationId");
        Objects.requireNonNull(certificateId, "certificateId");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(revokedAt, "revokedAt");
    }
}
