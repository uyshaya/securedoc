package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.RequestDetailView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.model.Request;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.DocumentSigner;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.SignRequest;
import com.oppshan.securedoc.pki.api.SignatureResult;
import com.oppshan.securedoc.repository.DocumentRepository;
import com.oppshan.securedoc.repository.RequestRepository;
import com.oppshan.securedoc.repository.StaffRepository;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

/**
 * Rules of {@link DocumentService#issueForRequest} with every collaborator
 * mocked.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DocumentServiceTest {

    private static final String REFERENCE = "REQ-2026-0001";
    private static final byte[] RENDERED_PDF = "rendered".getBytes(StandardCharsets.UTF_8);
    private static final byte[] STAMPED_PDF = "stamped".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SIGNED_CONTENT_DIGEST = new byte[32];
    private static final byte[] CMS_SIGNATURE = "cms signature".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SIGNED_PDF = "stamped and signed".getBytes(StandardCharsets.UTF_8);

    @Mock
    private RequestRepository requestRepository;

    @Mock
    private StaffRepository staffRepository;

    @Mock
    private DocumentRepository documentRepository;

    @Mock
    private DocumentGenerationService generationService;

    @Mock
    private VerificationStamp verificationStamp;

    @Mock
    private PdfSignatureField pdfSignatureField;

    @Mock
    private PreparedPdfSignature preparedSignature;

    @Mock
    private DocumentSigner documentSigner;

    @Mock
    private RequestService requestService;

    @Mock
    private Logger logger;

    private DocumentService documentService;
    private UUID requestId;
    private UUID organizationId;
    private UUID staffId;
    private UUID leafId;
    private RequestDetailView detail;
    private Request request;
    private Staff staff;

    @BeforeEach
    void setUp() {
        documentService = new DocumentService(requestRepository, staffRepository, documentRepository,
                generationService, verificationStamp, pdfSignatureField, documentSigner, requestService, logger);
        requestId = UUID.randomUUID();
        organizationId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        leafId = UUID.randomUUID();

        detail = mock(RequestDetailView.class);
        given(detail.getReferenceNumber()).willReturn(REFERENCE);
        given(detail.getDocumentName()).willReturn("Barangay Clearance");
        given(detail.isActionable()).willReturn(true);
        request = new Request().setId(requestId).setStatus(Request.Status.PENDING);
        staff = new Staff().setId(staffId).setFirstName("Maria").setLastName("Santos");

        given(documentRepository.countByRequestId(requestId)).willReturn(0L);
        given(requestService.getDetail(requestId, organizationId)).willReturn(Optional.of(detail));
        given(requestRepository.findById(requestId)).willReturn(Optional.of(request));
        given(staffRepository.findById(staffId)).willReturn(Optional.of(staff));
        given(generationService.generate(eq(detail), any(Instant.class))).willReturn(RENDERED_PDF);
        given(verificationStamp.stamp(eq(RENDERED_PDF), anyString(), eq(REFERENCE))).willReturn(STAMPED_PDF);
        given(pdfSignatureField.prepare(eq(STAMPED_PDF), eq(REFERENCE), eq("Maria Santos"), any(Instant.class)))
                .willReturn(preparedSignature);
        given(preparedSignature.signedContentDigest()).willReturn(SIGNED_CONTENT_DIGEST);
        given(preparedSignature.complete(CMS_SIGNATURE)).willReturn(SIGNED_PDF);
        given(documentSigner.sign(any(SignRequest.class))).willAnswer(invocation -> new SignatureResult(
                CMS_SIGNATURE, leafId, invocation.<SignRequest>getArgument(0).signedAt()));
    }

    @Nested
    class Issuing {

        @Test
        void issue_savesTheSignedPdfWithItsHashAndSignature() {
            assertThat(documentService.issueForRequest(requestId, organizationId, staffId), is(true));

            final var document = insertedDocument();
            assertArrayEquals(SIGNED_PDF, document.getDocumentData());
            assertThat(document.getFileSize(), is(SIGNED_PDF.length));
            assertThat(document.getFileHash(), is(DocumentHash.sha256Hex(SIGNED_PDF)));
            assertThat(document.getDigitalSignature(), is(Base64.getEncoder().encodeToString(CMS_SIGNATURE)));
            assertThat(document.getCertificateId(), is(leafId));
            assertThat(document.getRequest(), is(sameInstance(request)));
            assertThat(document.getIssuedBy(), is(sameInstance(staff)));
            assertThat(document.getFileName(), is("Barangay Clearance - " + REFERENCE + ".pdf"));
        }

        @Test
        void issue_signsTheDigestOfWhatTheSignatureFieldCoversNamingTheApprover() {
            documentService.issueForRequest(requestId, organizationId, staffId);

            final var signRequest = signRequest();
            assertArrayEquals(SIGNED_CONTENT_DIGEST, signRequest.sha256Digest());
            assertThat(signRequest.organizationId(), is(organizationId));
            assertThat(signRequest.documentReference(), is(REFERENCE));
            assertThat(signRequest.approverName(), is("Maria Santos"));
        }

        @Test
        void issue_usesOneWholeSecondInstantForDateIssueAndSignature() {
            final var before = Instant.now().truncatedTo(ChronoUnit.SECONDS);

            documentService.issueForRequest(requestId, organizationId, staffId);

            final var renderedAt = ArgumentCaptor.forClass(Instant.class);
            then(generationService).should().generate(eq(detail), renderedAt.capture());
            final var issuedAt = renderedAt.getValue();
            assertThat(issuedAt, is(issuedAt.truncatedTo(ChronoUnit.SECONDS)));
            assertThat(issuedAt, greaterThanOrEqualTo(before));
            assertThat(issuedAt, lessThanOrEqualTo(Instant.now()));
            assertThat(signRequest().signedAt(), is(issuedAt));
            then(pdfSignatureField).should().prepare(STAMPED_PDF, REFERENCE, "Maria Santos", issuedAt);
            assertThat(insertedDocument().getIssuedAt(), is(issuedAt));
            assertThat(insertedDocument().getSignedAt(), is(issuedAt));
        }

        @Test
        void issue_stampsTheTokenItSavesWithTheDocument() {
            documentService.issueForRequest(requestId, organizationId, staffId);

            final var token = ArgumentCaptor.forClass(String.class);
            then(verificationStamp).should().stamp(eq(RENDERED_PDF), token.capture(), eq(REFERENCE));
            assertThat(insertedDocument().getVerificationToken(), is(token.getValue()));
        }

        @Test
        void issue_writesTheSignatureIntoThePdfAndClosesIt() {
            documentService.issueForRequest(requestId, organizationId, staffId);

            final var order = inOrder(preparedSignature, documentRepository);
            order.verify(preparedSignature).complete(CMS_SIGNATURE);
            order.verify(documentRepository).insertWithSession(any(Document.class));
            order.verify(preparedSignature).close();
        }

        @Test
        void issue_completesTheRequestAsProcessedByTheApprover() {
            documentService.issueForRequest(requestId, organizationId, staffId);

            then(requestRepository).should().updateWithSession(request);
            assertThat(request.getStatus(), is(Request.Status.COMPLETED));
            assertThat(request.getProcessedBy(), is(sameInstance(staff)));
        }

        @Test
        void issue_whenAlreadyIssued_succeedsWithoutIssuingAgain() {
            given(documentRepository.countByRequestId(requestId)).willReturn(1L);

            assertThat(documentService.issueForRequest(requestId, organizationId, staffId), is(true));

            assertNothingRenderedOrWritten();
        }
    }

    @Nested
    class Refusals {

        @Test
        void issue_withoutRequestId_refuses() {
            assertThat(documentService.issueForRequest(null, organizationId, staffId), is(false));
            assertNothingRenderedOrWritten();
        }

        @Test
        void issue_withoutOrganizationId_refuses() {
            assertThat(documentService.issueForRequest(requestId, null, staffId), is(false));
            assertNothingRenderedOrWritten();
        }

        @Test
        void issue_withoutStaffId_refuses() {
            assertThat(documentService.issueForRequest(requestId, organizationId, null), is(false));
            assertNothingRenderedOrWritten();
        }

        @Test
        void issue_forRequestOfAnotherOrganization_refuses() {
            given(requestService.getDetail(requestId, organizationId)).willReturn(Optional.empty());

            assertThat(documentService.issueForRequest(requestId, organizationId, staffId), is(false));
            assertNothingRenderedOrWritten();
        }

        @Test
        void issue_forRequestThatIsNoLongerActionable_refuses() {
            given(detail.isActionable()).willReturn(false);

            assertThat(documentService.issueForRequest(requestId, organizationId, staffId), is(false));
            assertNothingRenderedOrWritten();
        }

        @Test
        void issue_whenRequestRowIsGone_refuses() {
            given(requestRepository.findById(requestId)).willReturn(Optional.empty());

            assertThat(documentService.issueForRequest(requestId, organizationId, staffId), is(false));
            assertNothingRenderedOrWritten();
        }

        @Test
        void issue_byUnknownStaff_refuses() {
            given(staffRepository.findById(staffId)).willReturn(Optional.empty());

            assertThat(documentService.issueForRequest(requestId, organizationId, staffId), is(false));
            assertNothingRenderedOrWritten();
        }

        @Test
        void issue_whenRenderingFails_passesTheRefusalOnAndSignsNothing() {
            final var renderFailure = BusinessException.documentRenderFailed(REFERENCE);
            given(generationService.generate(eq(detail), any(Instant.class))).willThrow(renderFailure);

            final var exception = assertThrows(BusinessException.class,
                    () -> documentService.issueForRequest(requestId, organizationId, staffId));

            assertThat(exception, is(sameInstance(renderFailure)));
            then(pdfSignatureField).should(never()).prepare(any(), any(), any(), any());
            then(documentSigner).should(never()).sign(any());
            assertNothingWritten();
        }

        @Test
        void issue_whenTheSignatureFieldCannotBeAdded_signsNothing() {
            final var fieldFailure = new IllegalStateException("not a PDF");
            given(pdfSignatureField.prepare(any(), any(), any(), any())).willThrow(fieldFailure);

            final var exception = assertThrows(IllegalStateException.class,
                    () -> documentService.issueForRequest(requestId, organizationId, staffId));

            assertThat(exception, is(sameInstance(fieldFailure)));
            then(documentSigner).should(never()).sign(any());
            assertNothingWritten();
        }
    }

    @Nested
    class SigningRefusals {

        @Test
        void issue_whenSigningIsNotSetUp_refusesAsNotSetUp() {
            final var refusal = givenSigningRefused(PkiException.Code.NOT_SET_UP);

            final var exception = assertThrows(BusinessException.class,
                    () -> documentService.issueForRequest(requestId, organizationId, staffId));

            assertThat(exception.getMessageCode(), is(MessageCode.SIGNING_NOT_SET_UP));
            assertThat(exception.getCause(), is(sameInstance(refusal)));
            assertNothingWritten();
        }

        @Test
        void issue_whenSigningIsRefused_closesThePdfWithoutWritingASignature() {
            givenSigningRefused(PkiException.Code.NOT_SET_UP);

            assertThrows(BusinessException.class,
                    () -> documentService.issueForRequest(requestId, organizationId, staffId));

            then(preparedSignature).should(never()).complete(any());
            then(preparedSignature).should().close();
        }

        @ParameterizedTest
        @EnumSource(value = PkiException.Code.class, names = {"ROOT_NOT_CONFIGURED", "INTERMEDIATE_UNUSABLE"})
        void issue_whenSigningKeyCannotBeUsed_refusesAsUnavailable(PkiException.Code code) {
            final var refusal = givenSigningRefused(code);

            final var exception = assertThrows(BusinessException.class,
                    () -> documentService.issueForRequest(requestId, organizationId, staffId));

            assertThat(exception.getMessageCode(), is(MessageCode.SIGNING_UNAVAILABLE));
            assertThat(exception.getCause(), is(sameInstance(refusal)));
            assertNothingWritten();
        }

        @ParameterizedTest
        @EnumSource(value = PkiException.Code.class, names = {"ALREADY_SET_UP", "UNKNOWN_CERTIFICATE"})
        void issue_withUnexpectedPkiRefusal_letsItThrough(PkiException.Code code) {
            final var refusal = givenSigningRefused(code);

            final var exception = assertThrows(PkiException.class,
                    () -> documentService.issueForRequest(requestId, organizationId, staffId));

            assertThat(exception, is(sameInstance(refusal)));
            assertNothingWritten();
        }

        @Test
        void issue_whenSavingFailsAfterSigning_logsTheOrphanLeafAndCompletesNothing() {
            final var saveFailure = new IllegalStateException("insert failed");
            given(documentRepository.insertWithSession(any(Document.class))).willThrow(saveFailure);

            final var exception = assertThrows(IllegalStateException.class,
                    () -> documentService.issueForRequest(requestId, organizationId, staffId));

            assertThat(exception, is(sameInstance(saveFailure)));
            then(logger).should().warnf(anyString(), eq(requestId), eq(leafId));
            then(requestRepository).should(never()).updateWithSession(any(Request.class));
            assertThat(request.getStatus(), is(Request.Status.PENDING));
        }

        @Test
        void issue_whenWritingTheSignatureIntoThePdfFails_logsTheOrphanLeafAndWritesNothing() {
            final var writeFailure = new IllegalStateException("not enough space");
            given(preparedSignature.complete(CMS_SIGNATURE)).willThrow(writeFailure);

            final var exception = assertThrows(IllegalStateException.class,
                    () -> documentService.issueForRequest(requestId, organizationId, staffId));

            assertThat(exception, is(sameInstance(writeFailure)));
            then(logger).should().warnf(anyString(), eq(requestId), eq(leafId));
            then(preparedSignature).should().close();
            assertNothingWritten();
            assertThat(request.getStatus(), is(Request.Status.PENDING));
        }

        private PkiException givenSigningRefused(PkiException.Code code) {
            final var refusal = new PkiException(code, "refused");
            given(documentSigner.sign(any(SignRequest.class))).willThrow(refusal);
            return refusal;
        }
    }

    private Document insertedDocument() {
        final var captor = ArgumentCaptor.forClass(Document.class);
        then(documentRepository).should().insertWithSession(captor.capture());
        return captor.getValue();
    }

    private SignRequest signRequest() {
        final var captor = ArgumentCaptor.forClass(SignRequest.class);
        then(documentSigner).should().sign(captor.capture());
        return captor.getValue();
    }

    private void assertNothingRenderedOrWritten() {
        then(generationService).should(never()).generate(any(), any());
        then(pdfSignatureField).should(never()).prepare(any(), any(), any(), any());
        then(documentSigner).should(never()).sign(any());
        assertNothingWritten();
    }

    private void assertNothingWritten() {
        then(documentRepository).should(never()).insertWithSession(any(Document.class));
        then(requestRepository).should(never()).updateWithSession(any(Request.class));
    }
}
