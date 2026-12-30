package com.oppshan.securedoc.pki.api;

/**
 * Kind of certificate in the chain.
 */
public enum CertificateType {

    /**
     * The SecureDoc root: the self-signed trust anchor of the whole
     * platform, signing intermediates and its revocation list.
     */
    ROOT,

    /**
     * Signed by the root; its private key, kept on the server, signs leaves.
     */
    INTERMEDIATE,

    /**
     * Signed by the intermediate; one per signed document.
     */
    LEAF,

    /**
     * Signed by the intermediate; its key signs OCSP answers about the
     * intermediate's certificates. Short-lived, never revoked: it carries
     * {@code id-pkix-ocsp-nocheck}.
     */
    OCSP_RESPONDER
}
