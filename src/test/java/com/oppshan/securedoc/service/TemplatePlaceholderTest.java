package com.oppshan.securedoc.service;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class TemplatePlaceholderTest {

    @Test
    void marker_wrapsTheTokenInDoubleBraces() {
        assertThat(TemplatePlaceholder.VERIFICATION_QR.marker(), is("{{verificationQr}}"));
    }

    @Test
    void isKnownToken_acceptsTheVerificationQrPosition() {
        assertThat(TemplatePlaceholder.isKnownToken("verificationQr"), is(true));
    }

    @Test
    void isKnownToken_refusesAnUnknownToken() {
        assertThat(TemplatePlaceholder.isKnownToken("verificationCode"), is(false));
    }

    @Test
    void tokenVocabulary_listsEveryMarkerIncludingVerificationQr() {
        assertThat(TemplatePlaceholder.tokenVocabulary(),
                is("{{residentName}}, {{residentAddress}}, {{requestReason}}, {{dateIssued}}, "
                        + "{{referenceNumber}}, {{documentName}}, {{organizationName}}, {{verificationQr}}"));
    }
}
