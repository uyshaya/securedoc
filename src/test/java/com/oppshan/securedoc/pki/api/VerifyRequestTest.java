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

class VerifyRequestTest {

    private static final UUID ORGANIZATION_ID = UUID.randomUUID();
    private static final UUID LEAF_ID = UUID.randomUUID();
    private static final Instant SIGNED_AT = Instant.parse("2026-12-20T03:15:00Z");

    @Test
    void shouldKeepItsOwnCopiesOfTheDigestAndSignature() {
        final var digest = new byte[]{1, 2, 3};
        final var signature = new byte[]{4, 5, 6};
        final var verifyRequest = new VerifyRequest(ORGANIZATION_ID, LEAF_ID, digest, signature, SIGNED_AT);

        digest[0] = 9;
        signature[0] = 9;
        verifyRequest.signedContentDigest()[1] = 9;
        verifyRequest.cmsSignature()[1] = 9;

        assertArrayEquals(new byte[]{1, 2, 3}, verifyRequest.signedContentDigest());
        assertArrayEquals(new byte[]{4, 5, 6}, verifyRequest.cmsSignature());
    }

    @Test
    void shouldCompareBytesByContent() {
        final var first = new VerifyRequest(ORGANIZATION_ID, LEAF_ID, new byte[]{1}, new byte[]{2}, SIGNED_AT);
        final var second = new VerifyRequest(ORGANIZATION_ID, LEAF_ID, new byte[]{1}, new byte[]{2}, SIGNED_AT);
        final var otherSignature = new VerifyRequest(ORGANIZATION_ID, LEAF_ID, new byte[]{1}, new byte[]{3},
                SIGNED_AT);

        assertThat(first, is(second));
        assertThat(first.hashCode(), is(second.hashCode()));
        assertThat(first, is(not(otherSignature)));
    }

    @Test
    void shouldShowOnlyTheSignaturesLengthInToString() {
        final var verifyRequest = new VerifyRequest(ORGANIZATION_ID, LEAF_ID, new byte[]{1}, new byte[]{2, 3},
                SIGNED_AT);

        assertThat(verifyRequest.toString(), containsString("cmsSignature=2 bytes"));
        assertThat(verifyRequest.toString(), not(containsString("signedContentDigest")));
    }

    @Test
    void shouldRefuseMissingFields() {
        final var bytes = new byte[]{1};

        assertThrows(NullPointerException.class, () -> new VerifyRequest(null, LEAF_ID, bytes, bytes, SIGNED_AT));
        assertThrows(NullPointerException.class,
                () -> new VerifyRequest(ORGANIZATION_ID, null, bytes, bytes, SIGNED_AT));
        assertThrows(NullPointerException.class,
                () -> new VerifyRequest(ORGANIZATION_ID, LEAF_ID, null, bytes, SIGNED_AT));
        assertThrows(NullPointerException.class,
                () -> new VerifyRequest(ORGANIZATION_ID, LEAF_ID, bytes, null, SIGNED_AT));
        assertThrows(NullPointerException.class,
                () -> new VerifyRequest(ORGANIZATION_ID, LEAF_ID, bytes, bytes, null));
    }
}
