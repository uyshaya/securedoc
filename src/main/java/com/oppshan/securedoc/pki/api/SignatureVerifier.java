package com.oppshan.securedoc.pki.api;

/**
 * Checks a signed document's signature against the certificates stored at
 * issuance. Needs no master key: verification uses public keys only.
 */
public interface SignatureVerifier {

    /**
     * Runs the checks in order and reports the first that fails:
     * <ol>
     *     <li>the leaf is on record as a leaf of the organization, else
     *     {@code UNTRUSTED}, since there is no key to check against;</li>
     *     <li>the CMS signature has one signer whose message digest is the
     *     given digest, whose signing certificate is the stored leaf, and
     *     whose signature verifies with the leaf's public key, else
     *     {@code INVALID_SIGNATURE};</li>
     *     <li>the leaf's issuer is the organization's intermediate, the
     *     intermediate's issuer is a SecureDoc root, and the chain passes
     *     PKIX path validation at the signing time (so each certificate
     *     was valid then), else {@code UNTRUSTED};</li>
     *     <li>the leaf isn't revoked, and the intermediate and root weren't
     *     compromised (or, without a compromise time, revoked) at or
     *     before the signing time, else {@code REVOKED}.</li>
     * </ol>
     * The chain is built from stored certificates only, never from those
     * the signature carries.
     */
    VerificationOutcome verify(VerifyRequest verifyRequest);
}
