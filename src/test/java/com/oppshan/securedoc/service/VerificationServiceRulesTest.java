package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.pki.api.SignatureStatus;
import com.oppshan.securedoc.pki.api.SignatureVerifier;
import com.oppshan.securedoc.pki.api.VerificationOutcome;
import com.oppshan.securedoc.pki.api.VerifyRequest;
import com.oppshan.securedoc.repository.DocumentRepository;
import com.oppshan.securedoc.service.PdfSignatureReader.EmbeddedSignature;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

/**
 * Order of checks and result mapping of {@link VerificationService} with
 * every collaborator mocked.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VerificationServiceRulesTest {

    private static final String REFERENCE = "550e8400-e29b-41d4-a716-446655440000";
    private static final String TOKEN = "3f1c9a52-6b7e-4d18-9a0f-2c5e8d7b1a46";
    private static final byte[] PDF_BYTES = "%PDF signed bytes".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SIGNED_CONTENT_DIGEST = new byte[32];
    private static final byte[] CMS_SIGNATURE = "cms".getBytes(StandardCharsets.UTF_8);
    private static final Instant SIGNED_AT = Instant.parse("2026-12-20T03:15:00Z");

    @Mock
    private DocumentRepository documentRepository;

    @Mock
    private PdfSignatureReader pdfSignatureReader;

    @Mock
    private SignatureVerifier signatureVerifier;

    @Mock
    private Logger logger;

    private VerificationService verificationService;
    private UUID organizationId;
    private UUID leafId;
    private Document document;
    private DocumentVerificationView details;

    @BeforeEach
    void setUp() {
        verificationService = new VerificationService(documentRepository, pdfSignatureReader, signatureVerifier,
                logger);
        organizationId = UUID.randomUUID();
        leafId = UUID.randomUUID();
        document = new Document()
                .setId(UUID.randomUUID())
                .setDocumentData(PDF_BYTES)
                .setFileHash(DocumentHash.sha256Hex(PDF_BYTES))
                .setCertificateId(leafId)
                .setSignedAt(SIGNED_AT);
        details = new DocumentVerificationView().setReferenceNumber(REFERENCE);

        given(documentRepository.findByReferenceNumber(REFERENCE)).willReturn(Optional.of(document));
        given(documentRepository.findByVerificationToken(TOKEN)).willReturn(Optional.of(document));
        given(documentRepository.findVerificationDetailsByDocumentId(document.getId()))
                .willReturn(Optional.of(details));
        given(documentRepository.findOrganizationIdByDocumentId(document.getId()))
                .willReturn(Optional.of(organizationId));
        given(pdfSignatureReader.read(PDF_BYTES))
                .willReturn(Optional.of(new EmbeddedSignature(SIGNED_CONTENT_DIGEST, CMS_SIGNATURE)));
        given(signatureVerifier.verify(any(VerifyRequest.class)))
                .willReturn(new VerificationOutcome(SignatureStatus.VALID, "Maria Santos"));
    }

    @Nested
    class Lookup {

        @Test
        void verifyByReference_matchesIgnoringCaseAndSurroundingSpaces() {
            final var result = verificationService.verifyByReference("  " + REFERENCE.toUpperCase(Locale.ROOT) + "  ");

            assertThat(result.orElseThrow().getResult(), is(Result.VALID));
        }

        @Test
        void verifyByToken_matchesIgnoringSurroundingSpaces() {
            final var result = verificationService.verifyByToken(" " + TOKEN + " ");

            assertThat(result.orElseThrow().getResult(), is(Result.VALID));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = "   ")
        void verifyByReference_withoutReference_findsNothingAndLooksNothingUp(String reference) {
            assertThat(verificationService.verifyByReference(reference).isEmpty(), is(true));

            then(documentRepository).should(never()).findByReferenceNumber(anyString());
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = "   ")
        void verifyByToken_withoutToken_findsNothingAndLooksNothingUp(String token) {
            assertThat(verificationService.verifyByToken(token).isEmpty(), is(true));

            then(documentRepository).should(never()).findByVerificationToken(anyString());
        }

        @Test
        void verifyByToken_withUnknownToken_findsNothing() {
            assertThat(verificationService.verifyByToken("unknown").isEmpty(), is(true));
        }

        @Test
        void verifyByReference_withUnknownReference_findsNothing() {
            assertThat(verificationService.verifyByReference("unknown").isEmpty(), is(true));
        }

        @Test
        void verify_whenTheDetailsAreGone_findsNothing() {
            given(documentRepository.findVerificationDetailsByDocumentId(document.getId()))
                    .willReturn(Optional.empty());

            assertThat(verificationService.verifyByToken(TOKEN).isEmpty(), is(true));
        }
    }

    @Nested
    class Checks {

        @Test
        void verify_whenTheBytesNoLongerMatchTheirHash_reportsTamperedWithoutCheckingTheSignature() {
            document.setFileHash(DocumentHash.sha256Hex("other bytes".getBytes(StandardCharsets.UTF_8)));

            final var view = verificationService.verifyByToken(TOKEN).orElseThrow();

            assertThat(view.getResult(), is(Result.TAMPERED));
            then(signatureVerifier).should(never()).verify(any());
        }

        @Test
        void verify_comparesTheHashIgnoringCase() {
            document.setFileHash(DocumentHash.sha256Hex(PDF_BYTES).toUpperCase(Locale.ROOT));

            assertThat(verificationService.verifyByToken(TOKEN).orElseThrow().getResult(), is(Result.VALID));
        }

        @Test
        void verify_documentFromBeforeSigning_reportsUnsignedWithoutCheckingTheSignature() {
            document.setCertificateId(null);

            final var view = verificationService.verifyByToken(TOKEN).orElseThrow();

            assertThat(view.getResult(), is(Result.UNSIGNED));
            then(pdfSignatureReader).should(never()).read(any());
            then(signatureVerifier).should(never()).verify(any());
        }

        @Test
        void verify_whenThePdfHasNoReadableSignature_reportsInvalidSignature() {
            given(pdfSignatureReader.read(PDF_BYTES)).willReturn(Optional.empty());

            assertUnverifiableAsInvalidSignature();
        }

        @Test
        void verify_whenTheSigningTimeIsMissing_reportsInvalidSignature() {
            document.setSignedAt(null);

            assertUnverifiableAsInvalidSignature();
        }

        @Test
        void verify_whenTheOrganizationIsMissing_reportsInvalidSignature() {
            given(documentRepository.findOrganizationIdByDocumentId(document.getId())).willReturn(Optional.empty());

            assertUnverifiableAsInvalidSignature();
        }

        @Test
        void verify_asksThePkiModuleAboutTheEmbeddedSignature() {
            verificationService.verifyByToken(TOKEN);

            final var captor = ArgumentCaptor.forClass(VerifyRequest.class);
            then(signatureVerifier).should().verify(captor.capture());
            final var verifyRequest = captor.getValue();
            assertThat(verifyRequest.organizationId(), is(organizationId));
            assertThat(verifyRequest.leafCertificateId(), is(leafId));
            assertArrayEquals(SIGNED_CONTENT_DIGEST, verifyRequest.signedContentDigest());
            assertArrayEquals(CMS_SIGNATURE, verifyRequest.cmsSignature());
            assertThat(verifyRequest.signedAt(), is(SIGNED_AT));
        }

        @ParameterizedTest
        @CsvSource({
                "VALID, VALID",
                "INVALID_SIGNATURE, INVALID_SIGNATURE",
                "UNTRUSTED, UNTRUSTED",
                "REVOKED, REVOKED"
        })
        void verify_reportsThePkiModulesOutcome(SignatureStatus status, Result expected) {
            given(signatureVerifier.verify(any(VerifyRequest.class)))
                    .willReturn(new VerificationOutcome(status, "Maria Santos"));

            final var view = verificationService.verifyByReference(REFERENCE).orElseThrow();

            assertThat(view.getResult(), is(expected));
            assertThat(view.getApproverName(), is("Maria Santos"));
        }

        private void assertUnverifiableAsInvalidSignature() {
            final var view = verificationService.verifyByToken(TOKEN).orElseThrow();

            assertThat(view.getResult(), is(Result.INVALID_SIGNATURE));
            assertThat(view.getApproverName(), is(nullValue()));
            then(signatureVerifier).should(never()).verify(any());
        }
    }
}
