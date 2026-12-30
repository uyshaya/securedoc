package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.DocumentSigner;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.SignRequest;
import com.oppshan.securedoc.pki.api.SignatureResult;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.UUID;

/**
 * In-process {@link DocumentSigner}. Each document gets its own leaf,
 * issued by the organization's intermediate; the leaf's key makes the
 * document's CMS signature ({@link DetachedCmsSigner}) and is then dropped,
 * never stored. The leaf's row is
 * written in its own transaction ({@code REQUIRES_NEW}), as it would be
 * behind a remote call.
 */
@ApplicationScoped
public class LocalDocumentSigner implements DocumentSigner {

    private static final int SHA256_DIGEST_LENGTH = 32;

    private final CertificateRepository certificateRepository;
    private final CertificateAuthority certificateAuthority;
    private final DetachedCmsSigner detachedCmsSigner;
    private final CrlDistributionPoints crlDistributionPoints;
    private final OcspAddress ocspAddress;
    private final KeyVault keyVault;
    private final Logger logger;

    @Inject
    public LocalDocumentSigner(CertificateRepository certificateRepository,
                               CertificateAuthority certificateAuthority,
                               DetachedCmsSigner detachedCmsSigner,
                               CrlDistributionPoints crlDistributionPoints,
                               OcspAddress ocspAddress,
                               KeyVault keyVault,
                               Logger logger) {
        this.certificateRepository = certificateRepository;
        this.certificateAuthority = certificateAuthority;
        this.detachedCmsSigner = detachedCmsSigner;
        this.crlDistributionPoints = crlDistributionPoints;
        this.ocspAddress = ocspAddress;
        this.keyVault = keyVault;
        this.logger = logger;
    }

    @Override
    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public SignatureResult sign(SignRequest signRequest) {
        logger.tracef("Signing document %s for organization %s",
                signRequest.documentReference(), signRequest.organizationId());
        requireSha256Digest(signRequest.sha256Digest());
        requireMasterKey();
        final var intermediate = requireUsableIntermediate(signRequest);
        final var issuerCertificate = requireIssuerCertificate(intermediate);
        final var intermediateKey = openIntermediateKey(intermediate);
        final var intermediateCertificate = PemEncoding.decodeCertificate(intermediate.getCertificatePem());

        final var leafKeyPair = certificateAuthority.generateKeyPair();
        final var leafCertificate = issueLeaf(intermediate, intermediateCertificate, intermediateKey,
                leafKeyPair.getPublic(), signRequest);
        final var cmsSignature = detachedCmsSigner.sign(leafKeyPair.getPrivate(),
                List.of(leafCertificate, intermediateCertificate, issuerCertificate), signRequest.sha256Digest());
        final var leaf = certificateRepository.insert(Certificate.issued(signRequest.organizationId(),
                CertificateType.LEAF, leafCertificate, intermediate.getId(), signRequest.signedAt()));

        logger.debugf("Signed document %s with leaf %s under intermediate %s",
                signRequest.documentReference(), leaf.getId(), intermediate.getId());
        return new SignatureResult(cmsSignature, leaf.getId(), signRequest.signedAt());
    }

    private static void requireSha256Digest(byte[] sha256Digest) {
        if (sha256Digest.length != SHA256_DIGEST_LENGTH) {
            throw new IllegalArgumentException("A SHA-256 digest is " + SHA256_DIGEST_LENGTH
                    + " bytes, not " + sha256Digest.length);
        }
    }

    private void requireMasterKey() {
        if (!keyVault.isConfigured()) {
            throw new PkiException(PkiException.Code.ROOT_NOT_CONFIGURED,
                    "This server has no PKI master key, so it can't open signing keys");
        }
    }

    /**
     * The newest intermediate that can sign at the signing time. Without one
     * (none set up, or each expired, not yet valid, retired or revoked) the
     * owner has to set signing up, so it's {@code NOT_SET_UP}.
     */
    private Certificate requireUsableIntermediate(SignRequest signRequest) {
        final var organizationId = signRequest.organizationId();
        return certificateRepository
                .listActiveByOrganizationIdAndType(organizationId, CertificateType.INTERMEDIATE).stream()
                .filter(certificate -> certificate.isUsableAt(signRequest.signedAt()))
                .findFirst()
                .orElseThrow(() -> new PkiException(PkiException.Code.NOT_SET_UP,
                        "Organization " + organizationId + " has no intermediate usable at " + signRequest.signedAt()));
    }

    private PrivateKey openIntermediateKey(Certificate intermediate) {
        try {
            return keyVault.loadPrivateKey(intermediate.getId());
        } catch (IllegalStateException exception) {
            throw new PkiException(PkiException.Code.INTERMEDIATE_UNUSABLE,
                    "The key of intermediate " + intermediate.getId() + " doesn't open", exception);
        }
    }

    /**
     * The certificate that signed the intermediate (the SecureDoc root),
     * carried in the signature so a PDF reader can build the whole chain.
     */
    private X509Certificate requireIssuerCertificate(Certificate intermediate) {
        return certificateRepository.findById(intermediate.getIssuerCertificateId())
                .map(issuer -> PemEncoding.decodeCertificate(issuer.getCertificatePem()))
                .orElseThrow(() -> new PkiException(PkiException.Code.INTERMEDIATE_UNUSABLE,
                        "The issuer " + intermediate.getIssuerCertificateId() + " of intermediate "
                                + intermediate.getId() + " is missing"));
    }

    /**
     * Valid from the signing time until the intermediate expires. Its
     * organization name is the intermediate's own, so the two always agree.
     */
    private X509Certificate issueLeaf(Certificate intermediate,
                                      X509Certificate intermediateCertificate,
                                      PrivateKey intermediateKey,
                                      PublicKey leafPublicKey,
                                      SignRequest signRequest) {
        final var subject = SubjectNames.leaf(SubjectNames.organizationOf(intermediateCertificate),
                signRequest.documentReference(), signRequest.approverName());
        return certificateAuthority.issueLeaf(leafPublicKey, subject, intermediateKey, intermediateCertificate,
                signRequest.signedAt(), intermediate.getNotAfter(),
                crlDistributionPoints.forIssuer(intermediate.getId()), ocspAddress.responder());
    }
}
