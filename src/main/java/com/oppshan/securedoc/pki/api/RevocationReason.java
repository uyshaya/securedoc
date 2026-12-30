package com.oppshan.securedoc.pki.api;

/**
 * Why a certificate was revoked; the values of
 * {@code certificate.revocation_reason}, named after RFC 5280's reason codes.
 */
public enum RevocationReason {

    /**
     * The certificate should never have been relied on: for a leaf, its
     * document was issued in error or is forged.
     */
    PRIVILEGE_WITHDRAWN,

    /**
     * The certificate's private key may have leaked, from
     * {@link Revocation#compromisedAt()} on.
     */
    KEY_COMPROMISE,

    /**
     * Replaced by a newer certificate.
     */
    SUPERSEDED,

    /**
     * Its holder stopped operating.
     */
    CESSATION_OF_OPERATION
}
