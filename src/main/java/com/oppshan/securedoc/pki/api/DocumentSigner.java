package com.oppshan.securedoc.pki.api;

/**
 * Signs issued documents, one fresh leaf certificate per document.
 */
public interface DocumentSigner {

    /**
     * Issues a leaf for the document under the organization's intermediate
     * and signs the digest with the leaf's key, which is then discarded. The
     * signature is a detached CMS signature in the form PAdES baseline B-B
     * requires: SHA256withECDSA over signed attributes holding the digest
     * and the leaf's hash, with the leaf, intermediate and root certificates
     * included. For a PDF the digest is of the bytes its signature field
     * covers, and the result goes into that field.
     *
     * @throws PkiException             {@code ROOT_NOT_CONFIGURED} when this
     *                                  server has no master key,
     *                                  {@code NOT_SET_UP} when the
     *                                  organization has no active
     *                                  intermediate, or
     *                                  {@code INTERMEDIATE_UNUSABLE} when it
     *                                  isn't valid at the signing time, its
     *                                  key doesn't open or its issuer's
     *                                  certificate is missing
     * @throws IllegalArgumentException when the digest isn't 32 bytes
     */
    SignatureResult sign(SignRequest signRequest);
}
