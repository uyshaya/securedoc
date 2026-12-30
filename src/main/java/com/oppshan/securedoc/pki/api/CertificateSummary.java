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
 * @param retiredAt         when a renewal retired it, or null while it is
 *                          active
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
                                 @Nullable Revocation revocation,
                                 @Nullable Instant retiredAt) implements Serializable {

    /**
     * A summary of a certificate that hasn't been retired.
     */
    public CertificateSummary(UUID id,
                              CertificateType type,
                              String subject,
                              String serialNumber,
                              Instant notBefore,
                              Instant notAfter,
                              CertificateStatus status,
                              @Nullable String documentReference,
                              @Nullable String approverName,
                              @Nullable Revocation revocation) {
        this(id, type, subject, serialNumber, notBefore, notAfter, status, documentReference, approverName,
                revocation, null);
    }

    /**
     * A CA certificate's summary: no document, not revoked, not retired.
     */
    public CertificateSummary(UUID id,
                              CertificateType type,
                              String subject,
                              String serialNumber,
                              Instant notBefore,
                              Instant notAfter,
                              CertificateStatus status) {
        this(id, type, subject, serialNumber, notBefore, notAfter, status, null, null, null, null);
    }
}
