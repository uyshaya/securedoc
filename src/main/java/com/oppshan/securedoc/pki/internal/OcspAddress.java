package com.oppshan.securedoc.pki.internal;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.URI;

/**
 * Where SecureDoc answers OCSP requests:
 * {@code <securedoc.public-base-url>/pki/ocsp}. Written into every leaf as
 * its Authority Information Access, so the URL has to stay reachable for as
 * long as those leaves are checked.
 */
@ApplicationScoped
public class OcspAddress {

    static final String PATH = "/pki/ocsp";

    private final URI responder;

    /**
     * @throws IllegalArgumentException when the base URL isn't an absolute
     *                                  http or https URL
     */
    @Inject
    public OcspAddress(@ConfigProperty(name = "securedoc.public-base-url") String publicBaseUrl) {
        this.responder = URI.create(CrlDistributionPoints.requireHttpUrl(publicBaseUrl) + PATH);
    }

    public URI responder() {
        return responder;
    }
}
