package com.oppshan.securedoc.pki.api;

import jakarta.annotation.Nullable;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * Display view of one certificate.
 *
 * @param id                the certificate's id
 * @param type              its tier
 * @param subject           subject distinguished name, RFC 2253 form
 * @param serialNumber      serial number, lower-case hex
 * @param notBefore         start of validity
 * @param notAfter          end of validity
 * @param status            state at the moment the summary was made
 * @param documentReference for a leaf, the reference number of the document
 *                          it signed (its subject's CN); null otherwise
 * @param approverName      for a leaf, the approving official it names;
 *                          null otherwise
 * @param revocation        its revocation, or null while it isn't revoked
 */
public record CertificateSummary(UUID id,
                                 CertificateType type,
                                 String subject,
                                 String serialNumber,
                                 Instant notBefore,
                                 Instant notAfter,
                                 CertificateStatus status,
                                 @Nullable String documentReference,
                                 @Nullable String approverName,
                                 @Nullable Revocation revocation) implements Serializable {

    /**
     * A CA certificate's summary: no document, not revoked.
     */
    public CertificateSummary(UUID id,
                              CertificateType type,
                              String subject,
                              String serialNumber,
                              Instant notBefore,
                              Instant notAfter,
                              CertificateStatus status) {
        this(id, type, subject, serialNumber, notBefore, notAfter, status, null, null, null);
    }
}
