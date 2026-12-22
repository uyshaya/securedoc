package com.oppshan.securedoc.pki.api;

import java.io.Serializable;

/**
 * An organization's signing chain as it stands.
 *
 * @param root         the SecureDoc root, or {@code null} when this server
 *                     can't sign with one (no PKI master key
 *                     configured)
 * @param intermediate the organization's active, unrevoked intermediate, or
 *                     {@code null} before signing is set up
 */
public record PkiStatus(CertificateSummary root, CertificateSummary intermediate) implements Serializable {

    public boolean isRootConfigured() {
        return root != null;
    }

    /**
     * True once signing is set up: an active intermediate exists.
     */
    public boolean isSetUp() {
        return intermediate != null;
    }
}
