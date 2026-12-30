package com.oppshan.securedoc.web;

import com.oppshan.securedoc.pki.api.OcspAnswer;
import com.oppshan.securedoc.pki.api.OcspResponder;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OcspServletTest {

    // Base64 of these bytes holds '/', '+' and '=', the characters a path mangles.
    private static final byte[] REQUEST_BYTES = {(byte) 0xFB, (byte) 0xFF, (byte) 0xBF, 0x30, 0x03};
    private static final byte[] RESPONSE_BYTES = {0x30, 0x03, 0x0A, 0x01, 0x00};
    private static final Instant THIS_UPDATE = Instant.parse("2026-06-01T08:00:00Z");
    private static final OcspAnswer SIGNED =
            new OcspAnswer(RESPONSE_BYTES, true, THIS_UPDATE, THIS_UPDATE.plusSeconds(86_400));
    private static final OcspAnswer REFUSED = new OcspAnswer(new byte[]{0x30, 0x03, 0x0A, 0x01, 0x01}, false,
            null, null);

    @Mock
    private OcspResponder ocspResponder;

    @Mock
    private Logger logger;

    @Mock
    private HttpServletRequest request;

    @Mock
    private HttpServletResponse response;

    @Mock
    private ServletOutputStream outputStream;

    private OcspServlet servlet;

    @BeforeEach
    void setUp() throws IOException {
        given(response.getOutputStream()).willReturn(outputStream);
        given(request.getContextPath()).willReturn("");
        given(ocspResponder.respond(any())).willReturn(SIGNED);
        servlet = new OcspServlet(ocspResponder, logger);
    }

    @Nested
    class Post {

        @Test
        void passesTheBodyToTheResponderAndSendsItsAnswer() throws IOException {
            givenBody(REQUEST_BYTES, REQUEST_BYTES.length);

            servlet.doPost(request, response);

            verify(ocspResponder).respond(REQUEST_BYTES);
            verify(response).setStatus(HttpServletResponse.SC_OK);
            verify(response).setContentType("application/ocsp-response");
            verify(response).setContentLength(RESPONSE_BYTES.length);
            verify(response).setDateHeader("Last-Modified", THIS_UPDATE.toEpochMilli());
            verify(response).setHeader("Cache-Control", "public, max-age=" + OcspServlet.CACHE_SECONDS
                    + ", no-transform");
            verify(response).setHeader("X-Content-Type-Options", "nosniff");
            verify(outputStream).write(RESPONSE_BYTES);
        }

        @Test
        void aRefusal_isSentButNeverCached() throws IOException {
            givenBody(REQUEST_BYTES, REQUEST_BYTES.length);
            given(ocspResponder.respond(any())).willReturn(REFUSED);

            servlet.doPost(request, response);

            verify(response).setStatus(HttpServletResponse.SC_OK);
            verify(response).setHeader("Cache-Control", "no-store");
            verify(response, never()).setDateHeader(any(), any(Long.class));
            verify(outputStream).write(REFUSED.encoded());
        }

        @Test
        void exactlyTheLimit_isRead() throws IOException {
            final var atLimit = new byte[OcspServlet.MAX_REQUEST_BYTES];
            givenBody(atLimit, atLimit.length);

            servlet.doPost(request, response);

            verify(ocspResponder).respond(atLimit);
        }

        @Test
        void aDeclaredLengthOverTheLimit_isRefusedUnread() throws IOException {
            givenBody(REQUEST_BYTES, OcspServlet.MAX_REQUEST_BYTES + 1);

            servlet.doPost(request, response);

            verify(request, never()).getInputStream();
            verifyEmptyRequestAnswered();
        }

        @Test
        void aBodyOverTheLimitWithNoDeclaredLength_isRefused() throws IOException {
            givenBody(new byte[OcspServlet.MAX_REQUEST_BYTES + 1], -1);

            servlet.doPost(request, response);

            verifyEmptyRequestAnswered();
        }
    }

    @Nested
    class Get {

        @Test
        void decodesAPercentEncodedRequest() throws IOException {
            final var encoded = URLEncoder.encode(Base64.getEncoder().encodeToString(REQUEST_BYTES),
                    StandardCharsets.UTF_8);
            givenUri("/pki/ocsp/" + encoded);

            servlet.doGet(request, response);

            verify(ocspResponder).respond(REQUEST_BYTES);
            verify(outputStream).write(RESPONSE_BYTES);
        }

        @Test
        void decodesARequestSentWithRawSlashesAndPluses() throws IOException {
            final var raw = Base64.getEncoder().encodeToString(REQUEST_BYTES);
            givenUri("/pki/ocsp/" + raw);

            servlet.doGet(request, response);

            verify(ocspResponder).respond(REQUEST_BYTES);
        }

        @Test
        void readsThePathAfterTheContextPath() throws IOException {
            given(request.getContextPath()).willReturn("/securedoc");
            givenUri("/securedoc/pki/ocsp/" + Base64.getEncoder().encodeToString(REQUEST_BYTES));

            servlet.doGet(request, response);

            verify(ocspResponder).respond(REQUEST_BYTES);
        }

        @ParameterizedTest
        @ValueSource(strings = {"/pki/ocsp", "/pki/ocsp/", "/pki/ocsp/not*base64!", "/pki/ocspX/MAo="})
        void aPathWithNoReadableRequest_isAnsweredAsEmpty(String uri) throws IOException {
            givenUri(uri);

            servlet.doGet(request, response);

            verifyEmptyRequestAnswered();
        }

        @Test
        void anOverlongPath_isAnsweredAsEmpty() throws IOException {
            givenUri("/pki/ocsp/" + "A".repeat(OcspServlet.MAX_REQUEST_BYTES * 2 + 4));

            servlet.doGet(request, response);

            verifyEmptyRequestAnswered();
        }
    }

    private void verifyEmptyRequestAnswered() throws IOException {
        final var captor = ArgumentCaptor.forClass(byte[].class);
        verify(ocspResponder).respond(captor.capture());
        assertArrayEquals(new byte[0], captor.getValue());
        verify(response).setContentType("application/ocsp-response");
    }

    private void givenUri(String uri) {
        given(request.getRequestURI()).willReturn(uri);
    }

    private void givenBody(byte[] body, long declaredLength) throws IOException {
        given(request.getContentLengthLong()).willReturn(declaredLength);
        final var input = new ByteArrayInputStream(body);
        given(request.getInputStream()).willReturn(new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return input.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int read() {
                return input.read();
            }
        });
    }
}
