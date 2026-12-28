package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.service.VerificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VerifyBeanTest {

    private static final String TOKEN = "3f1c9a52-6b7e-4d18-9a0f-2c5e8d7b1a46";
    private static final String REFERENCE = "550e8400-e29b-41d4-a716-446655440000";

    @Mock
    private VerificationService verificationService;

    @Mock
    private I18n i18n;

    private VerifyBean verifyBean;
    private DocumentVerificationView verification;

    @BeforeEach
    void setUp() {
        verifyBean = new VerifyBean(verificationService, i18n);
        verification = new DocumentVerificationView().setReferenceNumber(REFERENCE).setResult(Result.VALID);
        given(i18n.get(anyString())).willAnswer(invocation -> "text of " + invocation.getArgument(0));
    }

    @Test
    void verifyByToken_showsTheDocumentTheQrCodeNames() {
        given(verificationService.verifyByToken(TOKEN)).willReturn(Optional.of(verification));
        verifyBean.setToken(TOKEN);

        verifyBean.verifyByToken();

        assertThat(verifyBean.getVerification(), is(sameInstance(verification)));
        assertThat(verifyBean.isNotFound(), is(false));
    }

    @Test
    void verifyByToken_withUnknownToken_showsNotFound() {
        given(verificationService.verifyByToken(TOKEN)).willReturn(Optional.empty());
        verifyBean.setToken(TOKEN);

        verifyBean.verifyByToken();

        assertThat(verifyBean.getVerification(), is(nullValue()));
        assertThat(verifyBean.isNotFound(), is(true));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "  ")
    void verifyByToken_withoutToken_justShowsTheForm(String token) {
        verifyBean.setToken(token);

        verifyBean.verifyByToken();

        then(verificationService).should(never()).verifyByToken(any());
        assertThat(verifyBean.isNotFound(), is(false));
        assertThat(verifyBean.getVerification(), is(nullValue()));
    }

    @Test
    void verifyByReference_showsTheDocumentForTheTypedReference() {
        given(verificationService.verifyByReference(REFERENCE)).willReturn(Optional.of(verification));
        verifyBean.setReferenceNumber(REFERENCE);

        verifyBean.verifyByReference();

        assertThat(verifyBean.getVerification(), is(sameInstance(verification)));
        assertThat(verifyBean.isNotFound(), is(false));
    }

    @Test
    void verifyByReference_withUnknownReference_showsNotFound() {
        given(verificationService.verifyByReference(REFERENCE)).willReturn(Optional.empty());
        verifyBean.setReferenceNumber(REFERENCE);

        verifyBean.verifyByReference();

        assertThat(verifyBean.isNotFound(), is(true));
    }

    @Test
    void verifyByReference_afterANotFound_clearsTheNotice() {
        given(verificationService.verifyByReference("unknown")).willReturn(Optional.empty());
        given(verificationService.verifyByReference(REFERENCE)).willReturn(Optional.of(verification));
        verifyBean.setReferenceNumber("unknown");
        verifyBean.verifyByReference();

        verifyBean.setReferenceNumber(REFERENCE);
        verifyBean.verifyByReference();

        assertThat(verifyBean.isNotFound(), is(false));
    }

    @ParameterizedTest
    @CsvSource({
            "VALID, verify.result.valid",
            "TAMPERED, verify.result.tampered",
            "UNSIGNED, verify.result.unsigned",
            "INVALID_SIGNATURE, verify.result.invalid_signature",
            "UNTRUSTED, verify.result.untrusted",
            "REVOKED, verify.result.revoked"
    })
    void resultLabelAndNote_comeFromTheResultsMessages(Result result, String key) {
        showResult(result);

        assertThat(verifyBean.getResultLabel(), is("text of " + key));
        assertThat(verifyBean.getResultNote(), is("text of " + key + ".note"));
    }

    @Test
    void resultLabelAndNote_areEmptyBeforeAnyCheck() {
        assertThat(verifyBean.getResultLabel(), is(nullValue()));
        assertThat(verifyBean.getResultNote(), is(nullValue()));
    }

    private void showResult(Result result) {
        given(verificationService.verifyByToken(TOKEN)).willReturn(Optional.of(verification.setResult(result)));
        verifyBean.setToken(TOKEN);
        verifyBean.verifyByToken();
    }
}
