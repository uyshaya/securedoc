package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.dto.CompromiseReportCreate;
import com.oppshan.securedoc.dto.DocumentRevocationCreate;
import com.oppshan.securedoc.dto.RevocableDocumentView;
import com.oppshan.securedoc.dto.RevokedCertificateView;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.PkiStatus;
import com.oppshan.securedoc.pki.api.Revocation;
import com.oppshan.securedoc.pki.api.RevocationReason;
import com.oppshan.securedoc.service.CertificateManagementService;
import com.oppshan.securedoc.service.RevocationService;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.ExternalContext;
import jakarta.faces.context.FacesContext;
import jakarta.servlet.http.HttpServletRequest;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CertificatesBeanTest {

    @Mock
    private CertificateManagementService certificateManagementService;

    @Mock
    private RevocationService revocationService;

    @Mock
    private OrganizationBean organizationBean;

    @Mock
    private AdminAuthBean adminAuthBean;

    @Mock
    private I18n i18n;

    @Mock
    private Logger logger;

    @Mock
    private FacesContext facesContext;

    @Mock
    private ExternalContext externalContext;

    @Mock
    private HttpServletRequest httpRequest;

    @Captor
    private ArgumentCaptor<DocumentRevocationCreate> documentRevocationCaptor;

    @Captor
    private ArgumentCaptor<CompromiseReportCreate> compromiseReportCaptor;

    private final UUID ownerId = UUID.randomUUID();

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
        given(facesContext.getExternalContext()).willReturn(externalContext);
        given(externalContext.getRequest()).willReturn(httpRequest);
        given(httpRequest.getRemoteAddr()).willReturn("203.0.113.7");
        given(adminAuthBean.getAuthenticatedId()).willReturn(ownerId);
        given(adminAuthBean.getRole()).willReturn(Staff.Role.OWNER);

        bean = new CertificatesBean(certificateManagementService, revocationService, organizationBean, adminAuthBean,
                i18n, logger);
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

    @Test
    void statusLabel_namesARetiredCertificate() {
        assertThat(bean.statusLabel(summary(CertificateType.INTERMEDIATE, CertificateStatus.RETIRED)),
                is("certificates.status.retired"));
    }

    @Test
    void earlierIssuingCertificates_leaveOutTheCurrentOneAndRevokedOnesNewestFirst() {
        final var current = summary(CertificateType.INTERMEDIATE, CertificateStatus.VALID);
        final var retired = retiredSummary(Instant.parse("2030-11-02T08:15:30Z"));
        final var revoked = new CertificateSummary(UUID.randomUUID(), CertificateType.INTERMEDIATE, "CN=Revoked",
                "03", Instant.parse("2021-01-01T00:00:00Z"), Instant.parse("2026-01-01T00:00:00Z"),
                CertificateStatus.REVOKED, null, null,
                new Revocation(Instant.parse("2023-01-01T00:00:00Z"), RevocationReason.KEY_COMPROMISE,
                        Instant.parse("2022-12-31T00:00:00Z")));
        final var expired = summary(CertificateType.INTERMEDIATE, CertificateStatus.EXPIRED);
        given(certificateManagementService.getIntermediates(organizationId))
                .willReturn(List.of(current, retired, revoked, expired));

        givenStatus(new PkiStatus(summary(CertificateType.ROOT, CertificateStatus.VALID), current));

        assertThat(bean.getEarlierIssuingCertificates(), contains(retired, expired));
    }

    @Test
    void earlierIssuingCertificates_beforeSetUp_listEveryUnrevokedOne() {
        final var expired = summary(CertificateType.INTERMEDIATE, CertificateStatus.EXPIRED);
        given(certificateManagementService.getIntermediates(organizationId)).willReturn(List.of(expired));

        givenStatus(new PkiStatus(summary(CertificateType.ROOT, CertificateStatus.VALID), null));

        assertThat(bean.getEarlierIssuingCertificates(), contains(expired));
    }

    @Test
    void earlierIssuingCertificates_areEmptyWithoutAnyIntermediate() {
        assertThat(bean.getEarlierIssuingCertificates(), is(empty()));
    }

    @Test
    void hasExpired_onlyOnceTheValidityHasEnded() {
        final var ended = new CertificateSummary(UUID.randomUUID(), CertificateType.INTERMEDIATE, "CN=Ended", "04",
                Instant.parse("2020-01-01T00:00:00Z"), Instant.now().minusSeconds(5), CertificateStatus.RETIRED);
        final var running = new CertificateSummary(UUID.randomUUID(), CertificateType.INTERMEDIATE, "CN=Running",
                "05", Instant.parse("2020-01-01T00:00:00Z"), Instant.now().plusSeconds(60),
                CertificateStatus.RETIRED);

        assertThat(bean.hasExpired(ended), is(true));
        assertThat(bean.hasExpired(running), is(false));
    }

    private static CertificateSummary retiredSummary(Instant retiredAt) {
        return new CertificateSummary(UUID.randomUUID(), CertificateType.INTERMEDIATE, "CN=Retired", "02",
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2031-01-01T00:00:00Z"),
                CertificateStatus.RETIRED, null, null, null, retiredAt);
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

    @Test
    void init_splitsRevokedDocumentsFromRevokedIssuingCertificates() {
        final var newerDocument = new RevokedCertificateView().setCertificateId(UUID.randomUUID())
                .setDocumentReference("ref-2").setReason(RevocationReason.PRIVILEGE_WITHDRAWN);
        final var issuing = new RevokedCertificateView().setCertificateId(UUID.randomUUID())
                .setReason(RevocationReason.KEY_COMPROMISE);
        final var olderDocument = new RevokedCertificateView().setCertificateId(UUID.randomUUID())
                .setDocumentReference("ref-1").setReason(RevocationReason.PRIVILEGE_WITHDRAWN);
        given(revocationService.revokedCertificates(organizationId))
                .willReturn(List.of(newerDocument, issuing, olderDocument));

        bean.init();

        assertThat(bean.getRevokedDocuments(), contains(newerDocument, olderDocument));
        assertThat(bean.getRevokedIssuingCertificates(), contains(issuing));
    }

    @Test
    void revokedLists_areEmptyWhenNothingIsRevoked() {
        assertThat(bean.getRevokedDocuments(), is(empty()));
        assertThat(bean.getRevokedIssuingCertificates(), is(empty()));
    }

    @Test
    void findDocument_showsTheDocumentWithoutAMessage() {
        final var document = foundDocument(false);
        given(revocationService.findDocument(organizationId, "ref-1")).willReturn(document);
        bean.setReferenceNumber("ref-1");

        bean.findDocument();

        assertThat(bean.getFoundDocument(), is(sameInstance(document)));
        assertThat(bean.isDocumentFound(), is(true));
        assertThat(bean.isDocumentRevocable(), is(true));
        assertThat(capturedMessages, is(empty()));
    }

    @Test
    void findDocument_showsTheRefusalAndClearsTheEarlierResult() {
        givenFound(foundDocument(false));
        given(revocationService.findDocument(organizationId, "unknown"))
                .willThrow(BusinessException.revocationDocumentNotFound("unknown"));
        bean.setReferenceNumber("unknown");

        bean.findDocument();

        assertSingleMessage(FacesMessage.SEVERITY_ERROR, MessageCode.REVOCATION_DOCUMENT_NOT_FOUND.getValue());
        assertThat(bean.isDocumentFound(), is(false));
    }

    @Test
    void isDocumentRevocable_isFalseForARevokedDocument() {
        givenFound(foundDocument(true));

        assertThat(bean.isDocumentFound(), is(true));
        assertThat(bean.isDocumentRevocable(), is(false));
    }

    @Test
    void isDocumentRevocable_isFalseWithoutADocument() {
        assertThat(bean.isDocumentRevocable(), is(false));
    }

    @Test
    void revokeDocument_withoutAFoundDocument_doesNothing() {
        bean.revokeDocument();

        then(revocationService).should(never()).revokeDocument(any());
        assertThat(capturedMessages, is(empty()));
    }

    @Test
    void revokeDocument_sendsTheOwnerAndAddressAndShowsTheRevokedDocument() {
        givenFound(foundDocument(false));
        final var revoked = foundDocument(true);
        given(revocationService.revokeDocument(any())).willReturn(revoked);
        bean.setRevokeNote("Issued in error");

        bean.revokeDocument();

        then(revocationService).should().revokeDocument(documentRevocationCaptor.capture());
        final var documentRevocation = documentRevocationCaptor.getValue();
        assertThat(documentRevocation.getOrganizationId(), is(organizationId));
        assertThat(documentRevocation.getReferenceNumber(), is("ref-1"));
        assertThat(documentRevocation.getNote(), is("Issued in error"));
        assertThat(documentRevocation.getActorId(), is(ownerId));
        assertThat(documentRevocation.getActorRole(), is(Staff.Role.OWNER));
        assertThat(documentRevocation.getIpAddress(), is("203.0.113.7"));
        assertSingleMessage(FacesMessage.SEVERITY_INFO, "certificates.revoke.done");
        assertThat(bean.getFoundDocument(), is(sameInstance(revoked)));
        assertThat(bean.getRevokeNote(), is(nullValue()));
        then(revocationService).should(times(3)).revokedCertificates(organizationId);
    }

    @Test
    void revokeDocument_showsTheRefusalAndKeepsTheNote() {
        givenFound(foundDocument(false));
        given(revocationService.revokeDocument(any())).willThrow(BusinessException.revocationRefused(
                MessageCode.REVOCATION_ALREADY_REVOKED, new IllegalStateException("revoked")));
        bean.setRevokeNote("Issued in error");

        bean.revokeDocument();

        assertSingleMessage(FacesMessage.SEVERITY_ERROR, MessageCode.REVOCATION_ALREADY_REVOKED.getValue());
        assertThat(bean.getRevokeNote(), is("Issued in error"));
    }

    @Test
    void revokeDocument_showsTheGenericErrorOnAnUnexpectedFailure() {
        givenFound(foundDocument(false));
        given(revocationService.revokeDocument(any())).willThrow(new IllegalStateException("database down"));

        bean.revokeDocument();

        assertSingleMessage(FacesMessage.SEVERITY_ERROR, "signing.action.failed");
    }

    @Test
    void revokeDocument_leavesTheAddressOutWhenTheRequestIsNotHttp() {
        givenFound(foundDocument(false));
        given(externalContext.getRequest()).willReturn(new Object());

        bean.revokeDocument();

        then(revocationService).should().revokeDocument(documentRevocationCaptor.capture());
        assertThat(documentRevocationCaptor.getValue().getIpAddress(), is(nullValue()));
    }

    @Test
    void clearDocument_resetsTheSearch() {
        givenFound(foundDocument(false));
        bean.setRevokeNote("note");

        bean.clearDocument();

        assertThat(bean.getReferenceNumber(), is(nullValue()));
        assertThat(bean.getFoundDocument(), is(nullValue()));
        assertThat(bean.getRevokeNote(), is(nullValue()));
    }

    @Test
    void reportCompromise_withoutATime_asksForOneAndRevokesNothing() {
        bean.reportCompromise();

        assertSingleMessage(FacesMessage.SEVERITY_ERROR, "certificates.compromise.time.required");
        then(revocationService).should(never()).reportCompromise(any());
    }

    @Test
    void reportCompromise_readsTheTimeAsPhilippineTime() {
        bean.setCompromisedSince(LocalDateTime.parse("2026-12-01T16:00"));
        bean.setCompromiseNote("Laptop stolen");

        bean.reportCompromise();

        then(revocationService).should().reportCompromise(compromiseReportCaptor.capture());
        final var compromiseReport = compromiseReportCaptor.getValue();
        assertThat(compromiseReport.getCompromisedAt(), is(Instant.parse("2026-12-01T08:00:00Z")));
        assertThat(compromiseReport.getOrganizationId(), is(organizationId));
        assertThat(compromiseReport.getNote(), is("Laptop stolen"));
        assertThat(compromiseReport.getActorId(), is(ownerId));
        assertThat(compromiseReport.getActorRole(), is(Staff.Role.OWNER));
        assertThat(compromiseReport.getIpAddress(), is("203.0.113.7"));
        assertSingleMessage(FacesMessage.SEVERITY_INFO, "certificates.compromise.done");
        assertThat(bean.getCompromisedSince(), is(nullValue()));
        assertThat(bean.getCompromiseNote(), is(nullValue()));
        then(certificateManagementService).should(times(2)).getStatus(organizationId);
    }

    @Test
    void reportCompromise_showsTheRefusalAndKeepsTheInput() {
        given(revocationService.reportCompromise(any())).willThrow(BusinessException.revocationRefused(
                MessageCode.REVOCATION_INVALID_COMPROMISE_TIME, new IllegalStateException("future")));
        bean.setCompromisedSince(LocalDateTime.parse("2099-01-01T00:00"));
        bean.setCompromiseNote("note");

        bean.reportCompromise();

        assertSingleMessage(FacesMessage.SEVERITY_ERROR, MessageCode.REVOCATION_INVALID_COMPROMISE_TIME.getValue());
        assertThat(bean.getCompromisedSince(), is(LocalDateTime.parse("2099-01-01T00:00")));
        assertThat(bean.getCompromiseNote(), is("note"));
    }

    @Test
    void reasonLabel_looksUpTheReasonKey() {
        final var revoked = new RevokedCertificateView().setReason(RevocationReason.KEY_COMPROMISE);

        assertThat(bean.reasonLabel(revoked), is("certificates.reason.key_compromise"));
    }

    @Test
    void maxNoteLength_matchesTheService() {
        assertThat(bean.getMaxNoteLength(), is(RevocationService.MAX_NOTE_LENGTH));
    }

    private void givenFound(RevocableDocumentView document) {
        given(revocationService.findDocument(organizationId, "ref-1")).willReturn(document);
        bean.setReferenceNumber("ref-1");
        bean.findDocument();
        capturedMessages.clear();
    }

    private static RevocableDocumentView foundDocument(boolean revoked) {
        return new RevocableDocumentView("ref-1", "Barangay Clearance", "Juan", null, "Dela Cruz",
                Instant.parse("2026-12-10T01:00:00Z"), UUID.randomUUID())
                .setApproverName("Ana Reyes")
                .setRevoked(revoked);
    }
}
