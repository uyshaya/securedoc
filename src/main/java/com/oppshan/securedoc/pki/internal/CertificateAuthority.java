package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.RevocationReason;
import jakarta.annotation.Nullable;
import jakarta.enterprise.context.ApplicationScoped;
import org.bouncycastle.asn1.ASN1GeneralizedTime;
import org.bouncycastle.asn1.DERNull;
import org.bouncycastle.asn1.ocsp.OCSPObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AccessDescription;
import org.bouncycastle.asn1.x509.AuthorityInformationAccess;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.CRLDistPoint;
import org.bouncycastle.asn1.x509.CRLNumber;
import org.bouncycastle.asn1.x509.CRLReason;
import org.bouncycastle.asn1.x509.DistributionPoint;
import org.bouncycastle.asn1.x509.DistributionPointName;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.Extensions;
import org.bouncycastle.asn1.x509.ExtensionsGenerator;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.CertIOException;
import org.bouncycastle.cert.X509v2CRLBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CRLConverter;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509CRL;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Date;
import java.util.List;

/**
 * Issues the certificates of the chain: the self-signed SecureDoc root, an
 * intermediate per organization signed by the root, and per-document leaves
 * signed by an intermediate. All keys are EC P-256 and everything is signed
 * with SHA256withECDSA. Every certificate a CA signs names, as its CRL
 * distribution point, where that CA publishes its revocation list.
 *
 * <p>Uses its own {@link BouncyCastleProvider} instance instead of
 * registering one globally. Validity instants are encoded at second
 * precision, so callers should pass whole seconds.
 */
@ApplicationScoped
public class CertificateAuthority {

    private static final String KEY_ALGORITHM = "EC";
    private static final String CURVE = "secp256r1";
    private static final String SIGNATURE_ALGORITHM = "SHA256withECDSA";
    // 159 random bits keep the serial positive and within the 20-octet limit.
    private static final int SERIAL_NUMBER_BITS = 159;

    private final Provider provider = new BouncyCastleProvider();
    private final SecureRandom secureRandom = new SecureRandom();

    public KeyPair generateKeyPair() {
        try {
            final var generator = KeyPairGenerator.getInstance(KEY_ALGORITHM, provider);
            generator.initialize(new ECGenParameterSpec(CURVE), secureRandom);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not generate a P-256 key pair", exception);
        }
    }

    /**
     * Self-signed root: a CA that may sign intermediates and revocation
     * lists. Path length 1 lets it sign intermediates that sign only leaves.
     */
    public X509Certificate issueRoot(KeyPair rootKeyPair, X500Name subject, Instant notBefore, Instant notAfter) {
        return buildCertificate(new CertificateTemplate(
                subject,
                rootKeyPair.getPrivate(),
                rootKeyPair.getPublic(),
                subject,
                rootKeyPair.getPublic(),
                notBefore,
                notAfter,
                new BasicConstraints(1),
                new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign),
                null,
                null,
                false));
    }

    /**
     * Intermediate signed by the root: a CA with path length 0, so it may
     * issue leaves but no further CAs.
     *
     * @param rootRevocationList where the root's revocation list is published
     */
    public X509Certificate issueIntermediate(PublicKey intermediatePublicKey,
                                             X500Name subject,
                                             PrivateKey rootPrivateKey,
                                             X509Certificate rootCertificate,
                                             Instant notBefore,
                                             Instant notAfter,
                                             URI rootRevocationList) {
        return buildCertificate(new CertificateTemplate(
                issuerNameOf(rootCertificate),
                rootPrivateKey,
                rootCertificate.getPublicKey(),
                subject,
                intermediatePublicKey,
                notBefore,
                notAfter,
                new BasicConstraints(0),
                new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign),
                rootRevocationList,
                null,
                false));
    }

    /**
     * End-entity leaf signed by the intermediate: not a CA, and its key may
     * only make signatures the signer can't later deny.
     *
     * @param intermediateRevocationList where the intermediate's revocation
     *                                   list is published
     * @param ocspResponder              where OCSP answers about it are
     *                                   given, written as its Authority
     *                                   Information Access; null for none
     */
    public X509Certificate issueLeaf(PublicKey leafPublicKey,
                                     X500Name subject,
                                     PrivateKey intermediatePrivateKey,
                                     X509Certificate intermediateCertificate,
                                     Instant notBefore,
                                     Instant notAfter,
                                     URI intermediateRevocationList,
                                     @Nullable URI ocspResponder) {
        return buildCertificate(new CertificateTemplate(
                issuerNameOf(intermediateCertificate),
                intermediatePrivateKey,
                intermediateCertificate.getPublicKey(),
                subject,
                leafPublicKey,
                notBefore,
                notAfter,
                new BasicConstraints(false),
                new KeyUsage(KeyUsage.digitalSignature | KeyUsage.nonRepudiation),
                intermediateRevocationList,
                ocspResponder,
                false));
    }

    /**
     * OCSP responder signed by the intermediate: not a CA, its key may only
     * sign OCSP answers about the intermediate's certificates (extended key
     * usage {@code id-kp-OCSPSigning}), and it carries
     * {@code id-pkix-ocsp-nocheck}, so checkers don't ask about the
     * responder itself. Hence no revocation list either; keep it
     * short-lived.
     */
    public X509Certificate issueOcspResponder(PublicKey responderPublicKey,
                                              X500Name subject,
                                              PrivateKey intermediatePrivateKey,
                                              X509Certificate intermediateCertificate,
                                              Instant notBefore,
                                              Instant notAfter) {
        return buildCertificate(new CertificateTemplate(
                issuerNameOf(intermediateCertificate),
                intermediatePrivateKey,
                intermediateCertificate.getPublicKey(),
                subject,
                responderPublicKey,
                notBefore,
                notAfter,
                new BasicConstraints(false),
                new KeyUsage(KeyUsage.digitalSignature),
                null,
                null,
                true));
    }

    /**
     * The CA's revocation list: one entry per revoked certificate it issued,
     * with the reason code and, for a key compromise, the invalidity date.
     * Carries the CA's key identifier and a CRL number, and is signed with
     * SHA256withECDSA.
     *
     * @param thisUpdate whole seconds
     * @param nextUpdate whole seconds
     * @param crlNumber  larger than that of any list this CA signed before
     */
    public X509CRL issueRevocationList(X509Certificate issuerCertificate,
                                       PrivateKey issuerPrivateKey,
                                       List<RevokedEntry> revokedEntries,
                                       Instant thisUpdate,
                                       Instant nextUpdate,
                                       BigInteger crlNumber) {
        try {
            final var builder = new X509v2CRLBuilder(issuerNameOf(issuerCertificate), Date.from(thisUpdate));
            builder.setNextUpdate(Date.from(nextUpdate));
            builder.addExtension(Extension.authorityKeyIdentifier, false,
                    new JcaX509ExtensionUtils().createAuthorityKeyIdentifier(issuerCertificate.getPublicKey()));
            builder.addExtension(Extension.cRLNumber, false, new CRLNumber(crlNumber));
            for (final var revokedEntry : revokedEntries) {
                builder.addCRLEntry(revokedEntry.serialNumber(), Date.from(revokedEntry.revokedAt()),
                        entryExtensions(revokedEntry));
            }
            final var signer = new JcaContentSignerBuilder(SIGNATURE_ALGORITHM)
                    .setProvider(provider)
                    .build(issuerPrivateKey);
            return new JcaX509CRLConverter()
                    .setProvider(provider)
                    .getCRL(builder.build(signer));
        } catch (GeneralSecurityException | IOException | OperatorCreationException exception) {
            throw new IllegalStateException("Could not sign the revocation list of "
                    + issuerCertificate.getSubjectX500Principal(), exception);
        }
    }

    private static Extensions entryExtensions(RevokedEntry revokedEntry) throws IOException {
        final var extensions = new ExtensionsGenerator();
        extensions.addExtension(Extension.reasonCode, false, CRLReason.lookup(reasonCode(revokedEntry.reason())));
        if (revokedEntry.compromisedAt() != null) {
            extensions.addExtension(Extension.invalidityDate, false,
                    new ASN1GeneralizedTime(Date.from(revokedEntry.compromisedAt())));
        }
        return extensions.generate();
    }

    static int reasonCode(RevocationReason reason) {
        return switch (reason) {
            case KEY_COMPROMISE -> CRLReason.keyCompromise;
            case SUPERSEDED -> CRLReason.superseded;
            case CESSATION_OF_OPERATION -> CRLReason.cessationOfOperation;
            case PRIVILEGE_WITHDRAWN -> CRLReason.privilegeWithdrawn;
        };
    }

    /**
     * The issuer's subject exactly as encoded in its certificate. Rebuilding
     * it from {@code X500Principal}'s RFC 2253 string reorders the RDNs, and
     * the child's issuer would no longer byte-match the parent's subject.
     */
    private static X500Name issuerNameOf(X509Certificate issuerCertificate) {
        try {
            return new JcaX509CertificateHolder(issuerCertificate).getSubject();
        } catch (CertificateEncodingException exception) {
            throw new IllegalStateException("Could not read the issuer certificate's subject", exception);
        }
    }

    private static CRLDistPoint revocationListPoint(URI revocationList) {
        final var location = new GeneralNames(
                new GeneralName(GeneralName.uniformResourceIdentifier, revocationList.toString()));
        return new CRLDistPoint(new DistributionPoint[]{
                new DistributionPoint(new DistributionPointName(location), null, null)
        });
    }

    private static AuthorityInformationAccess ocspResponderAccess(URI ocspResponder) {
        return new AuthorityInformationAccess(new AccessDescription(AccessDescription.id_ad_ocsp,
                new GeneralName(GeneralName.uniformResourceIdentifier, ocspResponder.toString())));
    }

    private X509Certificate buildCertificate(CertificateTemplate template) {
        try {
            final var extensionUtils = new JcaX509ExtensionUtils();
            final var builder = new JcaX509v3CertificateBuilder(
                    template.issuer(),
                    new BigInteger(SERIAL_NUMBER_BITS, secureRandom),
                    Date.from(template.notBefore()),
                    Date.from(template.notAfter()),
                    template.subject(),
                    template.subjectPublicKey());

            builder.addExtension(Extension.basicConstraints, true, template.basicConstraints());
            builder.addExtension(Extension.keyUsage, true, template.keyUsage());
            builder.addExtension(Extension.subjectKeyIdentifier, false,
                    extensionUtils.createSubjectKeyIdentifier(template.subjectPublicKey()));
            builder.addExtension(Extension.authorityKeyIdentifier, false,
                    extensionUtils.createAuthorityKeyIdentifier(template.issuerPublicKey()));
            if (template.revocationList() != null) {
                builder.addExtension(Extension.cRLDistributionPoints, false,
                        revocationListPoint(template.revocationList()));
            }
            if (template.ocspResponder() != null) {
                builder.addExtension(Extension.authorityInfoAccess, false,
                        ocspResponderAccess(template.ocspResponder()));
            }
            if (template.ocspSigning()) {
                builder.addExtension(Extension.extendedKeyUsage, false,
                        new ExtendedKeyUsage(KeyPurposeId.id_kp_OCSPSigning));
                builder.addExtension(OCSPObjectIdentifiers.id_pkix_ocsp_nocheck, false, DERNull.INSTANCE);
            }

            final var signer = new JcaContentSignerBuilder(SIGNATURE_ALGORITHM)
                    .setProvider(provider)
                    .build(template.issuerPrivateKey());
            return new JcaX509CertificateConverter()
                    .setProvider(provider)
                    .getCertificate(builder.build(signer));
        } catch (GeneralSecurityException | CertIOException | OperatorCreationException exception) {
            throw new IllegalStateException("Could not issue a certificate for " + template.subject(), exception);
        }
    }

    private record CertificateTemplate(X500Name issuer,
                                       PrivateKey issuerPrivateKey,
                                       PublicKey issuerPublicKey,
                                       X500Name subject,
                                       PublicKey subjectPublicKey,
                                       Instant notBefore,
                                       Instant notAfter,
                                       BasicConstraints basicConstraints,
                                       KeyUsage keyUsage,
                                       // null for the root, which no CA above it revokes,
                                       // and for an OCSP responder, which is never checked
                                       @Nullable URI revocationList,
                                       // set on leaves: where their issuer answers OCSP
                                       @Nullable URI ocspResponder,
                                       boolean ocspSigning) {
    }
}
