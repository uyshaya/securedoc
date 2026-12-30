package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.AuditLogCreate;
import com.oppshan.securedoc.dto.CompromiseReportCreate;
import com.oppshan.securedoc.dto.DocumentRevocationCreate;
import com.oppshan.securedoc.dto.RevocableDocumentView;
import com.oppshan.securedoc.dto.RevokedCertificateView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.AuditLog;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.RevocationReason;
import com.oppshan.securedoc.pki.api.RevokeRequest;
import com.oppshan.securedoc.repository.AuditLogRepository;
import com.oppshan.securedoc.repository.DocumentRepository;
import com.oppshan.securedoc.repository.StaffRepository;
import jakarta.annotation.Nullable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The owner's revocations on the Certificates page: cancel one issued
 * document by revoking its leaf, or report the organization's signing key
 * compromised by revoking its intermediate. Calls the pki module through
 * {@link PkiAdministration}, turns its refusals into
 * {@link BusinessException}s, and records each revocation in the audit log.
 * Access is owner-only, enforced by {@code AdminAuthFilter}.
 *
 * <p>The revocation commits first, in the pki module's own transaction. If
 * the audit entry then fails, the revocation stands and the failure is
 * logged as an error: a revocation must never be lost to an audit problem.
 */
@ApplicationScoped
public class RevocationService {

    public static final int MAX_NOTE_LENGTH = 300;

    private final PkiAdministration pkiAdministration;
    private final DocumentRepository documentRepository;
    private final AuditLogService auditLogService;
    private final AuditLogRepository auditLogRepository;
    private final StaffRepository staffRepository;
    private final Logger logger;

    @Inject
    public RevocationService(PkiAdministration pkiAdministration,
                             DocumentRepository documentRepository,
                             AuditLogService auditLogService,
                             AuditLogRepository auditLogRepository,
                             StaffRepository staffRepository,
                             Logger logger) {
        this.pkiAdministration = pkiAdministration;
        this.documentRepository = documentRepository;
        this.auditLogService = auditLogService;
        this.auditLogRepository = auditLogRepository;
        this.staffRepository = staffRepository;
        this.logger = logger;
    }

    /**
     * The organization's signed document with this reference, with what its
     * leaf says: the approving official and whether it is revoked.
     *
     * @throws BusinessException {@code REVOCATION_REFERENCE_REQUIRED},
     *                           {@code REVOCATION_DOCUMENT_NOT_FOUND} (also
     *                           for another organization's document), or
     *                           {@code REVOCATION_DOCUMENT_UNSIGNED}
     */
    @Transactional
    public RevocableDocumentView findDocument(UUID organizationId, @Nullable String referenceNumber) {
        logger.tracef("Finding document %s of organization %s to revoke", referenceNumber, organizationId);
        final var document = requireSignedDocument(organizationId, referenceNumber);
        return pkiAdministration.certificate(organizationId, document.getCertificateId())
                .map(leaf -> withLeaf(document, leaf))
                .orElse(document);
    }

    /**
     * Revokes the document's leaf, so every verifier sees it as revoked;
     * other documents, by the same official included, are untouched.
     *
     * @return the document, now revoked
     * @throws BusinessException the refusals of {@link #findDocument},
     *                           {@code REVOCATION_NOTE_TOO_LONG}, or
     *                           {@code REVOCATION_ALREADY_REVOKED}
     */
    @Transactional
    public RevocableDocumentView revokeDocument(DocumentRevocationCreate documentRevocationCreate) {
        final var organizationId = documentRevocationCreate.getOrganizationId();
        logger.tracef("Revoking document %s of organization %s", documentRevocationCreate.getReferenceNumber(),
                organizationId);
        final var note = requireValidNote(documentRevocationCreate.getNote());
        final var document = requireSignedDocument(organizationId, documentRevocationCreate.getReferenceNumber());
        final var leaf = revoke(new RevokeRequest(organizationId, document.getCertificateId(),
                RevocationReason.PRIVILEGE_WITHDRAWN, null, now()));

        recordRevocation(new AuditLogCreate()
                .setOrganizationId(organizationId)
                .setActorId(documentRevocationCreate.getActorId())
                .setActorRole(AuditLog.ActorRole.of(documentRevocationCreate.getActorRole()))
                .setIpAddress(documentRevocationCreate.getIpAddress())
                .setEntityId(leaf.id())
                .setDetails(details(RevocationReason.PRIVILEGE_WITHDRAWN,
                        "reference=" + document.getReferenceNumber(), note)));
        logger.debugf("Revoked document %s of organization %s (leaf %s)", document.getReferenceNumber(),
                organizationId, leaf.id());
        return withLeaf(document, leaf);
    }

    /**
     * Revokes the organization's signing certificate for key compromise.
     * Documents signed at or after {@code compromisedAt} then verify as
     * revoked, earlier ones stay valid, and Approve stops until signing is
     * set up again.
     *
     * @return the signing certificate, now revoked
     * @throws BusinessException {@code REVOCATION_NOTE_TOO_LONG},
     *                           {@code REVOCATION_NOT_SET_UP},
     *                           {@code REVOCATION_INVALID_COMPROMISE_TIME}
     *                           (missing, in the future, or before the
     *                           certificate began), or
     *                           {@code REVOCATION_ALREADY_REVOKED}
     */
    @Transactional
    public CertificateSummary reportCompromise(CompromiseReportCreate compromiseReportCreate) {
        final var organizationId = compromiseReportCreate.getOrganizationId();
        logger.tracef("Reporting the signing key of organization %s compromised since %s", organizationId,
                compromiseReportCreate.getCompromisedAt());
        final var note = requireValidNote(compromiseReportCreate.getNote());
        final var intermediate = requireIntermediate(organizationId);
        final var revoked = revoke(new RevokeRequest(organizationId, intermediate.id(),
                RevocationReason.KEY_COMPROMISE, compromiseReportCreate.getCompromisedAt(), now()));

        recordRevocation(new AuditLogCreate()
                .setOrganizationId(organizationId)
                .setActorId(compromiseReportCreate.getActorId())
                .setActorRole(AuditLog.ActorRole.of(compromiseReportCreate.getActorRole()))
                .setIpAddress(compromiseReportCreate.getIpAddress())
                .setEntityId(revoked.id())
                .setDetails(details(RevocationReason.KEY_COMPROMISE,
                        "compromisedAt=" + compromiseReportCreate.getCompromisedAt(), note)));
        logger.debugf("Revoked intermediate %s of organization %s for key compromise", revoked.id(),
                organizationId);
        return revoked;
    }

    /**
     * The organization's revoked certificates, most recently revoked first,
     * each with the staff member who revoked it when the audit log names
     * one.
     */
    @Transactional
    public List<RevokedCertificateView> revokedCertificates(UUID organizationId) {
        final var revokerNames = revokerNamesByCertificate(organizationId);
        return pkiAdministration.revokedCertificates(organizationId).stream()
                .filter(certificate -> certificate.revocation() != null)
                .map(certificate -> new RevokedCertificateView()
                        .setCertificateId(certificate.id())
                        .setDocumentReference(certificate.documentReference())
                        .setReason(certificate.revocation().reason())
                        .setRevokedAt(certificate.revocation().revokedAt())
                        .setCompromisedAt(certificate.revocation().compromisedAt())
                        .setRevokedBy(revokerNames.get(certificate.id())))
                .toList();
    }

    private RevocableDocumentView requireSignedDocument(UUID organizationId, @Nullable String referenceNumber) {
        if (referenceNumber == null || referenceNumber.isBlank()) {
            throw BusinessException.revocationReferenceRequired();
        }
        // References are lowercase UUID strings; owners may retype them in uppercase.
        final var normalized = referenceNumber.trim().toLowerCase(Locale.ROOT);
        final var document = documentRepository
                .findRevocableByReferenceNumberAndOrganizationId(normalized, organizationId)
                .orElseThrow(() -> BusinessException.revocationDocumentNotFound(normalized));
        if (document.getCertificateId() == null) {
            throw BusinessException.revocationDocumentUnsigned(normalized);
        }
        return document;
    }

    private CertificateSummary requireIntermediate(UUID organizationId) {
        final var intermediate = pkiAdministration.status(organizationId).intermediate();
        if (intermediate == null) {
            throw BusinessException.revocationNotSetUp();
        }
        return intermediate;
    }

    /**
     * The note trimmed, or null when blank.
     */
    @Nullable
    private static String requireValidNote(@Nullable String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        final var trimmed = note.trim();
        if (trimmed.length() > MAX_NOTE_LENGTH) {
            throw BusinessException.revocationNoteTooLong(MAX_NOTE_LENGTH);
        }
        return trimmed;
    }

    /**
     * Revokes through the pki module, turning the refusals an owner can act
     * on into {@link BusinessException}s. Other failures pass through.
     */
    private CertificateSummary revoke(RevokeRequest revokeRequest) {
        return mapRefusals(revokeRequest.organizationId(), () -> pkiAdministration.revoke(revokeRequest));
    }

    private <T> T mapRefusals(UUID organizationId, Supplier<T> pkiCall) {
        try {
            return pkiCall.get();
        } catch (PkiException pkiException) {
            final var messageCode = messageCodeFor(pkiException.getCode());
            if (messageCode == null) {
                throw pkiException;
            }
            logger.debugf("Revocation for organization %s refused: %s", organizationId, pkiException.getCode());
            throw BusinessException.revocationRefused(messageCode, pkiException);
        }
    }

    @Nullable
    private static MessageCode messageCodeFor(PkiException.Code code) {
        return switch (code) {
            case UNKNOWN_CERTIFICATE -> MessageCode.REVOCATION_DOCUMENT_NOT_FOUND;
            case ALREADY_REVOKED -> MessageCode.REVOCATION_ALREADY_REVOKED;
            case INVALID_COMPROMISE_TIME -> MessageCode.REVOCATION_INVALID_COMPROMISE_TIME;
            case ROOT_NOT_CONFIGURED, NOT_SET_UP, ALREADY_SET_UP, INTERMEDIATE_UNUSABLE, REASON_NOT_ALLOWED -> null;
        };
    }

    /**
     * Writes the audit entry for a revocation that has already committed.
     * A failure here is logged, never thrown, so the revocation stands.
     */
    private void recordRevocation(AuditLogCreate auditLogCreate) {
        try {
            auditLogService.record(auditLogCreate
                    .setAction(AuditLog.ACTION_CERTIFICATE_REVOKED)
                    .setEntityType(AuditLog.ENTITY_TYPE_CERTIFICATE));
        } catch (RuntimeException auditFailure) {
            logger.errorf(auditFailure, "Certificate %s of organization %s is revoked, but its audit entry "
                    + "could not be written", auditLogCreate.getEntityId(), auditLogCreate.getOrganizationId());
        }
    }

    private static String details(RevocationReason reason, String subject, @Nullable String note) {
        final var details = "reason=" + reason + "; " + subject;
        return note == null ? details : details + "; note=" + note;
    }

    private static RevocableDocumentView withLeaf(RevocableDocumentView document, CertificateSummary leaf) {
        return document
                .setApproverName(leaf.approverName())
                .setRevoked(leaf.revocation() != null)
                .setRevokedAt(leaf.revocation() == null ? null : leaf.revocation().revokedAt());
    }

    /**
     * Who revoked each certificate, from the audit log: the newest entry
     * per certificate that names a staff member still on record.
     */
    private Map<UUID, String> revokerNamesByCertificate(UUID organizationId) {
        final var revokerNames = new HashMap<UUID, String>();
        final var staffNames = new HashMap<UUID, String>();
        auditLogRepository.listByOrganizationIdAndAction(organizationId, AuditLog.ACTION_CERTIFICATE_REVOKED)
                .stream()
                .filter(auditLog -> AuditLog.ENTITY_TYPE_CERTIFICATE.equals(auditLog.getEntityType()))
                .filter(auditLog -> auditLog.getEntityId() != null && auditLog.getActorId() != null)
                .forEach(auditLog -> revokerNames.computeIfAbsent(auditLog.getEntityId(),
                        certificateId -> staffNames.computeIfAbsent(auditLog.getActorId(), this::staffName)));
        return revokerNames;
    }

    @Nullable
    private String staffName(UUID staffId) {
        return staffRepository.findById(staffId).map(Staff::getFullName).orElse(null);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS);
    }
}
