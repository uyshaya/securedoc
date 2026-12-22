package com.oppshan.securedoc.pki.api;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SignatureResultTest {

    private static final UUID LEAF_ID = UUID.randomUUID();
    private static final Instant SIGNED_AT = Instant.parse("2026-12-20T03:15:00Z");

    @Test
    void shouldKeepItsOwnCopyOfTheSignature() {
        final var signature = new byte[]{1, 2, 3};
        final var result = new SignatureResult(signature, LEAF_ID, SIGNED_AT);

        signature[0] = 9;
        result.cmsSignature()[1] = 9;

        assertArrayEquals(new byte[]{1, 2, 3}, result.cmsSignature());
    }

    @Test
    void shouldCompareSignaturesByContent() {
        final var first = new SignatureResult(new byte[]{1, 2}, LEAF_ID, SIGNED_AT);
        final var second = new SignatureResult(new byte[]{1, 2}, LEAF_ID, SIGNED_AT);
        final var other = new SignatureResult(new byte[]{1, 3}, LEAF_ID, SIGNED_AT);

        assertThat(first, is(second));
        assertThat(first.hashCode(), is(second.hashCode()));
        assertThat(first, is(not(other)));
    }

    @Test
    void shouldShowOnlyTheSignaturesLengthInToString() {
        final var result = new SignatureResult(new byte[]{1, 2}, LEAF_ID, SIGNED_AT);

        assertThat(result.toString(), containsString("cmsSignature=2 bytes"));
        assertThat(result.toString(), containsString(LEAF_ID.toString()));
    }

    @Test
    void shouldRefuseMissingFields() {
        final var signature = new byte[]{1};

        assertThrows(NullPointerException.class, () -> new SignatureResult(null, LEAF_ID, SIGNED_AT));
        assertThrows(NullPointerException.class, () -> new SignatureResult(signature, null, SIGNED_AT));
        assertThrows(NullPointerException.class, () -> new SignatureResult(signature, LEAF_ID, null));
    }
}
