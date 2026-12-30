package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.AuditLogCreate;
import com.oppshan.securedoc.dto.CompromiseReportCreate;
import com.oppshan.securedoc.dto.DocumentRevocationCreate;
import com.oppshan.securedoc.dto.RevocableDocumentView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.AuditLog;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.PkiStatus;
import com.oppshan.securedoc.pki.api.Revocation;
import com.oppshan.securedoc.pki.api.RevocationReason;
import com.oppshan.securedoc.pki.api.RevokeRequest;
import com.oppshan.securedoc.repository.AuditLogRepository;
import com.oppshan.securedoc.repository.DocumentRepository;
import com.oppshan.securedoc.repository.StaffRepository;
import jakarta.annotation.Nullable;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;

/**
 * Rules of {@link RevocationService} with the pki module, repositories and
 * audit log mocked.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RevocationServiceTest {

    private static final String REFERENCE = "3f2c9a1e-0000-4000-8000-000000000001";
    private static final String IP_ADDRESS = "203.0.113.7";

    @Mock
    private PkiAdministration pkiAdministration;

    @Mock
    private DocumentRepository documentRepository;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private AuditLogRepository auditLogRepository;

    @Mock
    private StaffRepository staffRepository;

    @Mock
    private Logger logger;

    @Captor
    private ArgumentCaptor<RevokeRequest> revokeRequestCaptor;

    @Captor
    private ArgumentCaptor<AuditLogCreate> auditLogCaptor;

    private RevocationService revocationService;
    private UUID organizationId;
    private UUID ownerId;
    private UUID leafId;

    @BeforeEach
    void setUp() {
        revocationService = new RevocationService(pkiAdministration, documentRepository, auditLogService,
                auditLogRepository, staffRepository, logger);
        organizationId = UUID.randomUUID();
        ownerId = UUID.randomUUID();
        leafId = UUID.randomUUID();
        given(documentRepository.findRevocableByReferenceNumberAndOrganizationId(anyString(), any()))
                .willReturn(Optional.empty());
        given(documentRepository.findRevocableByReferenceNumberAndOrganizationId(REFERENCE, organizationId))
                .willAnswer(invocation -> Optional.of(document(leafId)));
        given(pkiAdministration.certificate(organizationId, leafId)).willReturn(Optional.of(leaf(null)));
        given(pkiAdministration.revoke(any())).willAnswer(invocation -> {
            final RevokeRequest revokeRequest = invocation.getArgument(0);
            final var revocation = new Revocation(revokeRequest.revokedAt(), revokeRequest.reason(),
                    revokeRequest.compromisedAt());
            return revokeRequest.reason() == RevocationReason.KEY_COMPROMISE
                    ? intermediate(revokeRequest.certificateId(), revocation)
                    : leaf(revocation);
        });
    }

    @Nested
    class FindDocument {

        @Test
        void findDocument_showsTheDocumentWithItsApproverAndStatus() {
            final var found = revocationService.findDocument(organizationId, REFERENCE);

            assertThat(found.getReferenceNumber(), is(REFERENCE));
            assertThat(found.getApproverName(), is("Ana Reyes"));
            assertThat(found.isRevoked(), is(false));
            assertThat(found.getRevokedAt(), is(nullValue()));
        }

        @Test
        void findDocument_showsARevokedLeafAsRevoked() {
            final var revokedAt = Instant.parse("2026-12-20T03:00:00Z");
            given(pkiAdministration.certificate(organizationId, leafId)).willReturn(Optional.of(
                    leaf(new Revocation(revokedAt, RevocationReason.PRIVILEGE_WITHDRAWN, null))));

            final var found = revocationService.findDocument(organizationId, REFERENCE);

            assertThat(found.isRevoked(), is(true));
            assertThat(found.getRevokedAt(), is(revokedAt));
        }

        @Test
        void findDocument_acceptsTheReferenceInUppercaseWithSpaces() {
            final var found = revocationService.findDocument(organizationId, "  " + REFERENCE.toUpperCase() + " ");

            assertThat(found.getReferenceNumber(), is(REFERENCE));
        }

        @Test
        void findDocument_showsTheDocumentWithoutApproverWhenTheLeafIsNotOnRecord() {
            given(pkiAdministration.certificate(organizationId, leafId)).willReturn(Optional.empty());

            final var found = revocationService.findDocument(organizationId, REFERENCE);

            assertThat(found.getApproverName(), is(nullValue()));
            assertThat(found.isRevoked(), is(false));
        }

        @Test
        void findDocument_refusesABlankReference() {
            assertRefused(() -> revocationService.findDocument(organizationId, "   "),
                    MessageCode.REVOCATION_REFERENCE_REQUIRED);
        }

        @Test
        void findDocument_refusesANullReference() {
            assertRefused(() -> revocationService.findDocument(organizationId, null),
                    MessageCode.REVOCATION_REFERENCE_REQUIRED);
        }

        @Test
        void findDocument_refusesAnUnknownReference() {
            final var exception = assertRefused(() -> revocationService.findDocument(organizationId, "NOPE"),
                    MessageCode.REVOCATION_DOCUMENT_NOT_FOUND);

            assertThat(exception.getArguments()[0], is("nope"));
        }

        @Test
        void findDocument_refusesAnotherOrganizationsDocumentAsNotFound() {
            assertRefused(() -> revocationService.findDocument(UUID.randomUUID(), REFERENCE),
                    MessageCode.REVOCATION_DOCUMENT_NOT_FOUND);
        }

        @Test
        void findDocument_refusesADocumentIssuedBeforeSigning() {
            givenDocumentWithoutLeaf();

            assertRefused(() -> revocationService.findDocument(organizationId, REFERENCE),
                    MessageCode.REVOCATION_DOCUMENT_UNSIGNED);
        }
    }

    @Nested
    class RevokeDocument {

        @Test
        void revokeDocument_withdrawsTheDocumentsLeafAndReturnsItRevoked() {
            final var revoked = revocationService.revokeDocument(documentRevocation("Issued to the wrong person"));

            then(pkiAdministration).should().revoke(revokeRequestCaptor.capture());
            final var revokeRequest = revokeRequestCaptor.getValue();
            assertThat(revokeRequest.organizationId(), is(organizationId));
            assertThat(revokeRequest.certificateId(), is(leafId));
            assertThat(revokeRequest.reason(), is(RevocationReason.PRIVILEGE_WITHDRAWN));
            assertThat(revokeRequest.compromisedAt(), is(nullValue()));
            assertThat(revokeRequest.revokedAt(), is(revokeRequest.revokedAt().truncatedTo(ChronoUnit.SECONDS)));
            assertThat(revoked.isRevoked(), is(true));
            assertThat(revoked.getRevokedAt(), is(revokeRequest.revokedAt()));
        }

        @Test
        void revokeDocument_recordsWhoRevokedWhatAndWhy() {
            revocationService.revokeDocument(documentRevocation("  Issued to the wrong person  "));

            final var auditLog = recordedAuditLog();
            assertThat(auditLog.getOrganizationId(), is(organizationId));
            assertThat(auditLog.getActorId(), is(ownerId));
            assertThat(auditLog.getActorRole(), is(AuditLog.ActorRole.OWNER));
            assertThat(auditLog.getIpAddress(), is(IP_ADDRESS));
            assertThat(auditLog.getAction(), is(AuditLog.ACTION_CERTIFICATE_REVOKED));
            assertThat(auditLog.getEntityType(), is(AuditLog.ENTITY_TYPE_CERTIFICATE));
            assertThat(auditLog.getEntityId(), is(leafId));
            assertThat(auditLog.getDetails(), is("reason=PRIVILEGE_WITHDRAWN; reference=" + REFERENCE
                    + "; note=Issued to the wrong person"));
        }

        @Test
        void revokeDocument_leavesTheNoteOutWhenBlank() {
            revocationService.revokeDocument(documentRevocation("   "));

            assertThat(recordedAuditLog().getDetails(), is("reason=PRIVILEGE_WITHDRAWN; reference=" + REFERENCE));
        }

        @Test
        void revokeDocument_acceptsANoteOfExactlyTheLimit() {
            revocationService.revokeDocument(documentRevocation("n".repeat(RevocationService.MAX_NOTE_LENGTH)));

            assertThat(recordedAuditLog().getDetails(), containsString("note=" + "n".repeat(300)));
        }

        @Test
        void revokeDocument_refusesANoteOneCharacterOverTheLimitAndRevokesNothing() {
            final var exception = assertRefused(() -> revocationService.revokeDocument(
                    documentRevocation("n".repeat(RevocationService.MAX_NOTE_LENGTH + 1))),
                    MessageCode.REVOCATION_NOTE_TOO_LONG);

            assertThat(exception.getArguments()[0], is(300));
            assertNothingRevoked();
        }

        @Test
        void revokeDocument_refusesAnUnknownReferenceAndRevokesNothing() {
            assertRefused(() -> revocationService.revokeDocument(documentRevocation(null).setReferenceNumber("nope")),
                    MessageCode.REVOCATION_DOCUMENT_NOT_FOUND);
            assertNothingRevoked();
        }

        @Test
        void revokeDocument_refusesADocumentIssuedBeforeSigningAndRevokesNothing() {
            givenDocumentWithoutLeaf();

            assertRefused(() -> revocationService.revokeDocument(documentRevocation(null)),
                    MessageCode.REVOCATION_DOCUMENT_UNSIGNED);
            assertNothingRevoked();
        }

        @Test
        void revokeDocument_reportsAnAlreadyRevokedDocumentAndRecordsNothing() {
            givenPkiRefuses(PkiException.Code.ALREADY_REVOKED);

            assertRefused(() -> revocationService.revokeDocument(documentRevocation(null)),
                    MessageCode.REVOCATION_ALREADY_REVOKED);
            then(auditLogService).should(never()).record(any());
        }

        @Test
        void revokeDocument_reportsALeafMissingFromThePkiAsNotFound() {
            givenPkiRefuses(PkiException.Code.UNKNOWN_CERTIFICATE);

            assertRefused(() -> revocationService.revokeDocument(documentRevocation(null)),
                    MessageCode.REVOCATION_DOCUMENT_NOT_FOUND);
            then(auditLogService).should(never()).record(any());
        }

        @Test
        void revokeDocument_letsAnUnexpectedPkiRefusalThrough() {
            final var refusal = new PkiException(PkiException.Code.REASON_NOT_ALLOWED, "bug");
            willThrow(refusal).given(pkiAdministration).revoke(any());

            final var thrown = assertThrows(PkiException.class,
                    () -> revocationService.revokeDocument(documentRevocation(null)));

            assertThat(thrown, is(sameInstance(refusal)));
        }

        @Test
        void revokeDocument_keepsTheRevocationWhenTheAuditEntryFails() {
            final var auditFailure = new IllegalStateException("audit_log unavailable");
            willThrow(auditFailure).given(auditLogService).record(any());

            final var revoked = revocationService.revokeDocument(documentRevocation(null));

            assertThat(revoked.isRevoked(), is(true));
            then(logger).should().errorf(eq(auditFailure), anyString(), eq(leafId), eq(organizationId));
        }
    }

    @Nested
    class ReportCompromise {

        private final UUID intermediateId = UUID.randomUUID();
        private final Instant compromisedAt = Instant.parse("2026-12-01T08:00:00Z");

        @BeforeEach
        void givenSetUp() {
            given(pkiAdministration.status(organizationId)).willReturn(new PkiStatus(null,
                    intermediate(intermediateId, null)));
        }

        @Test
        void reportCompromise_revokesTheIntermediateFromTheCompromiseTime() {
            final var revoked = revocationService.reportCompromise(compromiseReport(compromisedAt, null));

            then(pkiAdministration).should().revoke(revokeRequestCaptor.capture());
            final var revokeRequest = revokeRequestCaptor.getValue();
            assertThat(revokeRequest.certificateId(), is(intermediateId));
            assertThat(revokeRequest.reason(), is(RevocationReason.KEY_COMPROMISE));
            assertThat(revokeRequest.compromisedAt(), is(compromisedAt));
            assertThat(revoked.revocation().compromisedAt(), is(compromisedAt));
        }

        @Test
        void reportCompromise_recordsWhoReportedItAndSinceWhen() {
            revocationService.reportCompromise(compromiseReport(compromisedAt, "Laptop stolen"));

            final var auditLog = recordedAuditLog();
            assertThat(auditLog.getEntityId(), is(intermediateId));
            assertThat(auditLog.getActorId(), is(ownerId));
            assertThat(auditLog.getActorRole(), is(AuditLog.ActorRole.OWNER));
            assertThat(auditLog.getDetails(), is("reason=KEY_COMPROMISE; compromisedAt=2026-12-01T08:00:00Z"
                    + "; note=Laptop stolen"));
        }

        @Test
        void reportCompromise_refusesWhenSigningIsNotSetUp() {
            given(pkiAdministration.status(organizationId)).willReturn(new PkiStatus(null, null));

            assertRefused(() -> revocationService.reportCompromise(compromiseReport(compromisedAt, null)),
                    MessageCode.REVOCATION_NOT_SET_UP);
            assertNothingRevoked();
        }

        @Test
        void reportCompromise_reportsAnInvalidCompromiseTime() {
            givenPkiRefuses(PkiException.Code.INVALID_COMPROMISE_TIME);

            assertRefused(() -> revocationService.reportCompromise(compromiseReport(null, null)),
                    MessageCode.REVOCATION_INVALID_COMPROMISE_TIME);
            then(auditLogService).should(never()).record(any());
        }

        @Test
        void reportCompromise_reportsAnAlreadyRevokedIntermediate() {
            givenPkiRefuses(PkiException.Code.ALREADY_REVOKED);

            assertRefused(() -> revocationService.reportCompromise(compromiseReport(compromisedAt, null)),
                    MessageCode.REVOCATION_ALREADY_REVOKED);
        }

        @Test
        void reportCompromise_refusesANoteOverTheLimitAndRevokesNothing() {
            assertRefused(() -> revocationService.reportCompromise(compromiseReport(compromisedAt,
                    "n".repeat(RevocationService.MAX_NOTE_LENGTH + 1))), MessageCode.REVOCATION_NOTE_TOO_LONG);
            assertNothingRevoked();
        }

        @Test
        void reportCompromise_keepsTheRevocationWhenTheAuditEntryFails() {
            willThrow(new IllegalStateException("audit_log unavailable")).given(auditLogService).record(any());

            final var revoked = revocationService.reportCompromise(compromiseReport(compromisedAt, null));

            assertThat(revoked.revocation(), is(not(nullValue())));
            then(logger).should().errorf(any(Throwable.class), anyString(), eq(intermediateId), eq(organizationId));
        }
    }

    @Nested
    class RevokedCertificates {

        private final Instant revokedAt = Instant.parse("2026-12-20T03:00:00Z");

        @Test
        void revokedCertificates_listsEachWithWhoRevokedIt() {
            final var intermediateId = UUID.randomUUID();
            final var otherOwnerId = UUID.randomUUID();
            given(pkiAdministration.revokedCertificates(organizationId)).willReturn(List.of(
                    leaf(new Revocation(revokedAt, RevocationReason.PRIVILEGE_WITHDRAWN, null)),
                    intermediate(intermediateId, new Revocation(revokedAt.minusSeconds(60),
                            RevocationReason.KEY_COMPROMISE, revokedAt.minusSeconds(3600)))));
            given(auditLogRepository.listByOrganizationIdAndAction(organizationId,
                    AuditLog.ACTION_CERTIFICATE_REVOKED)).willReturn(List.of(
                    revocationEntry(leafId, ownerId), revocationEntry(intermediateId, otherOwnerId)));
            givenStaff(ownerId, "Maria", "Santos");
            givenStaff(otherOwnerId, "Jose", "Rizal");

            final var revoked = revocationService.revokedCertificates(organizationId);

            assertThat(revoked.stream().map(row -> row.getRevokedBy()).toList(),
                    contains("Maria Santos", "Jose Rizal"));
            assertThat(revoked.get(0).getDocumentReference(), is(REFERENCE));
            assertThat(revoked.get(0).isIssuingCertificate(), is(false));
            assertThat(revoked.get(0).getReason(), is(RevocationReason.PRIVILEGE_WITHDRAWN));
            assertThat(revoked.get(1).isIssuingCertificate(), is(true));
            assertThat(revoked.get(1).getCompromisedAt(), is(revokedAt.minusSeconds(3600)));
        }

        @Test
        void revokedCertificates_usesTheNewestEntryPerCertificate() {
            final var newerOwnerId = UUID.randomUUID();
            given(pkiAdministration.revokedCertificates(organizationId)).willReturn(List.of(
                    leaf(new Revocation(revokedAt, RevocationReason.PRIVILEGE_WITHDRAWN, null))));
            given(auditLogRepository.listByOrganizationIdAndAction(organizationId,
                    AuditLog.ACTION_CERTIFICATE_REVOKED)).willReturn(List.of(
                    revocationEntry(leafId, newerOwnerId), revocationEntry(leafId, ownerId)));
            givenStaff(newerOwnerId, "Newer", "Owner");
            givenStaff(ownerId, "Older", "Owner");

            assertThat(revocationService.revokedCertificates(organizationId).get(0).getRevokedBy(),
                    is("Newer Owner"));
        }

        @Test
        void revokedCertificates_leavesRevokedByEmptyWithoutAnAuditEntry() {
            given(pkiAdministration.revokedCertificates(organizationId)).willReturn(List.of(
                    leaf(new Revocation(revokedAt, RevocationReason.PRIVILEGE_WITHDRAWN, null))));
            given(auditLogRepository.listByOrganizationIdAndAction(organizationId,
                    AuditLog.ACTION_CERTIFICATE_REVOKED)).willReturn(List.of(
                    revocationEntry(leafId, ownerId).setEntityType("document"),
                    revocationEntry(leafId, null)));

            assertThat(revocationService.revokedCertificates(organizationId).get(0).getRevokedBy(),
                    is(nullValue()));
        }

        @Test
        void revokedCertificates_leavesRevokedByEmptyForStaffNoLongerOnRecord() {
            given(pkiAdministration.revokedCertificates(organizationId)).willReturn(List.of(
                    leaf(new Revocation(revokedAt, RevocationReason.PRIVILEGE_WITHDRAWN, null))));
            given(auditLogRepository.listByOrganizationIdAndAction(organizationId,
                    AuditLog.ACTION_CERTIFICATE_REVOKED)).willReturn(List.of(revocationEntry(leafId, ownerId)));
            given(staffRepository.findById(ownerId)).willReturn(Optional.empty());

            assertThat(revocationService.revokedCertificates(organizationId).get(0).getRevokedBy(),
                    is(nullValue()));
        }

        @Test
        void revokedCertificates_skipsASummaryWithoutRevocation() {
            given(pkiAdministration.revokedCertificates(organizationId)).willReturn(List.of(leaf(null)));

            assertThat(revocationService.revokedCertificates(organizationId).isEmpty(), is(true));
        }
    }

    private DocumentRevocationCreate documentRevocation(@Nullable String note) {
        return new DocumentRevocationCreate()
                .setOrganizationId(organizationId)
                .setReferenceNumber(REFERENCE)
                .setNote(note)
                .setActorId(ownerId)
                .setActorRole(Staff.Role.OWNER)
                .setIpAddress(IP_ADDRESS);
    }

    private CompromiseReportCreate compromiseReport(@Nullable Instant compromisedAt, @Nullable String note) {
        return new CompromiseReportCreate()
                .setOrganizationId(organizationId)
                .setCompromisedAt(compromisedAt)
                .setNote(note)
                .setActorId(ownerId)
                .setActorRole(Staff.Role.OWNER)
                .setIpAddress(IP_ADDRESS);
    }

    private static RevocableDocumentView document(@Nullable UUID certificateId) {
        return new RevocableDocumentView(REFERENCE, "Barangay Clearance", "Juan", null, "Dela Cruz",
                Instant.parse("2026-12-10T01:00:00Z"), certificateId);
    }

    private void givenDocumentWithoutLeaf() {
        given(documentRepository.findRevocableByReferenceNumberAndOrganizationId(REFERENCE, organizationId))
                .willReturn(Optional.of(document(null)));
    }

    private CertificateSummary leaf(@Nullable Revocation revocation) {
        return new CertificateSummary(leafId, CertificateType.LEAF, "CN=" + REFERENCE, "0a",
                Instant.parse("2026-12-10T01:00:00Z"), Instant.parse("2031-12-10T01:00:00Z"),
                revocation == null ? CertificateStatus.VALID : CertificateStatus.REVOKED,
                REFERENCE, "Ana Reyes", revocation);
    }

    private static CertificateSummary intermediate(UUID intermediateId, @Nullable Revocation revocation) {
        return new CertificateSummary(intermediateId, CertificateType.INTERMEDIATE, "CN=Issuing CA", "0b",
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2031-01-01T00:00:00Z"),
                revocation == null ? CertificateStatus.VALID : CertificateStatus.REVOKED, null, null, revocation);
    }

    private void givenPkiRefuses(PkiException.Code code) {
        willThrow(new PkiException(code, "refused")).given(pkiAdministration).revoke(any());
    }

    private void givenStaff(UUID staffId, String firstName, String lastName) {
        given(staffRepository.findById(staffId)).willReturn(Optional.of(new Staff()
                .setFirstName(firstName)
                .setLastName(lastName)));
    }

    private static AuditLog revocationEntry(UUID certificateId, @Nullable UUID actorId) {
        return new AuditLog()
                .setAction(AuditLog.ACTION_CERTIFICATE_REVOKED)
                .setEntityType(AuditLog.ENTITY_TYPE_CERTIFICATE)
                .setEntityId(certificateId)
                .setActorId(actorId);
    }

    private AuditLogCreate recordedAuditLog() {
        then(auditLogService).should().record(auditLogCaptor.capture());
        return auditLogCaptor.getValue();
    }

    private void assertNothingRevoked() {
        then(pkiAdministration).should(never()).revoke(any());
        then(auditLogService).should(never()).record(any());
    }

    private static BusinessException assertRefused(Executable action, MessageCode messageCode) {
        final var exception = assertThrows(BusinessException.class, action);
        assertThat(exception.getMessageCode(), is(messageCode));
        return exception;
    }
}
