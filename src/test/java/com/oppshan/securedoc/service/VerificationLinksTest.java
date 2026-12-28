package com.oppshan.securedoc.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class VerificationLinksTest {

    private static final String TOKEN = "3f1c9a52-6b7e-4d18-9a0f-2c5e8d7b1a46";

    private final VerificationLinks verificationLinks = new VerificationLinks("https://securedoc.example.ph/");

    @Test
    void tokenFrom_readsTheTokenOfTheLinkTheStampPrints() {
        final var stampLink = new VerificationStamp("https://securedoc.example.ph/", null).verificationUrl(TOKEN);

        assertThat(verificationLinks.tokenFrom(stampLink), is(Optional.of(TOKEN)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://securedoc.example.ph/verify.xhtml?token=" + TOKEN,
            "HTTPS://SecureDoc.Example.PH/verify.xhtml?token=" + TOKEN,
            "  https://securedoc.example.ph/verify.xhtml?lang=en&token=" + TOKEN + "  "
    })
    void tokenFrom_acceptsLinksToThisPortal(String link) {
        assertThat(verificationLinks.tokenFrom(link), is(Optional.of(TOKEN)));
    }

    @Test
    void tokenFrom_decodesAnEscapedToken() {
        assertThat(verificationLinks.tokenFrom("https://securedoc.example.ph/verify.xhtml?token=a%2Bb"),
                is(Optional.of("a+b")));
    }

    @Test
    void tokenFrom_keepsTheBasePathOfTheConfiguredAddress() {
        final var underPath = new VerificationLinks("https://example.ph/securedoc");

        assertThat(underPath.tokenFrom("https://example.ph/securedoc/verify.xhtml?token=" + TOKEN),
                is(Optional.of(TOKEN)));
        assertThat(underPath.tokenFrom("https://example.ph/verify.xhtml?token=" + TOKEN), is(Optional.empty()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://evil.example/verify.xhtml?token=" + TOKEN,
            "https://securedoc.example.ph.evil.example/verify.xhtml?token=" + TOKEN,
            "https://securedoc.example.ph:8443/verify.xhtml?token=" + TOKEN,
            "https://securedoc.example.ph/request/verify.xhtml?token=" + TOKEN,
            "https://securedoc.example.ph/verify.xhtml",
            "https://securedoc.example.ph/verify.xhtml?token=",
            "https://securedoc.example.ph/verify.xhtml?token=%20",
            "https://securedoc.example.ph/verify.xhtml?tokens=" + TOKEN,
            "https://securedoc.example.ph/verify.xhtml?token=%zz",
            "ftp://securedoc.example.ph/verify.xhtml?token=" + TOKEN,
            "securedoc.example.ph/verify.xhtml?token=" + TOKEN,
            "BEGIN:VCARD",
            "not a link at all",
            ""
    })
    void tokenFrom_refusesAnythingElse(String text) {
        assertThat(verificationLinks.tokenFrom(text), is(Optional.empty()));
    }
}
