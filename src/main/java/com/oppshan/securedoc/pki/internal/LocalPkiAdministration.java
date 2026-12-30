package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.PkiStatus;
import com.oppshan.securedoc.pki.api.RevocationReason;
import com.oppshan.securedoc.pki.api.RevokeRequest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.security.KeyPair;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * In-process {@link PkiAdministration}. Writes run in their own transaction
 * ({@code REQUIRES_NEW}), as they would behind a remote call.
 */
@ApplicationScoped
public class LocalPkiAdministration implements PkiAdministration {

    static final int INTERMEDIATE_VALIDITY_YEARS = 5;

    private final CertificateRepository certificateRepository;
    private final PlatformRoot platformRoot;
    private final CertificateAuthority certificateAuthority;
    private final CrlDistributionPoints crlDistributionPoints;
    private final KeyVault keyVault;
    private final Logger logger;

    @Inject
    public LocalPkiAdministration(CertificateRepository certificateRepository,
                                  PlatformRoot platformRoot,
                                  CertificateAuthority certificateAuthority,
                                  CrlDistributionPoints crlDistributionPoints,
                                  KeyVault keyVault,
                                  Logger logger) {
        this.certificateRepository = certificateRepository;
        this.platformRoot = platformRoot;
        this.certificateAuthority = certificateAuthority;
        this.crlDistributionPoints = crlDistributionPoints;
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
        final var keyPair = certificateAuthority.generateKeyPair();
        final var certificate = issueIntermediate(root, keyPair, organizationName, now);
        final var intermediate = certificateRepository.insert(Certificate.issued(organizationId,
                CertificateType.INTERMEDIATE, certificate, root.row().getId(), now));
        keyVault.storePrivateKey(intermediate.getId(), keyPair.getPrivate(), now);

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
     * organization, so it never matches.
     */
    private Optional<Certificate> findOwnCertificate(UUID organizationId, UUID certificateId) {
        return certificateRepository.findById(certificateId)
                .filter(certificate -> organizationId.equals(certificate.getOrganizationId()))
                .filter(certificate -> certificate.getCertificateType() != CertificateType.ROOT);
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
            case ROOT -> false;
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

    /**
     * Valid for five years, or until the root expires if that's sooner.
     */
    private X509Certificate issueIntermediate(PlatformRoot.SigningRoot root,
                                              KeyPair keyPair,
                                              String organizationName,
                                              Instant now) {
        final var utcNow = now.atZone(ZoneOffset.UTC);
        final var fiveYears = utcNow.plusYears(INTERMEDIATE_VALIDITY_YEARS).toInstant();
        final var rootNotAfter = root.certificate().getNotAfter().toInstant();
        final var notAfter = fiveYears.isBefore(rootNotAfter) ? fiveYears : rootNotAfter;
        return certificateAuthority.issueIntermediate(keyPair.getPublic(),
                SubjectNames.intermediate(organizationName, utcNow.getYear()),
                root.privateKey(), root.certificate(), now, notAfter,
                crlDistributionPoints.forIssuer(root.row().getId()));
    }
}
