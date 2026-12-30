package com.oppshan.securedoc.pki.api;

/**
 * Answers OCSP requests (RFC 6960, in the lightweight profile of RFC 5019)
 * about the certificates an organization's intermediate issued, at the
 * address every leaf names: {@code <securedoc.public-base-url>/pki/ocsp}.
 */
public interface OcspResponder {

    /**
     * The response to one DER-encoded {@code OCSPRequest}. A request names
     * exactly one certificate. The answer is {@code good}, {@code revoked}
     * (with time and reason) or {@code unknown} (that intermediate issued
     * no such certificate), signed by the intermediate's OCSP responder.
     * Nonces are ignored, so answers can be reused until they are due or
     * the certificate is revoked.
     *
     * <p>Never throws for a bad request: the response then carries
     * {@code malformedRequest}, {@code unauthorized} (an issuer SecureDoc
     * doesn't answer for), {@code tryLater} (no usable responder or master
     * key) or {@code internalError}.
     */
    OcspAnswer respond(byte[] encodedRequest);
}
