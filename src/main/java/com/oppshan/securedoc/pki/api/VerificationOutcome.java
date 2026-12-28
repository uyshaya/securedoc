package com.oppshan.securedoc.pki.api;

import jakarta.annotation.Nullable;

import java.io.Serializable;
import java.util.Objects;

/**
 * Result of {@link SignatureVerifier#verify}.
 *
 * @param status       the first check that failed, or {@code VALID}
 * @param approverName the approving official named in the leaf, once the
 *                     signature is known to be the leaf's: set for
 *                     {@code VALID} and {@code REVOKED}, null otherwise
 */
public record VerificationOutcome(SignatureStatus status,
                                  @Nullable String approverName) implements Serializable {

    public VerificationOutcome {
        Objects.requireNonNull(status, "status");
    }

    public static VerificationOutcome failed(SignatureStatus status) {
        return new VerificationOutcome(status, null);
    }
}
