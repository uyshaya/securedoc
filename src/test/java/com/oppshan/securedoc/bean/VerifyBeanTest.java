package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.service.VerificationService;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.primefaces.model.file.UploadedFile;

import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VerifyBeanTest {

    private static final String TOKEN = "3f1c9a52-6b7e-4d18-9a0f-2c5e8d7b1a46";
    private static final String REFERENCE = "550e8400-e29b-41d4-a716-446655440000";
    private static final byte[] IMAGE_BYTES = {(byte) 0x89, 'P', 'N', 'G'};
    private static final byte[] PDF_BYTES = {'%', 'P', 'D', 'F', '-'};

    @Mock
    private VerificationService verificationService;

    @Mock
    private I18n i18n;

    private VerifyBean verifyBean;
    private DocumentVerificationView verification;

    @BeforeEach
    void setUp() {
        verifyBean = new VerifyBean(verificationService, i18n, Logger.getLogger(VerifyBeanTest.class));
        verification = new DocumentVerificationView().setReferenceNumber(REFERENCE).setResult(Result.VALID);
        given(i18n.get(anyString())).willAnswer(invocation -> "text of " + invocation.getArgument(0));
        given(i18n.get(anyString(), any(Object.class))).willAnswer(invocation -> "text of "
                + invocation.getArgument(0));
        given(i18n.get(anyString(), any(Object[].class))).willAnswer(invocation -> "text of "
                + invocation.getArgument(0));
    }

    @Nested
    class Options {

        @Test
        void noCardIsOpenAtFirst() {
            assertThat(verifyBean.isQuickCheckOpen(), is(false));
            assertThat(verifyBean.isFullProofOpen(), is(false));
        }

        @Test
        void openQuickCheck_opensOnlyQuickCheck() {
            verifyBean.openQuickCheck();

            assertThat(verifyBean.isQuickCheckOpen(), is(true));
            assertThat(verifyBean.isFullProofOpen(), is(false));
        }

        @Test
        void openFullProof_opensOnlyFullProof() {
            verifyBean.openFullProof();

            assertThat(verifyBean.isFullProofOpen(), is(true));
            assertThat(verifyBean.isQuickCheckOpen(), is(false));
        }

        @Test
        void openingTheOtherCard_clearsTheResultAndNotice() {
            verifyBean.openQuickCheck();
            given(verificationService.verifyByReference(REFERENCE)).willReturn(Optional.of(verification));
            verifyBean.setReferenceNumber(REFERENCE);
            verifyBean.verifyByReference();

            verifyBean.openFullProof();

            assertThat(verifyBean.getVerification(), is(nullValue()));
            assertThat(verifyBean.getNotice(), is(nullValue()));
        }

        @Test
        void reopeningTheSameCard_keepsTheResult() {
            verifyBean.openQuickCheck();
            given(verificationService.verifyByReference(REFERENCE)).willReturn(Optional.of(verification));
            verifyBean.setReferenceNumber(REFERENCE);
            verifyBean.verifyByReference();

            verifyBean.openQuickCheck();

            assertThat(verifyBean.getVerification(), is(sameInstance(verification)));
        }

        @Test
        void openingACardAfterAQrLink_clearsTheLinksResult() {
            given(verificationService.verifyByToken(TOKEN)).willReturn(Optional.of(verification));
            verifyBean.setToken(TOKEN);
            verifyBean.verifyByToken();

            verifyBean.openFullProof();

            assertThat(verifyBean.getVerification(), is(nullValue()));
        }
    }

    @Nested
    class QrLink {

        @Test
        void verifyByToken_showsTheDocumentTheQrCodeNames() {
            given(verificationService.verifyByToken(TOKEN)).willReturn(Optional.of(verification));
            verifyBean.setToken(TOKEN);

            verifyBean.verifyByToken();

            assertThat(verifyBean.getVerification(), is(sameInstance(verification)));
            assertThat(verifyBean.getNotice(), is(nullValue()));
        }

        @Test
        void verifyByToken_withUnknownToken_showsTheQrNotFoundNotice() {
            given(verificationService.verifyByToken(TOKEN)).willReturn(Optional.empty());
            verifyBean.setToken(TOKEN);

            verifyBean.verifyByToken();

            assertThat(verifyBean.getVerification(), is(nullValue()));
            assertThat(verifyBean.getNotice(), is("text of verify.token.notFound"));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = "  ")
        void verifyByToken_withoutToken_justShowsTheCards(String token) {
            verifyBean.setToken(token);

            verifyBean.verifyByToken();

            then(verificationService).should(never()).verifyByToken(any());
            assertThat(verifyBean.getNotice(), is(nullValue()));
            assertThat(verifyBean.getVerification(), is(nullValue()));
        }
    }

    @Nested
    class Arrival {

        @Test
        void arrive_afterThePageTimedOut_explainsIt() {
            verifyBean.setExpired(true);

            verifyBean.arrive();

            assertThat(verifyBean.isTimedOutNoticeShown(), is(true));
        }

        @Test
        void arrive_onAnOrdinaryVisit_saysNothingAboutTimingOut() {
            verifyBean.arrive();

            assertThat(verifyBean.isTimedOutNoticeShown(), is(false));
        }

        @Test
        void arrive_checksTheTokenOfAQrLink() {
            given(verificationService.verifyByToken(TOKEN)).willReturn(Optional.of(verification));
            verifyBean.setToken(TOKEN);

            verifyBean.arrive();

            assertThat(verifyBean.getVerification(), is(sameInstance(verification)));
        }

        @Test
        void theTimedOutNotice_goesOnceTheVerifierOpensACard() {
            verifyBean.setExpired(true);
            verifyBean.arrive();

            verifyBean.openQuickCheck();

            assertThat(verifyBean.isTimedOutNoticeShown(), is(false));
        }

        @Test
        void theTimedOutNotice_goesOnceACheckRuns() {
            verifyBean.setExpired(true);
            verifyBean.arrive();
            given(verificationService.verifyByReference(REFERENCE)).willReturn(Optional.empty());
            verifyBean.setReferenceNumber(REFERENCE);

            verifyBean.verifyByReference();

            assertThat(verifyBean.isTimedOutNoticeShown(), is(false));
        }
    }

    @Nested
    class Reference {

        @Test
        void verifyByReference_showsTheDocumentForTheTypedReference() {
            given(verificationService.verifyByReference(REFERENCE)).willReturn(Optional.of(verification));
            verifyBean.setReferenceNumber(REFERENCE);

            verifyBean.verifyByReference();

            assertThat(verifyBean.getVerification(), is(sameInstance(verification)));
            assertThat(verifyBean.getNotice(), is(nullValue()));
        }

        @Test
        void verifyByReference_withUnknownReference_showsTheReferenceNotFoundNotice() {
            given(verificationService.verifyByReference(REFERENCE)).willReturn(Optional.empty());
            verifyBean.setReferenceNumber(REFERENCE);

            verifyBean.verifyByReference();

            assertThat(verifyBean.getNotice(), is("text of verify.reference.notFound"));
        }

        @Test
        void verifyByReference_afterANotFound_clearsTheNotice() {
            given(verificationService.verifyByReference("unknown")).willReturn(Optional.empty());
            given(verificationService.verifyByReference(REFERENCE)).willReturn(Optional.of(verification));
            verifyBean.setReferenceNumber("unknown");
            verifyBean.verifyByReference();

            verifyBean.setReferenceNumber(REFERENCE);
            verifyBean.verifyByReference();

            assertThat(verifyBean.getNotice(), is(nullValue()));
        }
    }

    @Nested
    class QrImage {

        @Test
        void verifyQrImage_showsTheDocumentTheCodeNames() {
            given(verificationService.verifyByQrImage(IMAGE_BYTES)).willReturn(Optional.of(verification));
            verifyBean.setQrImage(upload(IMAGE_BYTES));

            verifyBean.verifyQrImage();

            assertThat(verifyBean.getVerification(), is(sameInstance(verification)));
            assertThat(verifyBean.getNotice(), is(nullValue()));
        }

        @Test
        void verifyQrImage_withUnknownToken_showsTheQrNotFoundNotice() {
            given(verificationService.verifyByQrImage(IMAGE_BYTES)).willReturn(Optional.empty());
            verifyBean.setQrImage(upload(IMAGE_BYTES));

            verifyBean.verifyQrImage();

            assertThat(verifyBean.getNotice(), is("text of verify.token.notFound"));
        }

        @Test
        void verifyQrImage_showsTheServicesRefusal() {
            given(verificationService.verifyByQrImage(IMAGE_BYTES)).willThrow(BusinessException.qrCodeNotSecureDoc());
            verifyBean.setQrImage(upload(IMAGE_BYTES));

            verifyBean.verifyQrImage();

            assertThat(verifyBean.getVerification(), is(nullValue()));
            assertThat(verifyBean.getNotice(), is("text of verification.qr.not.securedoc"));
        }

        @Test
        void verifyQrImage_dropsTheUploadAfterward() {
            given(verificationService.verifyByQrImage(IMAGE_BYTES)).willReturn(Optional.of(verification));
            verifyBean.setQrImage(upload(IMAGE_BYTES));

            verifyBean.verifyQrImage();

            assertThat(verifyBean.getQrImage(), is(nullValue()));
        }

        @Test
        void verifyQrImage_withoutAFile_asksForOne() {
            verifyBean.verifyQrImage();

            assertThat(verifyBean.getNotice(), is("text of verify.upload.required"));
            then(verificationService).should(never()).verifyByQrImage(any());
        }
    }

    @Nested
    class Upload {

        @Test
        void verifyUpload_showsTheMatchingDocument() {
            final var fileChecked = verification.setFileChecked(true);
            given(verificationService.verifyUpload(PDF_BYTES)).willReturn(Optional.of(fileChecked));
            verifyBean.setPdfFile(upload(PDF_BYTES));

            verifyBean.verifyUpload();

            assertThat(verifyBean.getVerification(), is(sameInstance(fileChecked)));
            assertThat(verifyBean.getNotice(), is(nullValue()));
        }

        @Test
        void verifyUpload_withoutAMatch_showsTheNoMatchNotice() {
            given(verificationService.verifyUpload(PDF_BYTES)).willReturn(Optional.empty());
            verifyBean.setPdfFile(upload(PDF_BYTES));

            verifyBean.verifyUpload();

            assertThat(verifyBean.getVerification(), is(nullValue()));
            assertThat(verifyBean.getNotice(), is("text of verify.upload.noMatch"));
        }

        @Test
        void verifyUpload_showsTheServicesRefusal() {
            given(verificationService.verifyUpload(PDF_BYTES)).willThrow(BusinessException.uploadNotPdf());
            verifyBean.setPdfFile(upload(PDF_BYTES));

            verifyBean.verifyUpload();

            assertThat(verifyBean.getNotice(), is("text of verification.upload.not.pdf"));
        }

        @Test
        void verifyUpload_dropsTheUploadAfterward() {
            given(verificationService.verifyUpload(PDF_BYTES)).willReturn(Optional.empty());
            verifyBean.setPdfFile(upload(PDF_BYTES));

            verifyBean.verifyUpload();

            assertThat(verifyBean.getPdfFile(), is(nullValue()));
        }

        @Test
        void verifyUpload_withoutAFile_asksForOne() {
            verifyBean.verifyUpload();

            assertThat(verifyBean.getNotice(), is("text of verify.upload.required"));
            then(verificationService).should(never()).verifyUpload(any());
        }

        @Test
        void verifyUpload_withAnEmptyFile_asksForOne() {
            verifyBean.setPdfFile(upload(new byte[0]));

            verifyBean.verifyUpload();

            assertThat(verifyBean.getNotice(), is("text of verify.upload.required"));
            then(verificationService).should(never()).verifyUpload(any());
        }

        @Test
        void verifyUpload_acceptsAFileOfExactlyTheLimit() {
            given(verificationService.verifyUpload(any())).willReturn(Optional.empty());
            verifyBean.setPdfFile(sizedUpload(VerifyBean.MAX_UPLOAD_BYTES));

            verifyBean.verifyUpload();

            then(verificationService).should().verifyUpload(any());
        }

        @Test
        void verifyUpload_refusesAFileOneByteOverTheLimit() {
            verifyBean.setPdfFile(sizedUpload(VerifyBean.MAX_UPLOAD_BYTES + 1));

            verifyBean.verifyUpload();

            assertThat(verifyBean.getNotice(), is("text of verify.upload.tooLarge"));
            then(verificationService).should(never()).verifyUpload(any());
        }

        @Test
        void verifyUpload_whenTheFileCantBeRead_saysSo() {
            final var unreadable = mock(UploadedFile.class);
            given(unreadable.getSize()).willReturn(10L);
            given(unreadable.getContent()).willThrow(new IllegalStateException("stream closed"));
            verifyBean.setPdfFile(unreadable);

            verifyBean.verifyUpload();

            assertThat(verifyBean.getNotice(), is("text of verify.upload.readFailed"));
            then(verificationService).should(never()).verifyUpload(any());
        }
    }

    @Nested
    class ResultText {

        @ParameterizedTest
        @CsvSource({
                "VALID, verify.result.valid",
                "TAMPERED, verify.result.tampered",
                "UNSIGNED, verify.result.unsigned",
                "INVALID_SIGNATURE, verify.result.invalid_signature",
                "UNTRUSTED, verify.result.untrusted",
                "REVOKED, verify.result.revoked"
        })
        void lookupLabelAndNote_comeFromTheResultsMessages(Result result, String key) {
            showLookupResult(result);

            assertThat(verifyBean.getResultLabel(), is("text of " + key));
            assertThat(verifyBean.getResultNote(), is("text of " + key + ".note"));
        }

        @ParameterizedTest
        @CsvSource({
                "VALID, verify.result.valid.uploadNote",
                "UNSIGNED, verify.result.unsigned.uploadNote",
                "INVALID_SIGNATURE, verify.result.invalid_signature.note",
                "UNTRUSTED, verify.result.untrusted.note",
                "REVOKED, verify.result.revoked.note"
        })
        void uploadNote_usesTheUploadWordingWhereTheLookupWordingDoesntFit(Result result, String key) {
            showUploadResult(result);

            assertThat(verifyBean.getResultNote(), is("text of " + key));
        }

        @Test
        void labelAndNote_areEmptyBeforeAnyCheck() {
            assertThat(verifyBean.getResultLabel(), is(nullValue()));
            assertThat(verifyBean.getResultNote(), is(nullValue()));
        }

        @ParameterizedTest
        @EnumSource(Result.class)
        void eyeMatch_isNeededForEveryLookupResult(Result result) {
            showLookupResult(result);

            assertThat(verifyBean.isEyeMatchNeeded(), is(true));
        }

        @ParameterizedTest
        @EnumSource(Result.class)
        void eyeMatch_isNotNeededForAnUploadResult(Result result) {
            showUploadResult(result);

            assertThat(verifyBean.isEyeMatchNeeded(), is(false));
        }

        @Test
        void eyeMatch_isNotNeededWithoutAResult() {
            assertThat(verifyBean.isEyeMatchNeeded(), is(false));
        }

        private void showLookupResult(Result result) {
            given(verificationService.verifyByToken(TOKEN)).willReturn(Optional.of(verification.setResult(result)));
            verifyBean.setToken(TOKEN);
            verifyBean.verifyByToken();
        }

        private void showUploadResult(Result result) {
            given(verificationService.verifyUpload(PDF_BYTES))
                    .willReturn(Optional.of(verification.setResult(result).setFileChecked(true)));
            verifyBean.setPdfFile(upload(PDF_BYTES));
            verifyBean.verifyUpload();
        }
    }

    private static UploadedFile upload(byte[] content) {
        final var upload = mock(UploadedFile.class);
        given(upload.getSize()).willReturn((long) content.length);
        given(upload.getContent()).willReturn(content);
        return upload;
    }

    private static UploadedFile sizedUpload(long size) {
        final var upload = mock(UploadedFile.class);
        given(upload.getSize()).willReturn(size);
        given(upload.getContent()).willReturn(new byte[]{'%'});
        return upload;
    }
}
