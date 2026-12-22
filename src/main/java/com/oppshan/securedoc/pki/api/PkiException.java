package com.oppshan.securedoc.pki.api;

import java.io.Serial;

/**
 * Expected failure of a pki operation, identified by {@link Code}. Callers
 * map the code to their own messages. Unexpected failures (a broken key
 * file, a crypto provider error) surface as {@link IllegalStateException}.
 */
public class PkiException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public enum Code {

        /**
         * This server can't sign with the SecureDoc root: its key password
         * isn't configured.
         */
        ROOT_NOT_CONFIGURED,

        /**
         * The organization has no active intermediate yet.
         */
        NOT_SET_UP,

        /**
         * The organization already has an active intermediate.
         */
        ALREADY_SET_UP,

        /**
         * The intermediate exists but can't sign: expired, revoked or its
         * key is unreadable.
         */
        INTERMEDIATE_UNUSABLE,

        /**
         * No certificate with that id in that organization.
         */
        UNKNOWN_CERTIFICATE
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
