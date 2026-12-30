package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateRenewal;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.KeyDestruction;
import com.oppshan.securedoc.pki.api.OcspResponderRenewal;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.PkiStatus;
import com.oppshan.securedoc.pki.api.RevocationReason;
import com.oppshan.securedoc.pki.api.RevokeRequest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * In-process {@link PkiAdministration}. Writes run in their own transaction
 * ({@code REQUIRES_NEW}), as they would behind a remote call.
 */
@ApplicationScoped
public class LocalPkiAdministration implements PkiAdministration {

    private final CertificateRepository certificateRepository;
    private final PlatformRoot platformRoot;
    private final IntermediateIssuer intermediateIssuer;
    private final IntermediateLifecycle intermediateLifecycle;
    private final OcspResponderIssuer ocspResponderIssuer;
    private final OcspResponderLifecycle ocspResponderLifecycle;
    private final KeyVault keyVault;
    private final Logger logger;

    @Inject
    public LocalPkiAdministration(CertificateRepository certificateRepository,
                                  PlatformRoot platformRoot,
                                  IntermediateIssuer intermediateIssuer,
                                  IntermediateLifecycle intermediateLifecycle,
                                  OcspResponderIssuer ocspResponderIssuer,
                                  OcspResponderLifecycle ocspResponderLifecycle,
                                  KeyVault keyVault,
                                  Logger logger) {
        this.certificateRepository = certificateRepository;
        this.platformRoot = platformRoot;
        this.intermediateIssuer = intermediateIssuer;
        this.intermediateLifecycle = intermediateLifecycle;
        this.ocspResponderIssuer = ocspResponderIssuer;
        this.ocspResponderLifecycle = ocspResponderLifecycle;
        this.keyVault = keyVault;
        this.logger = logger;
    }

    @Override
    @Transactional
    public PkiStatus status(UUID organizationId) {
        final var now = Instant.now();
        final var root = platformRoot.certificate()
                .map(certificate -> certificate.toSummary(now))
                .orElse(null);
        final var intermediate = findUsableIntermediate(organizationId, now)
                .map(certificate -> certificate.toSummary(now))
                .orElse(null);
        return new PkiStatus(root, intermediate);
    }

    @Override
    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public CertificateSummary setUp(UUID organizationId, String organizationName) {
        logger.tracef("Setting up signing for organization %s", organizationId);
        requireNotSetUp(organizationId);
        final var root = platformRoot.requireSigningRoot();

        final var now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        final var intermediate = intermediateIssuer.issue(root, organizationId, organizationName, now);
        ocspResponderIssuer.issue(intermediate, now);

        logger.debugf("Set up signing for organization %s with intermediate %s", organizationId, intermediate.getId());
        return intermediate.toSummary(now);
    }

    @Override
    @Transactional
    public Optional<CertificateSummary> certificate(UUID organizationId, UUID certificateId) {
        return findOwnCertificate(organizationId, certificateId)
                .map(certificate -> certificate.toSummary(Instant.now()));
    }

    @Override
    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public CertificateSummary revoke(RevokeRequest revokeRequest) {
        logger.tracef("Revoking certificate %s of organization %s", revokeRequest.certificateId(),
                revokeRequest.organizationId());
        final var certificate = findOwnCertificate(revokeRequest.organizationId(), revokeRequest.certificateId())
                .orElseThrow(() -> new PkiException(PkiException.Code.UNKNOWN_CERTIFICATE,
                        "Organization " + revokeRequest.organizationId() + " has no certificate "
                                + revokeRequest.certificateId()));
        requireNotRevoked(certificate);
        requireReasonFitsTier(certificate, revokeRequest);
        requireCompromiseTimeInRange(certificate, revokeRequest);
        writeRevocation(certificate, revokeRequest);

        logger.debugf("Revoked %s %s of organization %s: %s", certificate.getCertificateType(), certificate.getId(),
                revokeRequest.organizationId(), revokeRequest.reason());
        return certificate.setRevokedAt(revokeRequest.revokedAt())
                .setRevocationReason(revokeRequest.reason())
                .setCompromisedAt(revokeRequest.compromisedAt())
                .toSummary(revokeRequest.revokedAt());
    }

    @Override
    @Transactional
    public List<CertificateSummary> revokedCertificates(UUID organizationId) {
        final var now = Instant.now();
        return certificateRepository.listRevokedByOrganizationId(organizationId).stream()
                .map(certificate -> certificate.toSummary(now))
                .toList();
    }

    @Override
    @Transactional
    public List<CertificateSummary> intermediates(UUID organizationId) {
        final var now = Instant.now();
        return certificateRepository.listByOrganizationIdAndType(organizationId, CertificateType.INTERMEDIATE)
                .stream()
                .map(certificate -> certificate.toSummary(now))
                .toList();
    }

    @Override
    public List<CertificateRenewal> renewDueIntermediates(Instant now) {
        if (!keyVault.isConfigured()) {
            logger.warn("No PKI master key, so no intermediate can be renewed");
            return List.of();
        }
        final var moment = now.truncatedTo(ChronoUnit.SECONDS);
        final var renewals = new ArrayList<CertificateRenewal>();
        for (final var intermediateId : intermediateLifecycle.listDueIntermediateIds(moment)) {
            try {
                intermediateLifecycle.renew(intermediateId, moment).ifPresent(renewals::add);
            } catch (RuntimeException exception) {
                logger.errorf(exception, "Could not renew intermediate %s", intermediateId);
            }
        }
        return List.copyOf(renewals);
    }

    @Override
    public List<OcspResponderRenewal> renewOcspResponders(Instant now) {
        if (!keyVault.isConfigured()) {
            logger.warn("No PKI master key, so no OCSP responder can be issued");
            return List.of();
        }
        final var moment = now.truncatedTo(ChronoUnit.SECONDS);
        final var renewals = new ArrayList<OcspResponderRenewal>();
        for (final var intermediateId : ocspResponderLifecycle.listValidIntermediateIds(moment)) {
            try {
                ocspResponderLifecycle.ensureResponder(intermediateId, moment).ifPresent(renewals::add);
            } catch (RuntimeException exception) {
                logger.errorf(exception, "Could not issue an OCSP responder for intermediate %s", intermediateId);
            }
        }
        return List.copyOf(renewals);
    }

    @Override
    public List<KeyDestruction> destroyExpiredKeys(Instant now) {
        final var destructions = new ArrayList<KeyDestruction>();
        for (final var certificateId : intermediateLifecycle.listExpiredKeyHolderIds(now)) {
            try {
                intermediateLifecycle.destroyKey(certificateId, now).ifPresent(destructions::add);
            } catch (RuntimeException exception) {
                logger.errorf(exception, "Could not delete the private key of certificate %s", certificateId);
            }
        }
        return List.copyOf(destructions);
    }

    /**
     * The newest intermediate that can sign now. An expired, revoked or
     * retired one doesn't count, so the organization can set up again.
     */
    private Optional<Certificate> findUsableIntermediate(UUID organizationId, Instant now) {
        return certificateRepository
                .listActiveByOrganizationIdAndType(organizationId, CertificateType.INTERMEDIATE).stream()
                .filter(certificate -> certificate.isUsableAt(now))
                .findFirst();
    }

    private void requireNotSetUp(UUID organizationId) {
        if (findUsableIntermediate(organizationId, Instant.now()).isPresent()) {
            throw new PkiException(PkiException.Code.ALREADY_SET_UP,
                    "Organization " + organizationId + " already has a usable intermediate");
        }
    }

    /**
     * A leaf or intermediate of this organization. The root belongs to no
     * organization, and an OCSP responder is internal and never revoked, so
     * neither matches.
     */
    private Optional<Certificate> findOwnCertificate(UUID organizationId, UUID certificateId) {
        return certificateRepository.findById(certificateId)
                .filter(certificate -> organizationId.equals(certificate.getOrganizationId()))
                .filter(certificate -> certificate.getCertificateType() == CertificateType.LEAF
                        || certificate.getCertificateType() == CertificateType.INTERMEDIATE);
    }

    private static void requireNotRevoked(Certificate certificate) {
        if (certificate.getRevokedAt() != null) {
            throw alreadyRevoked(certificate);
        }
    }

    /**
     * A leaf's key is destroyed at signing, so it can't leak: a leaf is
     * withdrawn, never compromised. An intermediate is revoked for key
     * compromise.
     */
    private static void requireReasonFitsTier(Certificate certificate, RevokeRequest revokeRequest) {
        final var fits = switch (certificate.getCertificateType()) {
            case LEAF -> revokeRequest.reason() == RevocationReason.PRIVILEGE_WITHDRAWN
                    && revokeRequest.compromisedAt() == null;
            case INTERMEDIATE -> revokeRequest.reason() == RevocationReason.KEY_COMPROMISE;
            case ROOT, OCSP_RESPONDER -> false;
        };
        if (!fits) {
            throw new PkiException(PkiException.Code.REASON_NOT_ALLOWED,
                    revokeRequest.reason() + " doesn't fit " + certificate.getCertificateType() + " "
                            + certificate.getId());
        }
    }

    /**
     * A compromise time is required for key compromise and lies within
     * [not before, revocation]; both ends count.
     */
    private static void requireCompromiseTimeInRange(Certificate certificate, RevokeRequest revokeRequest) {
        if (revokeRequest.reason() != RevocationReason.KEY_COMPROMISE) {
            return;
        }
        final var compromisedAt = revokeRequest.compromisedAt();
        if (compromisedAt == null
                || compromisedAt.isAfter(revokeRequest.revokedAt())
                || compromisedAt.isBefore(certificate.getNotBefore())) {
            throw new PkiException(PkiException.Code.INVALID_COMPROMISE_TIME,
                    "Compromise time " + compromisedAt + " is outside [" + certificate.getNotBefore() + ", "
                            + revokeRequest.revokedAt() + "] for " + certificate.getId());
        }
    }

    private void writeRevocation(Certificate certificate, RevokeRequest revokeRequest) {
        final var updated = certificateRepository.revoke(certificate.getId(), revokeRequest.revokedAt(),
                revokeRequest.reason(), revokeRequest.compromisedAt());
        if (updated == 0) {
            throw alreadyRevoked(certificate);
        }
    }

    private static PkiException alreadyRevoked(Certificate certificate) {
        return new PkiException(PkiException.Code.ALREADY_REVOKED,
                "Certificate " + certificate.getId() + " is already revoked");
    }
}
