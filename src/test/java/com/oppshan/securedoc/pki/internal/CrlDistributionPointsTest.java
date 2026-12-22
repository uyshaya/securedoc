package com.oppshan.securedoc.pki.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CrlDistributionPointsTest {

    private static final UUID ISSUER_ID = UUID.fromString("0190f3a2-7c4e-7b1a-9d2e-3f4a5b6c7d8e");

    @Test
    void shouldPlaceIssuersListUnderPublicBaseUrl() {
        final var distributionPoints = new CrlDistributionPoints("https://securedoc.example");

        assertThat(distributionPoints.forIssuer(ISSUER_ID),
                is(URI.create("https://securedoc.example/pki/crl/" + ISSUER_ID + ".crl")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://securedoc.example/", "https://securedoc.example//", " https://securedoc.example "})
    void shouldIgnoreTrailingSlashesAndSpaces(String baseUrl) {
        assertThat(new CrlDistributionPoints(baseUrl).forIssuer(ISSUER_ID),
                is(URI.create("https://securedoc.example/pki/crl/" + ISSUER_ID + ".crl")));
    }

    @Test
    void shouldKeepPathAndPortOfBaseUrl() {
        assertThat(new CrlDistributionPoints("http://localhost:8080/securedoc").forIssuer(ISSUER_ID),
                is(URI.create("http://localhost:8080/securedoc/pki/crl/" + ISSUER_ID + ".crl")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "securedoc.example", "/pki", "ftp://securedoc.example", "https://", "not a url"})
    void shouldRefuseBaseUrlThatIsNotAbsoluteHttp(String baseUrl) {
        assertThrows(IllegalArgumentException.class, () -> new CrlDistributionPoints(baseUrl));
    }
}
