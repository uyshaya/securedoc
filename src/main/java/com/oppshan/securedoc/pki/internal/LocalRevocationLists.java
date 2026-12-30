package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.RevocationList;
import com.oppshan.securedoc.pki.api.RevocationLists;
import com.oppshan.securedoc.pki.api.RevocationReason;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.math.BigInteger;
import java.security.cert.CRLException;
import java.security.cert.X509CRL;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-process {@link RevocationLists}. Each CA's list is signed with its own
 * key and cached; the cache is re-signed when the CA's revoked certificates
 * change (checked on every request, so a revocation shows at once on every
 * server) or once the list is {@value #REFRESH_HOURS} hours old, so its
 * {@code nextUpdate}, {@value #VALIDITY_HOURS} hours on, never comes close.
 * Nothing is written to the database.
 */
@ApplicationScoped
public class LocalRevocationLists implements RevocationLists {

    static final int VALIDITY_HOURS = 24;
    static final int REFRESH_HOURS = 12;

    private final CertificateRepository certificateRepository;
    private final CertificateAuthority certificateAuthority;
    private final KeyVault keyVault;
    private final Clock clock;
    private final Logger logger;
    private final Map<UUID, SignedList> signedLists = new ConcurrentHashMap<>();

    @Inject
    public LocalRevocationLists(CertificateRepository certificateRepository,
                                CertificateAuthority certificateAuthority,
                                KeyVault keyVault,
                                Logger logger) {
        this(certificateRepository, certificateAuthority, keyVault, Clock.systemUTC(), logger);
    }

    LocalRevocationLists(CertificateRepository certificateRepository,
                         CertificateAuthority certificateAuthority,
                         KeyVault keyVault,
                         Clock clock,
                         Logger logger) {
        this.certificateRepository = certificateRepository;
        this.certificateAuthority = certificateAuthority;
        this.keyVault = keyVault;
        this.clock = clock;
        this.logger = logger;
    }

    @Override
    @Transactional
    public Optional<RevocationList> revocationList(UUID issuerCertificateId) {
        final var issuer = certificateRepository.findById(issuerCertificateId)
                .filter(LocalRevocationLists::isCertificateAuthority);
        if (issuer.isEmpty() || !keyVault.hasPrivateKey(issuerCertificateId)) {
            logger.debugf("No revocation list for %s: not a CA with a stored key", issuerCertificateId);
            return Optional.empty();
        }
        final var revoked = certificateRepository.listRevokedByIssuerCertificateId(issuerCertificateId);
        final var revokedIds = revoked.stream().map(Certificate::getId).toList();
        final var signedList = signedLists.compute(issuerCertificateId, (id, cached) ->
                isCurrent(cached, revokedIds) ? cached : sign(issuer.get(), revoked, revokedIds, cached));
        return Optional.of(signedList.revocationList());
    }

    private static boolean isCertificateAuthority(Certificate certificate) {
        return certificate.getCertificateType() == CertificateType.ROOT
                || certificate.getCertificateType() == CertificateType.INTERMEDIATE;
    }

    /**
     * Still lists exactly the CA's revoked certificates, and isn't due for
     * re-signing.
     */
    private boolean isCurrent(SignedList cached, List<UUID> revokedIds) {
        return cached != null
                && cached.revokedIds().equals(revokedIds)
                && clock.instant().isBefore(cached.refreshAt());
    }

    private SignedList sign(Certificate issuer, List<Certificate> revoked, List<UUID> revokedIds, SignedList cached) {
        requireMasterKey(issuer);
        final var moment = clock.instant();
        final var thisUpdate = moment.truncatedTo(ChronoUnit.SECONDS);
        final var nextUpdate = thisUpdate.plus(Duration.ofHours(VALIDITY_HOURS));
        final var crlNumber = nextCrlNumber(moment, cached);
        final var crl = certificateAuthority.issueRevocationList(
                PemEncoding.decodeCertificate(issuer.getCertificatePem()),
                keyVault.loadPrivateKey(issuer.getId()),
                revoked.stream().map(certificate -> RevokedEntry.of(certificate, reasonOf(certificate))).toList(),
                thisUpdate, nextUpdate, crlNumber);
        logger.debugf("Signed the revocation list of %s %s with %d entries", issuer.getCertificateType(),
                issuer.getId(), revoked.size());
        return new SignedList(new RevocationList(encode(crl), thisUpdate, nextUpdate), revokedIds,
                thisUpdate.plus(Duration.ofHours(REFRESH_HOURS)), crlNumber);
    }

    private void requireMasterKey(Certificate issuer) {
        if (!keyVault.isConfigured()) {
            throw new PkiException(PkiException.Code.ROOT_NOT_CONFIGURED,
                    "This server has no PKI master key, so it can't sign the revocation list of " + issuer.getId());
        }
    }

    /**
     * Milliseconds since the epoch, so it keeps growing across restarts, and
     * always past the last number this server signed.
     */
    private static BigInteger nextCrlNumber(Instant moment, SignedList cached) {
        final var timeBased = BigInteger.valueOf(moment.toEpochMilli());
        if (cached == null || timeBased.compareTo(cached.crlNumber()) > 0) {
            return timeBased;
        }
        return cached.crlNumber().add(BigInteger.ONE);
    }

    // revoke() always writes a reason; a row revoked without one counts as
    // withdrawn, as in Certificate.
    private static RevocationReason reasonOf(Certificate certificate) {
        return certificate.getRevocationReason() == null
                ? RevocationReason.PRIVILEGE_WITHDRAWN
                : certificate.getRevocationReason();
    }

    private static byte[] encode(X509CRL crl) {
        try {
            return crl.getEncoded();
        } catch (CRLException exception) {
            throw new IllegalStateException("Could not encode a revocation list", exception);
        }
    }

    /**
     * A signed list with what it was signed from.
     *
     * @param revokedIds the revoked certificates it lists, in order
     * @param refreshAt  when to re-sign it even if nothing changed
     * @param crlNumber  its CRL number
     */
    private record SignedList(RevocationList revocationList,
                              List<UUID> revokedIds,
                              Instant refreshAt,
                              BigInteger crlNumber) {
    }
}
