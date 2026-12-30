package com.oppshan.securedoc.pki.api;

import java.time.Instant;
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

    /**
     * Every intermediate the organization has had, newest first: the one
     * that signs, and retired, expired or revoked ones.
     */
    List<CertificateSummary> intermediates(UUID organizationId);

    /**
     * Renews every intermediate that is valid at {@code now} and expires
     * within {@value #RENEWAL_WINDOW_DAYS} days: a new intermediate signed by
     * the SecureDoc root replaces it, and the old one is retired. Each
     * renewal commits on its own; one that fails is logged and doesn't stop
     * the others. An intermediate the root can't outlive is skipped with a
     * warning.
     *
     * @return the renewals made, none without a master key
     */
    List<CertificateRenewal> renewDueIntermediates(Instant now);

    /**
     * Gives every intermediate valid at {@code now} (active, retired or
     * revoked) a usable OCSP responder: issues one where there is none, and
     * replaces one that expires within 30 days, retiring the old one. Each
     * commits on its own; one that fails is logged and doesn't stop the
     * others.
     *
     * @return the responders issued, none without a master key
     */
    List<OcspResponderRenewal> renewOcspResponders(Instant now);

    /**
     * Deletes the stored private key of every intermediate and OCSP
     * responder that expired before {@code now}, each in its own
     * transaction. The certificates stay, and the root's key is never
     * deleted.
     *
     * @return the keys deleted
     */
    List<KeyDestruction> destroyExpiredKeys(Instant now);

    /**
     * How long before its expiry an intermediate is renewed.
     */
    int RENEWAL_WINDOW_DAYS = 60;
}
