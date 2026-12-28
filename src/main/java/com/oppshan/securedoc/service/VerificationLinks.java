package com.oppshan.securedoc.service;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Recognizes the verification links SecureDoc prints in its QR codes:
 * {@code <public-base-url>/verify.xhtml?token=<token>}, as built by
 * {@link VerificationStamp#verificationUrl(String)}.
 *
 * <p>A link counts only when it points at this server: same host and port
 * as {@code securedoc.public-base-url}, its path, over http or https. A QR
 * code that points anywhere else isn't SecureDoc's, whatever token it
 * carries, and the verifier is told so.
 */
@ApplicationScoped
public class VerificationLinks {

    private static final Set<String> WEB_SCHEMES = Set.of("http", "https");
    private static final String TOKEN_PREFIX = VerificationStamp.TOKEN_PARAMETER + "=";

    private final String host;
    private final int port;
    private final String verifyPath;

    @Inject
    public VerificationLinks(@ConfigProperty(name = "securedoc.public-base-url") String publicBaseUrl) {
        final var baseUri = URI.create(publicBaseUrl.strip().replaceAll("/+$", ""));
        this.host = baseUri.getHost().toLowerCase(Locale.ROOT);
        this.port = baseUri.getPort();
        this.verifyPath = (baseUri.getPath() == null ? "" : baseUri.getPath()) + VerificationStamp.VERIFY_PATH;
    }

    /**
     * @return the token of a SecureDoc verification link, or empty when the
     * text isn't one
     */
    public Optional<String> tokenFrom(String text) {
        return linkTo(text).flatMap(VerificationLinks::tokenOf);
    }

    private Optional<URI> linkTo(String text) {
        try {
            final var link = new URI(text.strip());
            if (pointsHere(link)) {
                return Optional.of(link);
            }
            return Optional.empty();
        } catch (URISyntaxException notALink) {
            return Optional.empty();
        }
    }

    private boolean pointsHere(URI link) {
        return link.getScheme() != null
                && WEB_SCHEMES.contains(link.getScheme().toLowerCase(Locale.ROOT))
                && link.getHost() != null
                && link.getHost().toLowerCase(Locale.ROOT).equals(host)
                && link.getPort() == port
                && verifyPath.equals(link.getPath());
    }

    private static Optional<String> tokenOf(URI link) {
        if (link.getRawQuery() == null) {
            return Optional.empty();
        }
        return Arrays.stream(link.getRawQuery().split("&"))
                .filter(parameter -> parameter.startsWith(TOKEN_PREFIX))
                .flatMap(parameter -> decoded(parameter.substring(TOKEN_PREFIX.length())).stream())
                .filter(token -> !token.isEmpty())
                .findFirst();
    }

    private static Optional<String> decoded(String encodedToken) {
        try {
            return Optional.of(URLDecoder.decode(encodedToken, StandardCharsets.UTF_8).strip());
        } catch (IllegalArgumentException malformedEscape) {
            return Optional.empty();
        }
    }
}
