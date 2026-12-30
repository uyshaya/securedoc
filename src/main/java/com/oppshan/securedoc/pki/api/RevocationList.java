package com.oppshan.securedoc.pki.api;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/**
 * A CA's signed certificate revocation list, as served at the address its
 * certificates name.
 *
 * @param encoded    the CRL, DER-encoded; copied in and out, so callers
 *                   can't change it
 * @param thisUpdate when it was signed
 * @param nextUpdate when a fresh one is due at the latest
 */
public record RevocationList(byte[] encoded, Instant thisUpdate, Instant nextUpdate) implements Serializable {

    public RevocationList {
        Objects.requireNonNull(encoded, "encoded");
        Objects.requireNonNull(thisUpdate, "thisUpdate");
        Objects.requireNonNull(nextUpdate, "nextUpdate");
        encoded = encoded.clone();
    }

    @Override
    public byte[] encoded() {
        return encoded.clone();
    }
}
