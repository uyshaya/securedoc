package com.oppshan.securedoc.pki.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Sets up, inspects and revokes an organization's signing chain.
 */
public interface PkiAdministration {

    /**
     * The SecureDoc root and the organization's usable intermediate: active,
     * unrevoked and valid now. An intermediate that has expired or been
     * revoked doesn't count, so the organization can set signing up again.
     */
    PkiStatus status(UUID organizationId);

    /**
     * Gives the organization its intermediate CA: a new key pair, stored
     * encrypted, and a certificate signed straight away by the SecureDoc
     * root.
     *
     * @throws PkiException {@code ROOT_NOT_CONFIGURED} or {@code ALREADY_SET_UP}
     *                      (a usable intermediate exists)
     */
    CertificateSummary setUp(UUID organizationId, String organizationName);

    /**
     * One of the organization's own certificates, a leaf or an
     * intermediate. The root, another organization's certificate and an
     * unknown id are all empty.
     */
    Optional<CertificateSummary> certificate(UUID organizationId, UUID certificateId);

    /**
     * Revokes one of the organization's certificates. A revocation is final:
     * it is never undone or deleted.
     *
     * @return the certificate, now revoked
     * @throws PkiException {@code UNKNOWN_CERTIFICATE} (the root, another
     *                      organization's, or no such certificate),
     *                      {@code ALREADY_REVOKED},
     *                      {@code REASON_NOT_ALLOWED} (a leaf takes
     *                      {@code PRIVILEGE_WITHDRAWN} without a compromise
     *                      time, an intermediate {@code KEY_COMPROMISE}), or
     *                      {@code INVALID_COMPROMISE_TIME} (missing, after the
     *                      revocation, or before the certificate's validity)
     */
    CertificateSummary revoke(RevokeRequest revokeRequest);

    /**
     * The organization's revoked certificates, most recently revoked first.
     */
    List<CertificateSummary> revokedCertificates(UUID organizationId);
}
