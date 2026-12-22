package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.PkiStatus;
import com.oppshan.securedoc.service.CertificateManagementService;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.FacesContext;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CertificatesBeanTest {

    @Mock
    private CertificateManagementService certificateManagementService;

    @Mock
    private OrganizationBean organizationBean;

    @Mock
    private I18n i18n;

    @Mock
    private Logger logger;

    @Mock
    private FacesContext facesContext;

    private CertificatesBean bean;
    private MockedStatic<FacesContext> facesContextMock;
    private List<FacesMessage> capturedMessages;
    private UUID organizationId;

    @BeforeEach
    void setUp() {
        organizationId = UUID.randomUUID();
        given(organizationBean.getActiveId()).willReturn(organizationId);
        given(i18n.get(anyString())).willAnswer(invocation -> invocation.getArgument(0));
        given(i18n.get(anyString(), any(Object[].class))).willAnswer(invocation -> invocation.getArgument(0));
        given(certificateManagementService.getStatus(organizationId)).willReturn(new PkiStatus(null, null));

        capturedMessages = new ArrayList<>();
        willAnswer(invocation -> {
            capturedMessages.add(invocation.getArgument(1));
            return null;
        }).given(facesContext).addMessage(any(), any(FacesMessage.class));
        facesContextMock = mockStatic(FacesContext.class);
        facesContextMock.when(FacesContext::getCurrentInstance).thenReturn(facesContext);

        bean = new CertificatesBean(certificateManagementService, organizationBean, i18n, logger);
        bean.init();
    }

    @AfterEach
    void tearDown() {
        facesContextMock.close();
    }

    @Test
    void init_loadsStatusWithEmptyChainBeforeSetUp() {
        assertThat(bean.getStatus().isSetUp(), is(false));
        assertThat(bean.getChain(), is(empty()));
    }

    @Test
    void getChain_listsRootThenIntermediateOnceSetUp() {
        final var root = summary(CertificateType.ROOT, CertificateStatus.VALID);
        final var intermediate = summary(CertificateType.INTERMEDIATE, CertificateStatus.VALID);

        givenStatus(new PkiStatus(root, intermediate));

        assertThat(bean.getChain(), contains(root, intermediate));
    }

    @Test
    void getChain_isEmptyWhenOnlyRootIsConfigured() {
        givenStatus(new PkiStatus(summary(CertificateType.ROOT, CertificateStatus.VALID), null));

        assertThat(bean.getChain(), is(empty()));
    }

    @Test
    void getChain_skipsRootWhenServerCannotSignWithIt() {
        final var intermediate = summary(CertificateType.INTERMEDIATE, CertificateStatus.VALID);

        givenStatus(new PkiStatus(null, intermediate));

        assertThat(bean.getChain(), contains(intermediate));
    }

    @Test
    void setUpSigning_confirmsAndReloads() {
        given(certificateManagementService.getStatus(organizationId))
                .willReturn(new PkiStatus(summary(CertificateType.ROOT, CertificateStatus.VALID),
                        summary(CertificateType.INTERMEDIATE, CertificateStatus.VALID)));

        bean.setUpSigning();

        then(certificateManagementService).should().setUpSigning(organizationId);
        assertSingleMessage(FacesMessage.SEVERITY_INFO, "signing.setup.done");
        assertThat(bean.isSetUp(), is(true));
    }

    @Test
    void setUpSigning_showsBusinessErrorAndReloads() {
        given(certificateManagementService.setUpSigning(organizationId))
                .willThrow(BusinessException.signingRefused(MessageCode.SIGNING_ALREADY_SET_UP,
                        new PkiException(PkiException.Code.ALREADY_SET_UP, "set up")));

        bean.setUpSigning();

        assertSingleMessage(FacesMessage.SEVERITY_ERROR, MessageCode.SIGNING_ALREADY_SET_UP.getValue());
        then(certificateManagementService).should(times(2)).getStatus(organizationId);
    }

    @Test
    void setUpSigning_showsGenericErrorAndReloadsOnUnexpectedFailure() {
        given(certificateManagementService.setUpSigning(organizationId))
                .willThrow(new IllegalStateException("disk full"));

        bean.setUpSigning();

        assertSingleMessage(FacesMessage.SEVERITY_ERROR, "signing.action.failed");
        then(certificateManagementService).should(times(2)).getStatus(organizationId);
    }

    @Test
    void pageFlags_whenRootIsMissing() {
        assertThat(bean.isRootConfigured(), is(false));
        assertThat(bean.isReadyToSetUp(), is(false));
        assertThat(bean.isSetUp(), is(false));
    }

    @Test
    void pageFlags_whenReadyToSetUp() {
        givenStatus(new PkiStatus(summary(CertificateType.ROOT, CertificateStatus.VALID), null));

        assertThat(bean.isRootConfigured(), is(true));
        assertThat(bean.isReadyToSetUp(), is(true));
        assertThat(bean.isSetUp(), is(false));
    }

    @Test
    void pageFlags_whenSetUp() {
        givenStatus(new PkiStatus(summary(CertificateType.ROOT, CertificateStatus.VALID),
                summary(CertificateType.INTERMEDIATE, CertificateStatus.VALID)));

        assertThat(bean.isSetUp(), is(true));
        assertThat(bean.isReadyToSetUp(), is(false));
    }

    @Test
    void pageFlags_whenStatusIsNotLoaded() {
        given(certificateManagementService.getStatus(organizationId)).willReturn(null);
        bean.init();

        assertThat(bean.isRootConfigured(), is(false));
        assertThat(bean.isReadyToSetUp(), is(false));
        assertThat(bean.isSetUp(), is(false));
        assertThat(bean.getChain(), is(empty()));
    }

    @Test
    void labels_lookUpTypeAndStatusKeys() {
        final var certificate = summary(CertificateType.INTERMEDIATE, CertificateStatus.NOT_YET_VALID);

        assertThat(bean.typeLabel(certificate), is("certificates.type.intermediate"));
        assertThat(bean.statusLabel(certificate), is("certificates.status.not_yet_valid"));
    }

    @Test
    void isValid_onlyForValidStatus() {
        assertThat(bean.isValid(summary(CertificateType.ROOT, CertificateStatus.VALID)), is(true));
        assertThat(bean.isValid(summary(CertificateType.ROOT, CertificateStatus.EXPIRED)), is(false));
        assertThat(bean.isValid(summary(CertificateType.ROOT, CertificateStatus.REVOKED)), is(false));
    }

    private void givenStatus(PkiStatus status) {
        given(certificateManagementService.getStatus(organizationId)).willReturn(status);
        bean.init();
    }

    private void assertSingleMessage(FacesMessage.Severity severity, String summary) {
        assertThat(capturedMessages.size(), is(1));
        assertThat(capturedMessages.getFirst().getSeverity(), is(severity));
        assertThat(capturedMessages.getFirst().getSummary(), is(summary));
    }

    private static CertificateSummary summary(CertificateType type, CertificateStatus status) {
        return new CertificateSummary(UUID.randomUUID(), type, "CN=Test", "abc123",
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2031-01-01T00:00:00Z"), status);
    }
}
