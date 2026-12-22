package com.oppshan.securedoc.pki.api;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * Display view of one certificate.
 *
 * @param id            the certificate's id
 * @param type          its tier
 * @param subject       subject distinguished name, RFC 2253 form
 * @param serialNumber  serial number, lower-case hex
 * @param notBefore     start of validity
 * @param notAfter      end of validity
 * @param status        state at the moment the summary was made
 */
public record CertificateSummary(UUID id,
                                 CertificateType type,
                                 String subject,
                                 String serialNumber,
                                 Instant notBefore,
                                 Instant notAfter,
                                 CertificateStatus status) implements Serializable {
}
