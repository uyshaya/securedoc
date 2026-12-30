package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.RevocationReason;
import jakarta.annotation.Nullable;

import java.math.BigInteger;
import java.time.Instant;

/**
 * One entry of a revocation list.
 *
 * @param serialNumber  the revoked certificate's serial number
 * @param revokedAt     when it was revoked
 * @param reason        why
 * @param compromisedAt when its key is believed to have leaked, written as
 *                      the entry's invalidity date; null when not a
 *                      compromise
 */
record RevokedEntry(BigInteger serialNumber,
                    Instant revokedAt,
                    RevocationReason reason,
                    @Nullable Instant compromisedAt) {

    /**
     * The entry for a revoked certificate row.
     */
    static RevokedEntry of(Certificate certificate, RevocationReason reason) {
        return new RevokedEntry(new BigInteger(certificate.getSerialNumber(), 16), certificate.getRevokedAt(),
                reason, certificate.getCompromisedAt());
    }
}
