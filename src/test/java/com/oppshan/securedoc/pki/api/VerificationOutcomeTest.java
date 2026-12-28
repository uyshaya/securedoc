package com.oppshan.securedoc.pki.api;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class VerificationOutcomeTest {

    @Test
    void failed_carriesNoApprover() {
        final var outcome = VerificationOutcome.failed(SignatureStatus.UNTRUSTED);

        assertThat(outcome.status(), is(SignatureStatus.UNTRUSTED));
        assertThat(outcome.approverName(), is(nullValue()));
    }

    @Test
    void shouldRefuseAMissingStatus() {
        assertThrows(NullPointerException.class, () -> new VerificationOutcome(null, "Maria Santos"));
    }
}
