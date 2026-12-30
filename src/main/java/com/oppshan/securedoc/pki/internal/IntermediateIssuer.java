package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Issues an organization's intermediate under the SecureDoc root, at setup
 * and at renewal: a new key pair, a certificate signed by the root, and the
 * private key stored under a new symmetric key of its own.
 *
 * <p>Joins the caller's transaction, so the certificate row and its key rows
 * commit together or not at all.
 */
@ApplicationScoped
public class IntermediateIssuer {

    static final int VALIDITY_YEARS = 5;

    private final CertificateRepository certificateRepository;
    private final CertificateAuthority certificateAuthority;
    private final CrlDistributionPoints crlDistributionPoints;
    private final KeyVault keyVault;

    @Inject
    public IntermediateIssuer(CertificateRepository certificateRepository,
                              CertificateAuthority certificateAuthority,
                              CrlDistributionPoints crlDistributionPoints,
                              KeyVault keyVault) {
        this.certificateRepository = certificateRepository;
        this.certificateAuthority = certificateAuthority;
        this.crlDistributionPoints = crlDistributionPoints;
        this.keyVault = keyVault;
    }

    /**
     * Valid from {@code now} for five years, or until the root expires if
     * that's sooner.
     *
     * @param now whole seconds
     * @return the new intermediate's row
     */
    @Transactional
    public Certificate issue(PlatformRoot.SigningRoot root, UUID organizationId, String organizationName, Instant now) {
        final var keyPair = certificateAuthority.generateKeyPair();
        final var certificate = certificateAuthority.issueIntermediate(keyPair.getPublic(),
                SubjectNames.intermediate(organizationName, now.atZone(ZoneOffset.UTC).getYear()),
                root.privateKey(), root.certificate(), now, notAfterFor(root, now),
                crlDistributionPoints.forIssuer(root.row().getId()));
        final var intermediate = certificateRepository.insert(Certificate.issued(organizationId,
                CertificateType.INTERMEDIATE, certificate, root.row().getId(), now));
        keyVault.storePrivateKey(intermediate.getId(), keyPair.getPrivate(), now);
        return intermediate;
    }

    /**
     * The end of validity of an intermediate issued at {@code now}: five
     * years on, capped at the root's own expiry.
     */
    Instant notAfterFor(PlatformRoot.SigningRoot root, Instant now) {
        final var fiveYears = now.atZone(ZoneOffset.UTC).plusYears(VALIDITY_YEARS).toInstant();
        final var rootNotAfter = root.certificate().getNotAfter().toInstant();
        return fiveYears.isBefore(rootNotAfter) ? fiveYears : rootNotAfter;
    }
}
