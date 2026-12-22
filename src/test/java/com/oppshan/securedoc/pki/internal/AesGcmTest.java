package com.oppshan.securedoc.pki.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AesGcmTest {

    private static final byte[] PLAINTEXT = "private key bytes".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ROW = "row-1".getBytes(StandardCharsets.US_ASCII);

    @Test
    void decrypt_returnsWhatWasEncrypted() {
        final var key = AesGcm.generateKey();

        final var encrypted = AesGcm.encrypt(key, PLAINTEXT, ROW);

        assertArrayEquals(PLAINTEXT, AesGcm.decrypt(key, encrypted, ROW));
    }

    @Test
    void encrypt_usesFreshNonceEachTime() {
        final var key = AesGcm.generateKey();

        assertThat(AesGcm.encrypt(key, PLAINTEXT, ROW), is(not(AesGcm.encrypt(key, PLAINTEXT, ROW))));
    }

    @Test
    void encrypt_addsNonceAndTagOnly() {
        assertThat(AesGcm.encrypt(AesGcm.generateKey(), PLAINTEXT, ROW).length, is(12 + PLAINTEXT.length + 16));
    }

    @Test
    void decrypt_failsWithAnotherKey() {
        final var encrypted = AesGcm.encrypt(AesGcm.generateKey(), PLAINTEXT, ROW);

        assertThrows(IllegalStateException.class, () -> AesGcm.decrypt(AesGcm.generateKey(), encrypted, ROW));
    }

    @Test
    void decrypt_failsForAnotherRow() {
        final var key = AesGcm.generateKey();
        final var encrypted = AesGcm.encrypt(key, PLAINTEXT, ROW);

        assertThrows(IllegalStateException.class,
                () -> AesGcm.decrypt(key, encrypted, "row-2".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void decrypt_failsWhenAByteChanged() {
        final var key = AesGcm.generateKey();
        final var encrypted = AesGcm.encrypt(key, PLAINTEXT, ROW);
        encrypted[encrypted.length / 2] ^= 1;

        assertThrows(IllegalStateException.class, () -> AesGcm.decrypt(key, encrypted, ROW));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 27})
    void decrypt_failsWhenShorterThanNonceAndTag(int length) {
        final var key = AesGcm.generateKey();

        assertThrows(IllegalStateException.class, () -> AesGcm.decrypt(key, new byte[length], ROW));
    }

    @Test
    void decrypt_acceptsEmptyPlaintextOfExactlyNonceAndTag() {
        final var key = AesGcm.generateKey();
        final var encrypted = AesGcm.encrypt(key, new byte[0], ROW);

        assertThat(encrypted.length, is(28));
        assertThat(AesGcm.decrypt(key, encrypted, ROW).length, is(0));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 16, 31, 33})
    void key_refusesAnythingButThirtyTwoBytes(int length) {
        assertThrows(IllegalArgumentException.class, () -> AesGcm.key(new byte[length]));
    }

    @Test
    void key_acceptsThirtyTwoBytes() {
        assertThat(AesGcm.key(new byte[32]).getEncoded().length, is(32));
    }
}
