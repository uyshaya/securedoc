package com.oppshan.securedoc.pki.api;

import jakarta.annotation.Nullable;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/**
 * A certificate's revocation.
 *
 * @param revokedAt     when it was revoked
 * @param reason        why
 * @param compromisedAt when its key may have leaked; set for a compromised
 *                      intermediate, whose documents signed earlier stay
 *                      valid
 */
public record Revocation(Instant revokedAt,
                         RevocationReason reason,
                         @Nullable Instant compromisedAt) implements Serializable {

    public Revocation {
        Objects.requireNonNull(revokedAt, "revokedAt");
        Objects.requireNonNull(reason, "reason");
    }
}
