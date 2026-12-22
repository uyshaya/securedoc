package com.oppshan.securedoc.service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 fingerprint of issued document bytes, shared by issuance
 * ({@link DocumentService}, which stores it as {@code file_hash}) and
 * verification ({@link VerificationService}, which recomputes it and
 * compares). Keeping one implementation guarantees both sides hash the
 * same way: lowercase hex over the raw {@code document_data} bytes.
 */
final class DocumentHash {

    private DocumentHash() {
    }

    /**
     * The raw 32-byte digest, as the document's signature takes it.
     */
    static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException unavailable) {
            // SHA-256 is required by the JCE spec -- if it's missing the JVM is broken.
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    /**
     * The digest as lowercase hex, as stored in {@code file_hash}.
     */
    static String sha256Hex(byte[] bytes) {
        return HexFormat.of().formatHex(sha256(bytes));
    }
}
