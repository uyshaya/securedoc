package com.oppshan.securedoc.pki.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OcspAddressTest {

    @Test
    void responder_isUnderThePublicBaseUrl() {
        assertThat(new OcspAddress("https://securedoc.example").responder(),
                is(URI.create("https://securedoc.example/pki/ocsp")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://securedoc.example/", "https://securedoc.example//", " https://securedoc.example "})
    void responder_ignoresTrailingSlashesAndSpaces(String baseUrl) {
        assertThat(new OcspAddress(baseUrl).responder(), is(URI.create("https://securedoc.example/pki/ocsp")));
    }

    @Test
    void responder_keepsThePathAndPortOfTheBaseUrl() {
        assertThat(new OcspAddress("http://localhost:8080/securedoc").responder(),
                is(URI.create("http://localhost:8080/securedoc/pki/ocsp")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "securedoc.example", "ftp://securedoc.example", "not a url"})
    void refusesABaseUrlThatIsNotAbsoluteHttp(String baseUrl) {
        assertThrows(IllegalArgumentException.class, () -> new OcspAddress(baseUrl));
    }
}
