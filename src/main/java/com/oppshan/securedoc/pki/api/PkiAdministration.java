package com.oppshan.securedoc.pki.api;

import java.util.UUID;

/**
 * Sets up and inspects an organization's signing chain.
 */
public interface PkiAdministration {

    PkiStatus status(UUID organizationId);

    /**
     * Gives the organization its intermediate CA: a new key pair, stored
     * encrypted, and a certificate signed straight away by the SecureDoc
     * root.
     *
     * @throws PkiException {@code ROOT_NOT_CONFIGURED} or {@code ALREADY_SET_UP}
     */
    CertificateSummary setUp(UUID organizationId, String organizationName);
}
