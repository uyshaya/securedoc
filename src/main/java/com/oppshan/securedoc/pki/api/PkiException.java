package com.oppshan.securedoc.pki.api;

import java.io.Serial;

/**
 * Expected failure of a pki operation, identified by {@link Code}. Callers
 * map the code to their own messages. Unexpected failures (a crypto
 * provider error) surface as {@link IllegalStateException}.
 */
public class PkiException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public enum Code {

        /**
         * This server can't open CA keys: no PKI master key is configured,
         * so it can neither sign with the SecureDoc root nor with an
         * intermediate.
         */
        ROOT_NOT_CONFIGURED,

        /**
         * The organization has no usable intermediate: none set up yet, or
         * each one expired, not yet valid, retired or revoked. The owner
         * sets signing up again.
         */
        NOT_SET_UP,

        /**
         * The organization already has a usable intermediate.
         */
        ALREADY_SET_UP,

        /**
         * The intermediate is usable but signing with it failed: its key
         * doesn't open or its issuer's certificate is missing. Nothing the
         * owner can fix.
         */
        INTERMEDIATE_UNUSABLE,

        /**
         * No certificate with that id in that organization.
         */
        UNKNOWN_CERTIFICATE,

        /**
         * The certificate is already revoked; a revocation is never changed.
         */
        ALREADY_REVOKED,

        /**
         * The reason, or a compromise time, doesn't fit the certificate's
         * tier.
         */
        REASON_NOT_ALLOWED,

        /**
         * The compromise time is missing, after the revocation, or before
         * the certificate's validity began.
         */
        INVALID_COMPROMISE_TIME
    }

    private final Code code;

    public PkiException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public PkiException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code getCode() {
        return code;
    }
}
