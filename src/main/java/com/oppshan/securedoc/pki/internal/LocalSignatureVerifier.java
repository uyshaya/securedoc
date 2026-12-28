package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.SignatureStatus;
import com.oppshan.securedoc.pki.api.SignatureVerifier;
import com.oppshan.securedoc.pki.api.VerificationOutcome;
import com.oppshan.securedoc.pki.api.VerifyRequest;
import jakarta.annotation.Nullable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.security.GeneralSecurityException;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * In-process {@link SignatureVerifier}. Reads only certificates and public
 * keys; it never opens a private key, so it works without a master key.
 */
@ApplicationScoped
public class LocalSignatureVerifier implements SignatureVerifier {

    private final CertificateRepository certificateRepository;
    private final DetachedCmsVerifier detachedCmsVerifier;
    private final Logger logger;

    @Inject
    public LocalSignatureVerifier(CertificateRepository certificateRepository,
                                  DetachedCmsVerifier detachedCmsVerifier,
                                  Logger logger) {
        this.certificateRepository = certificateRepository;
        this.detachedCmsVerifier = detachedCmsVerifier;
        this.logger = logger;
    }

    @Override
    @Transactional
    public VerificationOutcome verify(VerifyRequest verifyRequest) {
        final var outcome = check(verifyRequest);
        logger.debugf("Signature with leaf %s: %s", verifyRequest.leafCertificateId(), outcome.status());
        return outcome;
    }

    private VerificationOutcome check(VerifyRequest verifyRequest) {
        final var leaf = findOrganizationCertificate(verifyRequest.leafCertificateId(), CertificateType.LEAF,
                verifyRequest.organizationId()).orElse(null);
        if (leaf == null) {
            return VerificationOutcome.failed(SignatureStatus.UNTRUSTED);
        }
        final var leafCertificate = PemEncoding.decodeCertificate(leaf.getCertificatePem());
        if (!detachedCmsVerifier.verifies(verifyRequest.cmsSignature(), verifyRequest.signedContentDigest(),
                leafCertificate)) {
            return VerificationOutcome.failed(SignatureStatus.INVALID_SIGNATURE);
        }
        final var chain = findTrustedChain(leaf, leafCertificate, verifyRequest).orElse(null);
        if (chain == null) {
            return VerificationOutcome.failed(SignatureStatus.UNTRUSTED);
        }
        final var approverName = SubjectNames.approverOf(leafCertificate).orElse(null);
        if (isRevoked(chain, verifyRequest.signedAt())) {
            return new VerificationOutcome(SignatureStatus.REVOKED, approverName);
        }
        return new VerificationOutcome(SignatureStatus.VALID, approverName);
    }

    private Optional<Certificate> findOrganizationCertificate(@Nullable UUID certificateId,
                                                              CertificateType certificateType,
                                                              UUID organizationId) {
        return findCertificate(certificateId, certificateType)
                .filter(certificate -> organizationId.equals(certificate.getOrganizationId()));
    }

    private Optional<Certificate> findCertificate(@Nullable UUID certificateId, CertificateType certificateType) {
        if (certificateId == null) {
            return Optional.empty();
        }
        return certificateRepository.findById(certificateId)
                .filter(certificate -> certificate.getCertificateType() == certificateType);
    }

    /**
     * The leaf's intermediate, of the same organization, and that
     * intermediate's root, when the three pass PKIX path validation at the
     * signing time with the root as the trust anchor.
     */
    private Optional<Chain> findTrustedChain(Certificate leaf, X509Certificate leafCertificate,
                                             VerifyRequest verifyRequest) {
        final var intermediate = findOrganizationCertificate(leaf.getIssuerCertificateId(),
                CertificateType.INTERMEDIATE, verifyRequest.organizationId()).orElse(null);
        if (intermediate == null) {
            return Optional.empty();
        }
        final var root = findCertificate(intermediate.getIssuerCertificateId(), CertificateType.ROOT).orElse(null);
        if (root == null) {
            return Optional.empty();
        }
        final var intermediateCertificate = PemEncoding.decodeCertificate(intermediate.getCertificatePem());
        final var rootCertificate = PemEncoding.decodeCertificate(root.getCertificatePem());
        if (!pathValidates(List.of(leafCertificate, intermediateCertificate), rootCertificate,
                verifyRequest.signedAt())) {
            return Optional.empty();
        }
        return Optional.of(new Chain(leaf, intermediate, root));
    }

    /**
     * Signatures, issuer names, CA constraints and each certificate's
     * validity at {@code moment}. Revocation is checked separately, against
     * the stored revocation fields.
     */
    private boolean pathValidates(List<X509Certificate> path, X509Certificate rootCertificate, Instant moment) {
        try {
            final var certificatePath = CertificateFactory.getInstance("X.509").generateCertPath(path);
            final var parameters = new PKIXParameters(Set.of(new TrustAnchor(rootCertificate, null)));
            parameters.setRevocationEnabled(false);
            parameters.setDate(Date.from(moment));
            CertPathValidator.getInstance("PKIX").validate(certificatePath, parameters);
            return true;
        } catch (GeneralSecurityException invalidPath) {
            logger.debugf("Chain of leaf %s doesn't validate at %s: %s",
                    path.getFirst().getSerialNumber(), moment, invalidPath.getMessage());
            return false;
        }
    }

    /**
     * A revoked leaf stands for exactly this document, so it always fails.
     * A revoked CA fails only documents signed at or after its compromise.
     */
    private static boolean isRevoked(Chain chain, Instant signedAt) {
        return chain.leaf().getRevokedAt() != null
                || revokedBy(chain.intermediate(), signedAt)
                || revokedBy(chain.root(), signedAt);
    }

    /**
     * Whether {@code certificate} was compromised at or before
     * {@code signedAt}; without a compromise time, whether it was revoked
     * at or before then.
     */
    private static boolean revokedBy(Certificate certificate, Instant signedAt) {
        if (certificate.getRevokedAt() == null) {
            return false;
        }
        final var cutOff = certificate.getCompromisedAt() != null
                ? certificate.getCompromisedAt()
                : certificate.getRevokedAt();
        return !cutOff.isAfter(signedAt);
    }

    private record Chain(Certificate leaf, Certificate intermediate, Certificate root) {
    }
}
