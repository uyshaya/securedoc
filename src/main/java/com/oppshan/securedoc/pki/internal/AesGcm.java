package com.oppshan.securedoc.pki.internal;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * AES-256-GCM with the JDK's provider. The output of {@link #encrypt} is the
 * 12-byte random nonce followed by the ciphertext and its 16-byte tag.
 *
 * <p>Associated data isn't stored in the output but must be the same to
 * decrypt. Callers pass the id of the row the ciphertext belongs to, so
 * ciphertext copied into another row doesn't decrypt.
 */
final class AesGcm {

    /**
     * AES-256 key length in bytes.
     */
    static final int KEY_LENGTH = 32;

    private static final String ALGORITHM = "AES";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int NONCE_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private AesGcm() {
    }

    /**
     * A new random AES-256 key.
     */
    static SecretKey generateKey() {
        final var keyBytes = new byte[KEY_LENGTH];
        RANDOM.nextBytes(keyBytes);
        try {
            return key(keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * An AES-256 key from its raw bytes, which are copied.
     *
     * @throws IllegalArgumentException when there aren't exactly
     *                                  {@value #KEY_LENGTH} bytes
     */
    static SecretKey key(byte[] keyBytes) {
        if (keyBytes.length != KEY_LENGTH) {
            throw new IllegalArgumentException("An AES-256 key is " + KEY_LENGTH + " bytes, not " + keyBytes.length);
        }
        return new SecretKeySpec(keyBytes, ALGORITHM);
    }

    /**
     * Encrypts {@code plaintext} under a fresh random nonce.
     *
     * @return the nonce, then the ciphertext and tag
     */
    static byte[] encrypt(SecretKey key, byte[] plaintext, byte[] associatedData) {
        final var nonce = new byte[NONCE_LENGTH];
        RANDOM.nextBytes(nonce);
        try {
            final var cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
            cipher.updateAAD(associatedData);
            final var ciphertext = cipher.doFinal(plaintext);
            return ByteBuffer.allocate(NONCE_LENGTH + ciphertext.length).put(nonce).put(ciphertext).array();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("AES-GCM encryption failed", exception);
        }
    }

    /**
     * Reverses {@link #encrypt}.
     *
     * @throws IllegalStateException when the key or associated data differ,
     *                               or the bytes were changed or cut short
     */
    static byte[] decrypt(SecretKey key, byte[] encrypted, byte[] associatedData) {
        if (encrypted.length < NONCE_LENGTH + TAG_LENGTH_BITS / Byte.SIZE) {
            throw new IllegalStateException("Too short to be AES-GCM output: " + encrypted.length + " bytes");
        }
        try {
            final var cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, encrypted, 0, NONCE_LENGTH));
            cipher.updateAAD(associatedData);
            return cipher.doFinal(encrypted, NONCE_LENGTH, encrypted.length - NONCE_LENGTH);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("AES-GCM decryption failed: wrong key, wrong row or altered bytes",
                    exception);
        }
    }
}
