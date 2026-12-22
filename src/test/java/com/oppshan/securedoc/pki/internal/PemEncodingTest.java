package com.oppshan.securedoc.pki.internal;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PemEncodingTest {

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();

    @Test
    void shouldRoundTripCertificateThroughPem() {
        final var certificate = certificateAuthority.issueRoot(certificateAuthority.generateKeyPair(),
                SubjectNames.platformRoot(), Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2046-01-01T00:00:00Z"));

        final var pem = PemEncoding.encode(certificate);

        assertThat(pem, startsWith("-----BEGIN CERTIFICATE-----"));
        assertThat(PemEncoding.decodeCertificate(pem), is(certificate));
    }

    @Test
    void shouldRefuseTextThatIsNotACertificate() {
        assertThrows(IllegalStateException.class, () -> PemEncoding.decodeCertificate("not a certificate"));
    }
}
