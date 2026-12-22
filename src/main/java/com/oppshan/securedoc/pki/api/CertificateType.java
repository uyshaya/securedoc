package com.oppshan.securedoc.pki.api;

/**
 * Tier of a certificate in an organization's chain.
 */
public enum CertificateType {

    /**
     * Self-signed trust anchor. Its private key exists only in the owner's
     * backup.
     */
    ROOT,

    /**
     * Signed by the root; its private key, kept on the server, signs leaves.
     */
    INTERMEDIATE,

    /**
     * Signed by the intermediate; one per signed document.
     */
    LEAF
}
