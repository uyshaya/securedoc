package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.OcspAnswer;
import com.oppshan.securedoc.pki.api.OcspResponder;
import com.oppshan.securedoc.pki.api.RevocationReason;
import jakarta.annotation.Nullable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.bouncycastle.asn1.ASN1GeneralizedTime;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.ocsp.RevokedInfo;
import org.bouncycastle.asn1.oiw.OIWObjectIdentifiers;
import org.bouncycastle.asn1.x509.CRLReason;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.ocsp.BasicOCSPRespBuilder;
import org.bouncycastle.cert.ocsp.CertificateID;
import org.bouncycastle.cert.ocsp.CertificateStatus;
import org.bouncycastle.cert.ocsp.OCSPException;
import org.bouncycastle.cert.ocsp.OCSPReq;
import org.bouncycastle.cert.ocsp.OCSPRespBuilder;
import org.bouncycastle.cert.ocsp.RevokedStatus;
import org.bouncycastle.cert.ocsp.UnknownStatus;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.DigestCalculatorProvider;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.security.Provider;
import java.security.cert.CertificateEncodingException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-process {@link OcspResponder}. Finds the certificate asked about by its
 * serial number and checks that the request names its issuer, then signs
 * the answer with that intermediate's OCSP responder key.
 *
 * <p>Answers are cached per issuer, serial number and hash algorithm, and
 * signed again when the certificate's revocation state or the responder
 * changes (checked on every request, so a revocation shows at once on every
 * server) or after {@value #REFRESH_HOURS} hours; each holds for
 * {@value #VALIDITY_HOURS} hours. The cache keeps at most
 * {@value #MAX_CACHED_ANSWERS} answers.
 */
@ApplicationScoped
public class LocalOcspResponder implements OcspResponder {

    static final int VALIDITY_HOURS = 24;
    static final int REFRESH_HOURS = 12;
    static final int MAX_CACHED_ANSWERS = 10_000;

    private static final String SIGNATURE_ALGORITHM = "SHA256withECDSA";
    private static final Set<ASN1ObjectIdentifier> SUPPORTED_HASHES =
            Set.of(OIWObjectIdentifiers.idSHA1, NISTObjectIdentifiers.id_sha256);

    private final CertificateRepository certificateRepository;
    private final KeyVault keyVault;
    private final Clock clock;
    private final int maxCachedAnswers;
    private final Logger logger;
    private final Provider provider = new BouncyCastleProvider();
    private final DigestCalculatorProvider digestCalculatorProvider;
    private final Map<AnswerKey, SignedAnswer> signedAnswers = new ConcurrentHashMap<>();

    @Inject
    public LocalOcspResponder(CertificateRepository certificateRepository, KeyVault keyVault, Logger logger) {
        this(certificateRepository, keyVault, Clock.systemUTC(), MAX_CACHED_ANSWERS, logger);
    }

    LocalOcspResponder(CertificateRepository certificateRepository,
                       KeyVault keyVault,
                       Clock clock,
                       int maxCachedAnswers,
                       Logger logger) {
        this.certificateRepository = certificateRepository;
        this.keyVault = keyVault;
        this.clock = clock;
        this.maxCachedAnswers = maxCachedAnswers;
        this.logger = logger;
        this.digestCalculatorProvider = buildDigestCalculatorProvider(provider);
    }

    @Override
    @Transactional
    public OcspAnswer respond(byte[] encodedRequest) {
        final var certificateId = parseSingleCertificateId(encodedRequest);
        if (certificateId.isEmpty()) {
            return failure(OCSPRespBuilder.MALFORMED_REQUEST);
        }
        try {
            return answer(certificateId.get());
        } catch (RuntimeException failure) {
            logger.errorf(failure, "Could not answer an OCSP request about serial %s",
                    certificateId.get().getSerialNumber().toString(16));
            return failure(OCSPRespBuilder.INTERNAL_ERROR);
        }
    }

    private OcspAnswer answer(CertificateID certificateId) {
        final var now = clock.instant();
        final var serialNumber = certificateId.getSerialNumber().toString(16);
        final var subject = findIssuedCertificate(certificateId, serialNumber);
        final var issuer = subject.map(IssuedCertificate::issuer).or(() -> findIntermediate(certificateId, now));
        if (issuer.isEmpty()) {
            logger.debugf("OCSP request about serial %s names an issuer SecureDoc doesn't answer for", serialNumber);
            return failure(OCSPRespBuilder.UNAUTHORIZED);
        }
        final var responder = findUsableResponder(issuer.get(), now);
        if (responder.isEmpty()) {
            return noResponder(issuer.get(), now);
        }
        if (!keyVault.isConfigured()) {
            logger.warn("No PKI master key, so no OCSP answer can be signed");
            return failure(OCSPRespBuilder.TRY_LATER);
        }
        final var revokedAt = subject.map(issued -> issued.certificate().getRevokedAt()).orElse(null);
        final var answerKey = new AnswerKey(issuer.get().getId(), serialNumber, certificateId.getHashAlgOID());
        final var cached = signedAnswers.get(answerKey);
        if (cached != null && cached.isCurrentFor(responder.get().getId(), subject.isPresent(), revokedAt, now)) {
            return cached.answer();
        }
        final var signed = sign(certificateId, subject.map(IssuedCertificate::certificate).orElse(null),
                responder.get(), now);
        remember(answerKey, signed);
        return signed.answer();
    }

    /**
     * The request's one {@code CertID}; empty when the bytes aren't an OCSP
     * request, it names more or fewer than one certificate, or uses a hash
     * other than SHA-1 or SHA-256.
     */
    private Optional<CertificateID> parseSingleCertificateId(byte[] encodedRequest) {
        try {
            final var requests = new OCSPReq(encodedRequest).getRequestList();
            if (requests.length != 1) {
                logger.debugf("Refused an OCSP request naming %d certificates", requests.length);
                return Optional.empty();
            }
            final var certificateId = requests[0].getCertID();
            return SUPPORTED_HASHES.contains(certificateId.getHashAlgOID())
                    ? Optional.of(certificateId)
                    : Optional.empty();
        } catch (IOException | RuntimeException malformed) {
            logger.debugf("Refused a malformed OCSP request: %s", malformed.getMessage());
            return Optional.empty();
        }
    }

    /**
     * The certificate with that serial number whose issuer is the
     * intermediate the request names.
     */
    private Optional<IssuedCertificate> findIssuedCertificate(CertificateID certificateId, String serialNumber) {
        return certificateRepository.listBySerialNumber(serialNumber).stream()
                .filter(certificate -> certificate.getIssuerCertificateId() != null)
                .flatMap(certificate -> certificateRepository.findById(certificate.getIssuerCertificateId())
                        .filter(issuer -> issuer.getCertificateType() == CertificateType.INTERMEDIATE)
                        .filter(issuer -> namesIssuer(certificateId, issuer))
                        .map(issuer -> new IssuedCertificate(certificate, issuer))
                        .stream())
                .findFirst();
    }

    /**
     * For a serial number nobody issued: the valid intermediate the request
     * names, which answers {@code unknown}.
     */
    private Optional<Certificate> findIntermediate(CertificateID certificateId, Instant now) {
        return certificateRepository.listValidAt(CertificateType.INTERMEDIATE, now).stream()
                .filter(intermediate -> namesIssuer(certificateId, intermediate))
                .findFirst();
    }

    private boolean namesIssuer(CertificateID certificateId, Certificate issuer) {
        try {
            return certificateId.matchesIssuer(holderOf(issuer), digestCalculatorProvider);
        } catch (OCSPException exception) {
            throw new IllegalStateException("Could not hash the issuer " + issuer.getId(), exception);
        }
    }

    private Optional<Certificate> findUsableResponder(Certificate intermediate, Instant now) {
        return certificateRepository
                .listByIssuerCertificateIdAndType(intermediate.getId(), CertificateType.OCSP_RESPONDER).stream()
                .filter(responder -> responder.isUsableAt(now))
                .findFirst();
    }

    /**
     * An expired intermediate's leaves have all expired too, so nobody
     * answers for it any more; a valid one is only waiting for the daily job
     * to issue its responder.
     */
    private OcspAnswer noResponder(Certificate intermediate, Instant now) {
        if (now.isAfter(intermediate.getNotAfter())) {
            logger.debugf("Intermediate %s has expired, so SecureDoc no longer answers for it", intermediate.getId());
            return failure(OCSPRespBuilder.UNAUTHORIZED);
        }
        logger.warnf("Intermediate %s has no usable OCSP responder at %s", intermediate.getId(), now);
        return failure(OCSPRespBuilder.TRY_LATER);
    }

    private SignedAnswer sign(CertificateID certificateId, @Nullable Certificate subject, Certificate responder,
                              Instant now) {
        final var thisUpdate = now.truncatedTo(ChronoUnit.SECONDS);
        final var nextUpdate = thisUpdate.plus(Duration.ofHours(VALIDITY_HOURS));
        try {
            final var responderHolder = holderOf(responder);
            final var builder = new BasicOCSPRespBuilder(responderHolder.getSubjectPublicKeyInfo(),
                    digestCalculatorProvider.get(CertificateID.HASH_SHA1));
            builder.addResponse(certificateId, statusOf(subject), Date.from(thisUpdate), Date.from(nextUpdate),
                    null);
            final var signer = new JcaContentSignerBuilder(SIGNATURE_ALGORITHM)
                    .setProvider(provider)
                    .build(keyVault.loadPrivateKey(responder.getId()));
            final var basicResponse = builder.build(signer, new X509CertificateHolder[]{responderHolder},
                    Date.from(thisUpdate));
            final var encoded = new OCSPRespBuilder().build(OCSPRespBuilder.SUCCESSFUL, basicResponse).getEncoded();
            logger.debugf("Signed an OCSP answer about serial %s with responder %s",
                    certificateId.getSerialNumber().toString(16), responder.getId());
            return new SignedAnswer(new OcspAnswer(encoded, true, thisUpdate, nextUpdate), responder.getId(),
                    subject != null, subject == null ? null : subject.getRevokedAt(),
                    thisUpdate.plus(Duration.ofHours(REFRESH_HOURS)));
        } catch (OCSPException | OperatorCreationException | IOException exception) {
            throw new IllegalStateException("Could not sign an OCSP answer with responder " + responder.getId(),
                    exception);
        }
    }

    /**
     * {@code good} for an unrevoked certificate (null in BouncyCastle),
     * {@code revoked} with its time and reason, {@code unknown} when the
     * issuer never issued it.
     */
    @Nullable
    private static CertificateStatus statusOf(@Nullable Certificate subject) {
        if (subject == null) {
            return new UnknownStatus();
        }
        if (subject.getRevokedAt() == null) {
            return CertificateStatus.GOOD;
        }
        final var reason = subject.getRevocationReason() == null
                ? RevocationReason.PRIVILEGE_WITHDRAWN
                : subject.getRevocationReason();
        return new RevokedStatus(new RevokedInfo(new ASN1GeneralizedTime(Date.from(subject.getRevokedAt())),
                CRLReason.lookup(CertificateAuthority.reasonCode(reason))));
    }

    private void remember(AnswerKey answerKey, SignedAnswer signed) {
        if (signedAnswers.size() >= maxCachedAnswers) {
            signedAnswers.clear();
        }
        signedAnswers.put(answerKey, signed);
    }

    private OcspAnswer failure(int status) {
        try {
            return new OcspAnswer(new OCSPRespBuilder().build(status, null).getEncoded(), false, null, null);
        } catch (OCSPException | IOException exception) {
            throw new IllegalStateException("Could not encode OCSP status " + status, exception);
        }
    }

    private static X509CertificateHolder holderOf(Certificate certificate) {
        try {
            return new JcaX509CertificateHolder(PemEncoding.decodeCertificate(certificate.getCertificatePem()));
        } catch (CertificateEncodingException exception) {
            throw new IllegalStateException("Could not read certificate " + certificate.getId(), exception);
        }
    }

    private static DigestCalculatorProvider buildDigestCalculatorProvider(Provider provider) {
        try {
            return new JcaDigestCalculatorProviderBuilder().setProvider(provider).build();
        } catch (OperatorCreationException exception) {
            throw new IllegalStateException("Could not set up SHA-1 and SHA-256 for OCSP", exception);
        }
    }

    private record IssuedCertificate(Certificate certificate, Certificate issuer) {
    }

    private record AnswerKey(UUID issuerId, String serialNumber, ASN1ObjectIdentifier hashAlgorithm) {
    }

    /**
     * A signed answer with what it was signed from.
     *
     * @param known     whether the certificate exists
     * @param revokedAt its revocation time when signed; null when good
     * @param refreshAt when to sign it again even if nothing changed
     */
    private record SignedAnswer(OcspAnswer answer,
                                UUID responderId,
                                boolean known,
                                @Nullable Instant revokedAt,
                                Instant refreshAt) {

        boolean isCurrentFor(UUID currentResponderId, boolean currentlyKnown, @Nullable Instant currentRevokedAt,
                             Instant now) {
            return responderId.equals(currentResponderId)
                    && known == currentlyKnown
                    && Objects.equals(revokedAt, currentRevokedAt)
                    && now.isBefore(refreshAt);
        }
    }
}
