package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateRenewal;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.KeyDestruction;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Renews one intermediate, or deletes the private key of one expired
 * intermediate or OCSP responder, each in its own transaction, so a failure for one organization
 * leaves the others alone. {@link LocalPkiAdministration} finds the work and
 * calls these one by one.
 */
@ApplicationScoped
public class IntermediateLifecycle {

    static final Duration RENEWAL_WINDOW = Duration.ofDays(PkiAdministration.RENEWAL_WINDOW_DAYS);

    private static final List<CertificateType> KEY_DELETION_TYPES =
            List.of(CertificateType.INTERMEDIATE, CertificateType.OCSP_RESPONDER);

    private final CertificateRepository certificateRepository;
    private final PlatformRoot platformRoot;
    private final IntermediateIssuer intermediateIssuer;
    private final OcspResponderIssuer ocspResponderIssuer;
    private final KeyVault keyVault;
    private final Logger logger;

    @Inject
    public IntermediateLifecycle(CertificateRepository certificateRepository,
                                 PlatformRoot platformRoot,
                                 IntermediateIssuer intermediateIssuer,
                                 OcspResponderIssuer ocspResponderIssuer,
                                 KeyVault keyVault,
                                 Logger logger) {
        this.certificateRepository = certificateRepository;
        this.platformRoot = platformRoot;
        this.intermediateIssuer = intermediateIssuer;
        this.ocspResponderIssuer = ocspResponderIssuer;
        this.keyVault = keyVault;
        this.logger = logger;
    }

    /**
     * Intermediates valid at {@code now} that expire within the renewal
     * window, soonest first.
     */
    @Transactional
    public List<UUID> listDueIntermediateIds(Instant now) {
        return certificateRepository.listDueForRenewal(CertificateType.INTERMEDIATE, now, now.plus(RENEWAL_WINDOW))
                .stream()
                .map(Certificate::getId)
                .toList();
    }

    /**
     * Intermediates, then OCSP responders, that expired before {@code now}
     * and still have a stored private key. Never the root.
     */
    @Transactional
    public List<UUID> listExpiredKeyHolderIds(Instant now) {
        return KEY_DELETION_TYPES.stream()
                .flatMap(certificateType -> certificateRepository.listExpiredWithStoredKey(certificateType, now)
                        .stream())
                .map(Certificate::getId)
                .toList();
    }

    /**
     * Retires the intermediate and issues its replacement, with the
     * replacement's OCSP responder, in one transaction.
     *
     * @param now whole seconds
     * @return empty when it is no longer due (another server renewed it, or
     *         it was revoked meanwhile) or the root can't outlive it
     */
    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public Optional<CertificateRenewal> renew(UUID intermediateId, Instant now) {
        final var current = certificateRepository.findById(intermediateId)
                .filter(certificate -> isDue(certificate, now));
        if (current.isEmpty()) {
            logger.debugf("Intermediate %s is no longer due for renewal", intermediateId);
            return Optional.empty();
        }
        final var root = platformRoot.requireSigningRoot();
        if (!outlives(root, current.get(), now)) {
            logger.warnf("Intermediate %s expires at %s and the SecureDoc root can't sign a successor that lasts"
                    + " longer; the root needs rotating", intermediateId, current.get().getNotAfter());
            return Optional.empty();
        }
        if (certificateRepository.retire(intermediateId, now) == 0) {
            logger.debugf("Intermediate %s was retired by another renewal", intermediateId);
            return Optional.empty();
        }
        final var renewal = issueSuccessor(root, current.get(), now);
        logger.infof("Renewed intermediate %s of organization %s with %s", intermediateId,
                renewal.organizationId(), renewal.issued().id());
        return Optional.of(renewal);
    }

    /**
     * Deletes the private key of an expired intermediate or OCSP responder.
     * The certificate row stays.
     *
     * @return empty when it hasn't expired, is a root or leaf, or has no
     *         stored key any more
     */
    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public Optional<KeyDestruction> destroyKey(UUID certificateId, Instant now) {
        final var expired = certificateRepository.findById(certificateId)
                .filter(certificate -> KEY_DELETION_TYPES.contains(certificate.getCertificateType()))
                .filter(certificate -> now.isAfter(certificate.getNotAfter()));
        if (expired.isEmpty() || !keyVault.destroyPrivateKey(certificateId)) {
            return Optional.empty();
        }
        logger.infof("Deleted the private key of expired %s %s of organization %s",
                expired.get().getCertificateType(), certificateId, expired.get().getOrganizationId());
        return Optional.of(new KeyDestruction(expired.get().getOrganizationId(), certificateId,
                expired.get().getNotAfter()));
    }

    /**
     * Still the same due intermediate the list found: active, unrevoked,
     * valid now, and expiring within the window.
     */
    private static boolean isDue(Certificate certificate, Instant now) {
        return certificate.getCertificateType() == CertificateType.INTERMEDIATE
                && certificate.isUsableAt(now)
                && !certificate.getNotAfter().isAfter(now.plus(RENEWAL_WINDOW));
    }

    private boolean outlives(PlatformRoot.SigningRoot root, Certificate current, Instant now) {
        return intermediateIssuer.notAfterFor(root, now).isAfter(current.getNotAfter());
    }

    /**
     * The new intermediate names the same organization as the old one,
     * read from its certificate, since pki doesn't read organizations.
     */
    private CertificateRenewal issueSuccessor(PlatformRoot.SigningRoot root, Certificate current, Instant now) {
        final var organizationName = SubjectNames.organizationOf(
                PemEncoding.decodeCertificate(current.getCertificatePem()));
        final var successor = intermediateIssuer.issue(root, current.getOrganizationId(), organizationName, now);
        ocspResponderIssuer.issue(successor, now);
        final var retired = current.setActive(false).setRetiredAt(now);
        return new CertificateRenewal(current.getOrganizationId(), retired.toSummary(now), successor.toSummary(now));
    }
}
