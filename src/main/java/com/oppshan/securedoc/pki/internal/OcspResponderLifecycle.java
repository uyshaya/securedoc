package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.OcspResponderRenewal;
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
 * Keeps one usable OCSP responder for every intermediate that is valid,
 * each intermediate in its own transaction, so a failure for one leaves the
 * others alone. Retired and revoked intermediates get one too: the
 * documents they signed are still checked until they expire.
 */
@ApplicationScoped
public class OcspResponderLifecycle {

    static final Duration RENEWAL_WINDOW = Duration.ofDays(30);

    private final CertificateRepository certificateRepository;
    private final OcspResponderIssuer ocspResponderIssuer;
    private final Logger logger;

    @Inject
    public OcspResponderLifecycle(CertificateRepository certificateRepository,
                                  OcspResponderIssuer ocspResponderIssuer,
                                  Logger logger) {
        this.certificateRepository = certificateRepository;
        this.ocspResponderIssuer = ocspResponderIssuer;
        this.logger = logger;
    }

    /**
     * Intermediates valid at {@code now}, whatever their state.
     */
    @Transactional
    public List<UUID> listValidIntermediateIds(Instant now) {
        return certificateRepository.listValidAt(CertificateType.INTERMEDIATE, now).stream()
                .map(Certificate::getId)
                .toList();
    }

    /**
     * Issues the intermediate a responder when it has no usable one, or
     * replaces one that expires within 30 days
     * when the new one would last longer; the old one is retired.
     *
     * @param now whole seconds
     * @return empty when the intermediate isn't valid now or its responder
     *         is still good, or another server replaced it first
     */
    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public Optional<OcspResponderRenewal> ensureResponder(UUID intermediateId, Instant now) {
        final var intermediate = certificateRepository.findById(intermediateId)
                .filter(certificate -> isValidIntermediate(certificate, now));
        if (intermediate.isEmpty()) {
            logger.debugf("Intermediate %s isn't valid at %s, so it needs no OCSP responder", intermediateId, now);
            return Optional.empty();
        }
        final var current = currentResponder(intermediateId, now);
        if (current.isPresent() && !isDueForReplacement(current.get(), intermediate.get(), now)) {
            return Optional.empty();
        }
        if (current.isPresent() && certificateRepository.retire(current.get().getId(), now) == 0) {
            logger.debugf("OCSP responder %s was replaced by another server", current.get().getId());
            return Optional.empty();
        }
        final var issued = ocspResponderIssuer.issue(intermediate.get(), now);
        logger.infof("Issued OCSP responder %s for intermediate %s of organization %s", issued.getId(),
                intermediateId, intermediate.get().getOrganizationId());
        return Optional.of(new OcspResponderRenewal(intermediate.get().getOrganizationId(), intermediateId,
                issued.toSummary(now), current.map(Certificate::getId).orElse(null)));
    }

    private static boolean isValidIntermediate(Certificate certificate, Instant now) {
        return certificate.getCertificateType() == CertificateType.INTERMEDIATE
                && !now.isBefore(certificate.getNotBefore())
                && !now.isAfter(certificate.getNotAfter());
    }

    /**
     * The intermediate's usable responder that lasts longest.
     */
    private Optional<Certificate> currentResponder(UUID intermediateId, Instant now) {
        return certificateRepository
                .listByIssuerCertificateIdAndType(intermediateId, CertificateType.OCSP_RESPONDER).stream()
                .filter(certificate -> certificate.isUsableAt(now))
                .findFirst();
    }

    /**
     * Expires within the window, and a new one would last longer; near the
     * intermediate's own expiry it can't, so the current one is kept.
     */
    private boolean isDueForReplacement(Certificate responder, Certificate intermediate, Instant now) {
        return !responder.getNotAfter().isAfter(now.plus(RENEWAL_WINDOW))
                && ocspResponderIssuer.notAfterFor(intermediate, now).isAfter(responder.getNotAfter());
    }
}
