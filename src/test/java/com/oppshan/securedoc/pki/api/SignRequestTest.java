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

class SignRequestTest {

    private static final UUID ORGANIZATION_ID = UUID.randomUUID();
    private static final Instant SIGNED_AT = Instant.parse("2026-12-20T03:15:00Z");

    @Test
    void shouldKeepItsOwnCopyOfTheDigest() {
        final var digest = new byte[]{1, 2, 3};
        final var signRequest = new SignRequest(ORGANIZATION_ID, digest, "REQ-1", "Maria Santos", SIGNED_AT);

        digest[0] = 9;
        signRequest.sha256Digest()[1] = 9;

        assertArrayEquals(new byte[]{1, 2, 3}, signRequest.sha256Digest());
    }

    @Test
    void shouldCompareDigestsByContent() {
        final var first = new SignRequest(ORGANIZATION_ID, new byte[]{1, 2}, "REQ-1", "Maria Santos", SIGNED_AT);
        final var second = new SignRequest(ORGANIZATION_ID, new byte[]{1, 2}, "REQ-1", "Maria Santos", SIGNED_AT);
        final var other = new SignRequest(ORGANIZATION_ID, new byte[]{1, 3}, "REQ-1", "Maria Santos", SIGNED_AT);

        assertThat(first, is(second));
        assertThat(first.hashCode(), is(second.hashCode()));
        assertThat(first, is(not(other)));
    }

    @Test
    void shouldLeaveTheDigestOutOfToString() {
        final var signRequest = new SignRequest(ORGANIZATION_ID, new byte[]{1, 2}, "REQ-1", "Maria Santos", SIGNED_AT);

        assertThat(signRequest.toString(), containsString("REQ-1"));
        assertThat(signRequest.toString(), not(containsString("sha256Digest")));
    }

    @Test
    void shouldRefuseMissingFields() {
        final var digest = new byte[32];

        assertThrows(NullPointerException.class, () -> new SignRequest(null, digest, "REQ-1", "Maria", SIGNED_AT));
        assertThrows(NullPointerException.class, () -> new SignRequest(ORGANIZATION_ID, null, "REQ-1", "Maria",
                SIGNED_AT));
        assertThrows(NullPointerException.class, () -> new SignRequest(ORGANIZATION_ID, digest, null, "Maria",
                SIGNED_AT));
        assertThrows(NullPointerException.class, () -> new SignRequest(ORGANIZATION_ID, digest, "REQ-1", null,
                SIGNED_AT));
        assertThrows(NullPointerException.class, () -> new SignRequest(ORGANIZATION_ID, digest, "REQ-1", "Maria",
                null));
    }
}
