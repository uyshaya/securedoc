package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.PkiStatus;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.security.KeyPair;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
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
        final var intermediate = findActiveIntermediate(organizationId)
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

    private Optional<Certificate> findActiveIntermediate(UUID organizationId) {
        return certificateRepository
                .listActiveByOrganizationIdAndType(organizationId, CertificateType.INTERMEDIATE).stream()
                .findFirst();
    }

    private void requireNotSetUp(UUID organizationId) {
        if (findActiveIntermediate(organizationId).isPresent()) {
            throw new PkiException(PkiException.Code.ALREADY_SET_UP,
                    "Organization " + organizationId + " already has an active intermediate");
        }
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
