package com.oppshan.securedoc.web;

import com.oppshan.securedoc.pki.api.OcspAnswer;
import com.oppshan.securedoc.pki.api.OcspResponder;
import jakarta.inject.Inject;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.Serial;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

/**
 * Answers OCSP requests at {@code /pki/ocsp}, the address every leaf names:
 * {@code POST} with the DER request as the body, or {@code GET} with it
 * Base64- and URL-encoded after {@code /pki/ocsp/} (RFC 6960 appendix A).
 * Public: PDF readers and other checkers ask with no account, so it sits
 * outside the admin and request filters.
 *
 * <p>Always 200 with {@code application/ocsp-response}: a bad request gets
 * an OCSP error status inside the response, as the protocol expects.
 * Requests over {@value #MAX_REQUEST_BYTES} bytes are refused unread.
 * Proxies may keep a signed answer for {@value #CACHE_SECONDS} seconds, so a
 * revocation reaches every checker within minutes.
 */
@WebServlet(name = "ocsp", urlPatterns = {"/pki/ocsp", "/pki/ocsp/*"})
public class OcspServlet extends HttpServlet {

    @Serial
    private static final long serialVersionUID = 4471902285617745503L;

    static final String RESPONSE_CONTENT_TYPE = "application/ocsp-response";
    static final int MAX_REQUEST_BYTES = 4096;
    static final int CACHE_SECONDS = 300;

    private static final String PATH = "/pki/ocsp/";

    private final OcspResponder ocspResponder;
    private final Logger logger;

    @Inject
    public OcspServlet(OcspResponder ocspResponder, Logger logger) {
        this.ocspResponder = ocspResponder;
        this.logger = logger;
    }

    protected OcspServlet() {
        this(null, null);
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        answer(readBody(request), response);
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        answer(decodePath(request), response);
    }

    /**
     * An oversized or unreadable request becomes an empty one, which the
     * responder refuses as malformed.
     */
    private void answer(Optional<byte[]> encodedRequest, HttpServletResponse response) throws IOException {
        final var ocspAnswer = ocspResponder.respond(encodedRequest.orElse(new byte[0]));
        write(ocspAnswer, response);
    }

    private Optional<byte[]> readBody(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_REQUEST_BYTES) {
            logger.debugf("Refused an OCSP request of %d bytes", request.getContentLengthLong());
            return Optional.empty();
        }
        try (final InputStream body = request.getInputStream()) {
            final var bytes = body.readNBytes(MAX_REQUEST_BYTES + 1);
            if (bytes.length > MAX_REQUEST_BYTES) {
                logger.debugf("Refused an OCSP request over %d bytes", MAX_REQUEST_BYTES);
                return Optional.empty();
            }
            return Optional.of(bytes);
        }
    }

    /**
     * The request in the raw path after {@code /pki/ocsp/}. Read from the
     * undecoded URI, since Base64 holds {@code /}, {@code +} and {@code =},
     * which clients may send encoded or not; a {@code +} stays a plus.
     */
    static Optional<byte[]> decodePath(HttpServletRequest request) {
        final var rawPath = request.getRequestURI().substring(request.getContextPath().length());
        if (!rawPath.startsWith(PATH)) {
            return Optional.empty();
        }
        final var encoded = rawPath.substring(PATH.length());
        if (encoded.isEmpty() || encoded.length() > MAX_REQUEST_BYTES * 2) {
            return Optional.empty();
        }
        try {
            final var base64 = URLDecoder.decode(encoded.replace("+", "%2B"), StandardCharsets.UTF_8);
            return Optional.of(Base64.getDecoder().decode(base64));
        } catch (IllegalArgumentException notBase64) {
            return Optional.empty();
        }
    }

    private static void write(OcspAnswer ocspAnswer, HttpServletResponse response) throws IOException {
        final var encoded = ocspAnswer.encoded();
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(RESPONSE_CONTENT_TYPE);
        response.setContentLength(encoded.length);
        response.setHeader("X-Content-Type-Options", "nosniff");
        if (ocspAnswer.successful() && ocspAnswer.thisUpdate() != null) {
            response.setDateHeader("Last-Modified", ocspAnswer.thisUpdate().toEpochMilli());
            response.setHeader("Cache-Control", "public, max-age=" + CACHE_SECONDS + ", no-transform");
        } else {
            response.setHeader("Cache-Control", "no-store");
        }
        response.getOutputStream().write(encoded);
        response.getOutputStream().flush();
    }
}
