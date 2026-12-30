package com.oppshan.securedoc.pki.internal;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.URI;
import java.util.UUID;

/**
 * Where each CA publishes its certificate revocation list:
 * {@code <securedoc.public-base-url>/pki/crl/<issuer certificate id>.crl}.
 * Written into every certificate a CA signs, so the URL has to stay
 * reachable for as long as those certificates are checked.
 */
@ApplicationScoped
public class CrlDistributionPoints {

    static final String PATH = "/pki/crl/";
    static final String EXTENSION = ".crl";

    private final String publicBaseUrl;

    /**
     * @throws IllegalArgumentException when the base URL isn't an absolute
     *                                  http or https URL
     */
    @Inject
    public CrlDistributionPoints(@ConfigProperty(name = "securedoc.public-base-url") String publicBaseUrl) {
        this.publicBaseUrl = requireHttpUrl(publicBaseUrl);
    }

    public URI forIssuer(UUID issuerCertificateId) {
        return URI.create(publicBaseUrl + PATH + issuerCertificateId + EXTENSION);
    }

    /**
     * The base URL without trailing slashes.
     *
     * @throws IllegalArgumentException when it isn't an absolute http or
     *                                  https URL
     */
    static String requireHttpUrl(String baseUrl) {
        final var trimmed = baseUrl.strip().replaceAll("/+$", "");
        final URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("securedoc.public-base-url is not a URL: " + baseUrl, exception);
        }

        final var scheme = uri.getScheme();
        if (!uri.isAbsolute() || uri.getHost() == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("securedoc.public-base-url must be an absolute http(s) URL: " + baseUrl);
        }
        return trimmed;
    }
}
