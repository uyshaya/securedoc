package com.oppshan.securedoc.pki.api;

/**
 * Outcome of {@link SignatureVerifier#verify}, the first check that fails,
 * in the order the checks run.
 */
public enum SignatureStatus {

    /**
     * Every check passed.
     */
    VALID,

    /**
     * The signature doesn't cover the given bytes, doesn't name the leaf,
     * or doesn't verify with the leaf's key.
     */
    INVALID_SIGNATURE,

    /**
     * The leaf isn't on record as this organization's, or its chain doesn't
     * reach the SecureDoc root, or a certificate wasn't valid at the
     * signing time.
     */
    UNTRUSTED,

    /**
     * The leaf is revoked, or the intermediate or root was revoked or
     * compromised at or before the signing time.
     */
    REVOKED
}
