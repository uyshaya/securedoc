package com.oppshan.securedoc.web;

import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.RevocationList;
import com.oppshan.securedoc.pki.api.RevocationLists;
import jakarta.inject.Inject;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.io.Serial;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Serves each CA's certificate revocation list at
 * {@code /pki/crl/<issuer certificate id>.crl}, the address every
 * certificate SecureDoc issues names. Public: PDF readers and other
 * checkers fetch it with no account, so it sits outside the admin and
 * request filters.
 *
 * <p>404 for an address that isn't a CA's list, 503 when the list can't be
 * signed right now. Proxies may keep a list for
 * {@value #CACHE_SECONDS} seconds, so a revocation reaches every checker
 * within minutes; PDF readers keep it until its {@code nextUpdate}.
 */
@WebServlet(name = "revocationList", urlPatterns = "/pki/crl/*")
public class RevocationListServlet extends HttpServlet {

    @Serial
    private static final long serialVersionUID = 6028143775190461372L;

    static final String CONTENT_TYPE = "application/pkix-crl";
    static final int CACHE_SECONDS = 300;

    private static final Pattern LIST_PATH = Pattern.compile("/([0-9a-fA-F-]{36})\\.crl");

    private final RevocationLists revocationLists;
    private final Logger logger;

    @Inject
    public RevocationListServlet(RevocationLists revocationLists, Logger logger) {
        this.revocationLists = revocationLists;
        this.logger = logger;
    }

    protected RevocationListServlet() {
        this(null, null);
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        serve(request, response, true);
    }

    @Override
    protected void doHead(HttpServletRequest request, HttpServletResponse response) throws IOException {
        serve(request, response, false);
    }

    private void serve(HttpServletRequest request, HttpServletResponse response, boolean withBody)
            throws IOException {
        final var issuerCertificateId = issuerCertificateIdOf(request.getPathInfo());
        if (issuerCertificateId.isEmpty()) {
            logger.debugf("No revocation list at %s", request.getPathInfo());
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        final Optional<RevocationList> revocationList;
        try {
            revocationList = revocationLists.revocationList(issuerCertificateId.get());
        } catch (PkiException pkiException) {
            logger.warnf("Can't sign the revocation list of %s: %s", issuerCertificateId.get(), pkiException.getCode());
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            return;
        } catch (RuntimeException failure) {
            logger.errorf(failure, "Could not serve the revocation list of %s", issuerCertificateId.get());
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            return;
        }
        if (revocationList.isEmpty()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        write(revocationList.get(), response, withBody);
    }

    private static void write(RevocationList revocationList, HttpServletResponse response, boolean withBody)
            throws IOException {
        final var encoded = revocationList.encoded();
        response.setContentType(CONTENT_TYPE);
        response.setContentLength(encoded.length);
        response.setDateHeader("Last-Modified", revocationList.thisUpdate().toEpochMilli());
        response.setHeader("Cache-Control", "public, max-age=" + CACHE_SECONDS);
        response.setHeader("X-Content-Type-Options", "nosniff");
        if (withBody) {
            response.getOutputStream().write(encoded);
            response.getOutputStream().flush();
        }
    }

    /**
     * The id in {@code /<uuid>.crl}; empty for any other path.
     */
    static Optional<UUID> issuerCertificateIdOf(String pathInfo) {
        if (pathInfo == null) {
            return Optional.empty();
        }
        final var matcher = LIST_PATH.matcher(pathInfo);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        try {
            final var issuerCertificateId = UUID.fromString(matcher.group(1));
            // fromString also takes odd dash positions; only the canonical
            // form, as written into certificates, names a list.
            return issuerCertificateId.toString().equalsIgnoreCase(matcher.group(1))
                    ? Optional.of(issuerCertificateId)
                    : Optional.empty();
        } catch (IllegalArgumentException notAUuid) {
            return Optional.empty();
        }
    }
}
