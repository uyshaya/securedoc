package com.oppshan.securedoc.pki.api;

import java.util.Optional;
import java.util.UUID;

/**
 * Publishes each CA's certificate revocation list: the SecureDoc root's
 * lists revoked intermediates, an intermediate's lists revoked document
 * leaves. Every certificate names its issuer's list as
 * {@code <securedoc.public-base-url>/pki/crl/<issuer id>.crl}.
 */
public interface RevocationLists {

    /**
     * The CA's current revocation list, signed with its key. A list is
     * re-signed as soon as the CA's set of revoked certificates changes,
     * and well before its {@code nextUpdate}.
     *
     * @return empty when the id is not a CA, or the CA's key is no longer
     *         stored (it expired, so every certificate it signed has
     *         expired too)
     * @throws PkiException {@code ROOT_NOT_CONFIGURED} when this server has
     *                      no master key to open the CA's key
     */
    Optional<RevocationList> revocationList(UUID issuerCertificateId);
}
