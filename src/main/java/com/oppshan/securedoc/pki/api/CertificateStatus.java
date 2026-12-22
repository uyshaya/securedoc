package com.oppshan.securedoc.pki.api;

/**
 * State of a certificate at a given moment.
 */
public enum CertificateStatus {
    VALID,
    NOT_YET_VALID,
    EXPIRED,
    REVOKED
}
