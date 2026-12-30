package com.oppshan.securedoc.web;

import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.RevocationList;
import com.oppshan.securedoc.pki.api.RevocationLists;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RevocationListServletTest {

    private static final UUID ISSUER_ID = UUID.fromString("3f2b8c1e-5d4a-4b7e-9c2f-1a2b3c4d5e6f");
    private static final byte[] ENCODED = {0x30, 0x03, 0x02, 0x01, 0x07};
    private static final Instant THIS_UPDATE = Instant.parse("2026-06-01T08:00:00Z");
    private static final RevocationList REVOCATION_LIST =
            new RevocationList(ENCODED, THIS_UPDATE, THIS_UPDATE.plusSeconds(86_400));

    @Mock
    private RevocationLists revocationLists;

    @Mock
    private Logger logger;

    @Mock
    private HttpServletRequest request;

    @Mock
    private HttpServletResponse response;

    @Mock
    private ServletOutputStream outputStream;

    private RevocationListServlet servlet;

    @BeforeEach
    void setUp() throws IOException {
        given(response.getOutputStream()).willReturn(outputStream);
        servlet = new RevocationListServlet(revocationLists, logger);
    }

    @Test
    void get_servesTheListWithItsHeaders() throws IOException {
        givenPath("/" + ISSUER_ID + ".crl");
        given(revocationLists.revocationList(ISSUER_ID)).willReturn(Optional.of(REVOCATION_LIST));

        servlet.doGet(request, response);

        verify(response).setContentType("application/pkix-crl");
        verify(response).setContentLength(ENCODED.length);
        verify(response).setDateHeader("Last-Modified", THIS_UPDATE.toEpochMilli());
        verify(response).setHeader("Cache-Control", "public, max-age=" + RevocationListServlet.CACHE_SECONDS);
        verify(response).setHeader("X-Content-Type-Options", "nosniff");
        verify(outputStream).write(ENCODED);
        verify(response, never()).sendError(any(Integer.class));
    }

    @Test
    void get_acceptsAnUpperCaseId() throws IOException {
        givenPath("/" + ISSUER_ID.toString().toUpperCase() + ".crl");
        given(revocationLists.revocationList(ISSUER_ID)).willReturn(Optional.of(REVOCATION_LIST));

        servlet.doGet(request, response);

        verify(outputStream).write(ENCODED);
    }

    @Test
    void head_sendsTheHeadersWithoutABody() throws IOException {
        givenPath("/" + ISSUER_ID + ".crl");
        given(revocationLists.revocationList(ISSUER_ID)).willReturn(Optional.of(REVOCATION_LIST));

        servlet.doHead(request, response);

        verify(response).setContentType("application/pkix-crl");
        verify(response).setContentLength(ENCODED.length);
        verifyNoInteractions(outputStream);
    }

    @Test
    void get_whenThereIsNoListForTheId_is404() throws IOException {
        givenPath("/" + ISSUER_ID + ".crl");
        given(revocationLists.revocationList(ISSUER_ID)).willReturn(Optional.empty());

        servlet.doGet(request, response);

        verify(response).sendError(HttpServletResponse.SC_NOT_FOUND);
        verifyNoInteractions(outputStream);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "",
            "/",
            "/3f2b8c1e-5d4a-4b7e-9c2f-1a2b3c4d5e6f",
            "/3f2b8c1e-5d4a-4b7e-9c2f-1a2b3c4d5e6f.crt",
            "/3f2b8c1e-5d4a-4b7e-9c2f-1a2b3c4d5e6f.crl/extra",
            "/x/3f2b8c1e-5d4a-4b7e-9c2f-1a2b3c4d5e6f.crl",
            "/root.crl",
            "/3f2b8c1e5d4a-4b7e-9c2f-1a2b-3c4d5e6f.crl",
            "/3f2b8c1e-5d4a-4b7e-9c2f-1a2b3c4d5e6g.crl",
    })
    void get_onAPathThatIsNotAListAddress_is404WithoutLookingUp(String pathInfo) throws IOException {
        givenPath(pathInfo);

        servlet.doGet(request, response);

        verify(response).sendError(HttpServletResponse.SC_NOT_FOUND);
        verifyNoInteractions(revocationLists);
    }

    @Test
    void get_whenTheListCantBeSigned_is503() throws IOException {
        givenPath("/" + ISSUER_ID + ".crl");
        given(revocationLists.revocationList(ISSUER_ID))
                .willThrow(new PkiException(PkiException.Code.ROOT_NOT_CONFIGURED, "no master key"));

        servlet.doGet(request, response);

        verify(response).sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        verifyNoInteractions(outputStream);
    }

    @Test
    void get_whenSigningFailsUnexpectedly_is503() throws IOException {
        givenPath("/" + ISSUER_ID + ".crl");
        given(revocationLists.revocationList(ISSUER_ID)).willThrow(new IllegalStateException("broken key"));

        servlet.doGet(request, response);

        verify(response).sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        verifyNoInteractions(outputStream);
    }

    @Test
    void issuerCertificateIdOf_readsTheCanonicalId() {
        assertThat(RevocationListServlet.issuerCertificateIdOf("/" + ISSUER_ID + ".crl"), is(Optional.of(ISSUER_ID)));
    }

    private void givenPath(String pathInfo) {
        given(request.getPathInfo()).willReturn(pathInfo);
    }
}
