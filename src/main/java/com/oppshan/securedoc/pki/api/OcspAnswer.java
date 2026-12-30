package com.oppshan.securedoc.pki.api;

import jakarta.annotation.Nullable;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/**
 * An encoded OCSP response, as sent back to the checker.
 *
 * @param encoded    the DER {@code OCSPResponse}; copied in and out, so
 *                   callers can't change it
 * @param successful whether it carries a signed answer; when false it holds
 *                   only an error status ({@code malformedRequest},
 *                   {@code unauthorized}, {@code tryLater} or
 *                   {@code internalError})
 * @param thisUpdate when the answer was signed; null when not successful
 * @param nextUpdate until when the answer holds; null when not successful
 */
public record OcspAnswer(byte[] encoded,
                         boolean successful,
                         @Nullable Instant thisUpdate,
                         @Nullable Instant nextUpdate) implements Serializable {

    public OcspAnswer {
        Objects.requireNonNull(encoded, "encoded");
        encoded = encoded.clone();
    }

    @Override
    public byte[] encoded() {
        return encoded.clone();
    }
}
