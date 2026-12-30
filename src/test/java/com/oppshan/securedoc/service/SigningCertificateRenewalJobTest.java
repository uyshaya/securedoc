package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.AuditLogCreate;
import com.oppshan.securedoc.model.AuditLog;
import com.oppshan.securedoc.pki.api.CertificateRenewal;
import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.KeyDestruction;
import com.oppshan.securedoc.pki.api.OcspResponderRenewal;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
class SigningCertificateRenewalJobTest {

    private static final Instant NOW = Instant.parse("2030-11-02T08:15:30Z");
    private static final Instant NEW_NOT_AFTER = Instant.parse("2035-11-02T08:15:30Z");
    private static final Instant EXPIRED_AT = Instant.parse("2030-11-01T00:00:00Z");
    private static final Instant RESPONDER_NOT_AFTER = Instant.parse("2031-01-31T08:15:30Z");

    @Mock
    private PkiAdministration pkiAdministration;

    @Mock
    private AuditLogService auditLogService;

    private SigningCertificateRenewalJob job;
    private UUID organizationId;

    @BeforeEach
    void setUpJob() {
        job = new SigningCertificateRenewalJob(pkiAdministration, auditLogService,
                Logger.getLogger(SigningCertificateRenewalJobTest.class));
        organizationId = UUID.randomUUID();
    }

    @Test
    void run_recordsOneSystemEntryPerRenewal() {
        final var renewal = renewal();
        given(pkiAdministration.renewDueIntermediates(NOW)).willReturn(List.of(renewal));
        given(pkiAdministration.destroyExpiredKeys(NOW)).willReturn(List.of());

        job.run(NOW);

        final var entry = recordedEntries().getFirst();
        assertThat(entry.getOrganizationId(), is(organizationId));
        assertThat(entry.getActorId(), is(nullValue()));
        assertThat(entry.getActorRole(), is(AuditLog.ActorRole.SYSTEM));
        assertThat(entry.getAction(), is(AuditLog.ACTION_CERTIFICATE_RENEWED));
        assertThat(entry.getEntityType(), is(AuditLog.ENTITY_TYPE_CERTIFICATE));
        assertThat(entry.getEntityId(), is(renewal.issued().id()));
        assertThat(entry.getDetails(), is("retired=" + renewal.retired().id() + "; validUntil=" + NEW_NOT_AFTER));
        assertThat(entry.getIpAddress(), is(nullValue()));
    }

    @Test
    void run_recordsOneSystemEntryPerDeletedKey() {
        final var destruction = new KeyDestruction(organizationId, UUID.randomUUID(), EXPIRED_AT);
        given(pkiAdministration.renewDueIntermediates(NOW)).willReturn(List.of());
        given(pkiAdministration.destroyExpiredKeys(NOW)).willReturn(List.of(destruction));

        job.run(NOW);

        final var entry = recordedEntries().getFirst();
        assertThat(entry.getOrganizationId(), is(organizationId));
        assertThat(entry.getActorRole(), is(AuditLog.ActorRole.SYSTEM));
        assertThat(entry.getAction(), is(AuditLog.ACTION_CERTIFICATE_KEY_DESTROYED));
        assertThat(entry.getEntityType(), is(AuditLog.ENTITY_TYPE_CERTIFICATE));
        assertThat(entry.getEntityId(), is(destruction.certificateId()));
        assertThat(entry.getDetails(), is("expiredAt=" + EXPIRED_AT));
    }

    @Test
    void run_recordsOneSystemEntryPerResponderIssued() {
        final var intermediateId = UUID.randomUUID();
        final var issued = responderSummary();
        given(pkiAdministration.renewOcspResponders(NOW))
                .willReturn(List.of(new OcspResponderRenewal(organizationId, intermediateId, issued, null)));

        job.run(NOW);

        final var entry = recordedEntries().getFirst();
        assertThat(entry.getOrganizationId(), is(organizationId));
        assertThat(entry.getActorRole(), is(AuditLog.ActorRole.SYSTEM));
        assertThat(entry.getAction(), is(AuditLog.ACTION_OCSP_RESPONDER_ISSUED));
        assertThat(entry.getEntityType(), is(AuditLog.ENTITY_TYPE_CERTIFICATE));
        assertThat(entry.getEntityId(), is(issued.id()));
        assertThat(entry.getDetails(), is("intermediate=" + intermediateId + "; validUntil=" + RESPONDER_NOT_AFTER));
    }

    @Test
    void run_namesTheResponderAReplacementRetired() {
        final var intermediateId = UUID.randomUUID();
        final var replacedId = UUID.randomUUID();
        given(pkiAdministration.renewOcspResponders(NOW)).willReturn(List.of(
                new OcspResponderRenewal(organizationId, intermediateId, responderSummary(), replacedId)));

        job.run(NOW);

        assertThat(recordedEntries().getFirst().getDetails(), is("intermediate=" + intermediateId + "; validUntil="
                + RESPONDER_NOT_AFTER + "; replaced=" + replacedId));
    }

    @Test
    void run_renewsIntermediatesThenRespondersThenDeletesKeys() {
        job.run(NOW);

        final var order = inOrder(pkiAdministration);
        order.verify(pkiAdministration).renewDueIntermediates(NOW);
        order.verify(pkiAdministration).renewOcspResponders(NOW);
        order.verify(pkiAdministration).destroyExpiredKeys(NOW);
    }

    @Test
    void run_whenIssuingRespondersFailsAsAWhole_stillDeletesExpiredKeys() {
        final var destruction = new KeyDestruction(organizationId, UUID.randomUUID(), EXPIRED_AT);
        given(pkiAdministration.renewOcspResponders(NOW)).willThrow(new IllegalStateException("database down"));
        given(pkiAdministration.destroyExpiredKeys(NOW)).willReturn(List.of(destruction));

        job.run(NOW);

        assertThat(recordedEntries().stream().map(AuditLogCreate::getAction).toList(),
                contains(AuditLog.ACTION_CERTIFICATE_KEY_DESTROYED));
    }

    @Test
    void run_withNothingToDo_recordsNothing() {
        given(pkiAdministration.renewDueIntermediates(NOW)).willReturn(List.of());
        given(pkiAdministration.destroyExpiredKeys(NOW)).willReturn(List.of());

        job.run(NOW);

        then(auditLogService).should(never()).record(any());
    }

    @Test
    void run_whenRenewingFailsAsAWhole_stillDeletesExpiredKeys() {
        final var destruction = new KeyDestruction(organizationId, UUID.randomUUID(), EXPIRED_AT);
        given(pkiAdministration.renewDueIntermediates(NOW)).willThrow(new IllegalStateException("database down"));
        given(pkiAdministration.destroyExpiredKeys(NOW)).willReturn(List.of(destruction));

        job.run(NOW);

        assertThat(recordedEntries().stream().map(AuditLogCreate::getAction).toList(),
                contains(AuditLog.ACTION_CERTIFICATE_KEY_DESTROYED));
    }

    @Test
    void run_whenDeletingKeysFailsAsAWhole_keepsTheRenewalsRecorded() {
        given(pkiAdministration.renewDueIntermediates(NOW)).willReturn(List.of(renewal()));
        given(pkiAdministration.destroyExpiredKeys(NOW)).willThrow(new IllegalStateException("database down"));

        job.run(NOW);

        assertThat(recordedEntries().stream().map(AuditLogCreate::getAction).toList(),
                contains(AuditLog.ACTION_CERTIFICATE_RENEWED));
    }

    @Test
    void run_whenAnAuditEntryFails_goesOnToTheNext() {
        final var firstRenewal = renewal();
        final var secondRenewal = renewal();
        given(pkiAdministration.renewDueIntermediates(NOW)).willReturn(List.of(firstRenewal, secondRenewal));
        given(pkiAdministration.destroyExpiredKeys(NOW)).willReturn(List.of());
        willThrow(new IllegalStateException("audit table locked")).willDoNothing()
                .given(auditLogService).record(any());

        job.run(NOW);

        assertThat(recordedEntries().stream().map(AuditLogCreate::getEntityId).toList(),
                contains(firstRenewal.issued().id(), secondRenewal.issued().id()));
    }

    private List<AuditLogCreate> recordedEntries() {
        final var captor = ArgumentCaptor.forClass(AuditLogCreate.class);
        then(auditLogService).should(atLeastOnce()).record(captor.capture());
        return captor.getAllValues();
    }

    private CertificateSummary responderSummary() {
        return new CertificateSummary(UUID.randomUUID(), CertificateType.OCSP_RESPONDER,
                "CN=Apas OCSP Responder 2030", "03", NOW, RESPONDER_NOT_AFTER, CertificateStatus.VALID);
    }

    private CertificateRenewal renewal() {
        final var retired = new CertificateSummary(UUID.randomUUID(), CertificateType.INTERMEDIATE,
                "CN=Old Issuing CA 2026", "01", Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2031-01-01T00:00:00Z"), CertificateStatus.RETIRED, null, null, null, NOW);
        final var issued = new CertificateSummary(UUID.randomUUID(), CertificateType.INTERMEDIATE,
                "CN=New Issuing CA 2030", "02", NOW, NEW_NOT_AFTER, CertificateStatus.VALID);
        return new CertificateRenewal(organizationId, retired, issued);
    }
}
