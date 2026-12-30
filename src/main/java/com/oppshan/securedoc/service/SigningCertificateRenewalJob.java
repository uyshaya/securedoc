package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.AuditLogCreate;
import com.oppshan.securedoc.model.AuditLog;
import com.oppshan.securedoc.pki.api.CertificateRenewal;
import com.oppshan.securedoc.pki.api.KeyDestruction;
import com.oppshan.securedoc.pki.api.OcspResponderRenewal;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Once a day, renews every organization's signing certificate that expires
 * within {@value PkiAdministration#RENEWAL_WINDOW_DAYS} days, gives every
 * valid signing certificate a current OCSP responder, then deletes the
 * private keys of intermediates and responders that have expired. Each
 * renewal, each responder issued and each deleted key gets one
 * {@code SYSTEM} audit entry.
 *
 * <p>A failure is logged and never stops the rest: the pki module carries on
 * past an organization it can't renew, and an audit entry that can't be
 * written leaves the renewal or deletion standing.
 */
@ApplicationScoped
public class SigningCertificateRenewalJob {

    private final PkiAdministration pkiAdministration;
    private final AuditLogService auditLogService;
    private final Logger logger;

    @Inject
    public SigningCertificateRenewalJob(PkiAdministration pkiAdministration,
                                        AuditLogService auditLogService,
                                        Logger logger) {
        this.pkiAdministration = pkiAdministration;
        this.auditLogService = auditLogService;
        this.logger = logger;
    }

    // A second server, or a run still going, never starts another one here;
    // the pki module's guarded retire also keeps two servers from renewing
    // the same certificate twice.
    @Scheduled(identity = "signing-certificate-renewal",
            every = "24h",
            delayed = "1m",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void runDaily() {
        run(Instant.now());
    }

    /**
     * Renews what is due at {@code now}, issues OCSP responders where
     * needed, then deletes expired keys.
     */
    public void run(Instant now) {
        logger.tracef("Running the signing certificate renewal job at %s", now);
        renewDueIntermediates(now);
        renewOcspResponders(now);
        destroyExpiredKeys(now);
    }

    private void renewDueIntermediates(Instant now) {
        final var renewals = callPki("renew signing certificates",
                () -> pkiAdministration.renewDueIntermediates(now));
        renewals.forEach(this::recordRenewal);
        if (!renewals.isEmpty()) {
            logger.infof("Renewed %d signing certificate(s)", renewals.size());
        }
    }

    private void renewOcspResponders(Instant now) {
        final var renewals = callPki("issue OCSP responders",
                () -> pkiAdministration.renewOcspResponders(now));
        renewals.forEach(this::recordResponderRenewal);
        if (!renewals.isEmpty()) {
            logger.infof("Issued %d OCSP responder(s)", renewals.size());
        }
    }

    private void destroyExpiredKeys(Instant now) {
        final var destructions = callPki("delete expired signing keys",
                () -> pkiAdministration.destroyExpiredKeys(now));
        destructions.forEach(this::recordKeyDestruction);
        if (!destructions.isEmpty()) {
            logger.infof("Deleted %d expired signing key(s)", destructions.size());
        }
    }

    /**
     * Runs one pki call; when it fails as a whole (say the database is down),
     * logs it and carries on with nothing done.
     */
    private <T> List<T> callPki(String actionDescription, Supplier<List<T>> pkiCall) {
        try {
            return pkiCall.get();
        } catch (RuntimeException exception) {
            logger.errorf(exception, "Could not %s", actionDescription);
            return List.of();
        }
    }

    private void recordRenewal(CertificateRenewal renewal) {
        record(renewal.organizationId(), AuditLog.ACTION_CERTIFICATE_RENEWED, renewal.issued().id(),
                "retired=" + renewal.retired().id() + "; validUntil=" + renewal.issued().notAfter());
    }

    private void recordResponderRenewal(OcspResponderRenewal renewal) {
        final var replaced = renewal.replacedId() == null ? "" : "; replaced=" + renewal.replacedId();
        record(renewal.organizationId(), AuditLog.ACTION_OCSP_RESPONDER_ISSUED, renewal.issued().id(),
                "intermediate=" + renewal.intermediateId() + "; validUntil=" + renewal.issued().notAfter()
                        + replaced);
    }

    private void recordKeyDestruction(KeyDestruction destruction) {
        record(destruction.organizationId(), AuditLog.ACTION_CERTIFICATE_KEY_DESTROYED, destruction.certificateId(),
                "expiredAt=" + destruction.expiredAt());
    }

    /**
     * One {@code SYSTEM} audit entry. A failure is logged, never thrown, so
     * the change it describes stands and the job goes on.
     */
    private void record(UUID organizationId, String action, UUID certificateId, String details) {
        try {
            auditLogService.record(new AuditLogCreate()
                    .setOrganizationId(organizationId)
                    .setActorRole(AuditLog.ActorRole.SYSTEM)
                    .setAction(action)
                    .setEntityType(AuditLog.ENTITY_TYPE_CERTIFICATE)
                    .setEntityId(certificateId)
                    .setDetails(details));
        } catch (RuntimeException auditFailure) {
            logger.errorf(auditFailure, "%s for certificate %s of organization %s happened, but its audit entry"
                    + " could not be written", action, certificateId, organizationId);
        }
    }
}
