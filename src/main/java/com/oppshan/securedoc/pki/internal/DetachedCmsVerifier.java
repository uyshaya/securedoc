package com.oppshan.securedoc.pki.internal;

import jakarta.enterprise.context.ApplicationScoped;
import org.bouncycastle.asn1.ASN1OctetString;
import org.bouncycastle.asn1.cms.AttributeTable;
import org.bouncycastle.asn1.cms.CMSAttributes;
import org.bouncycastle.asn1.ess.ESSCertIDv2;
import org.bouncycastle.asn1.ess.SigningCertificateV2;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.bouncycastle.cms.CMSException;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.Provider;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.util.Optional;

/**
 * Checks a detached CMS signature, as {@link DetachedCmsSigner} makes it,
 * against a SHA-256 digest computed elsewhere and a known signer
 * certificate. Malformed input fails the check rather than throwing.
 *
 * <p>Uses its own {@link BouncyCastleProvider} instance instead of
 * registering one globally.
 */
@ApplicationScoped
public class DetachedCmsVerifier {

    private static final String SIGNATURE_ALGORITHM = "SHA256withECDSA";
    private static final String DIGEST_ALGORITHM = "SHA-256";

    private final Provider provider = new BouncyCastleProvider();

    /**
     * @param cmsSignature      the DER-encoded CMS {@code SignedData};
     *                          trailing zero padding is ignored
     * @param sha256Digest      the digest of the content it should cover
     * @param signerCertificate the certificate it should be signed with
     * @return whether the signature has exactly one signer, using
     * ecdsa-with-SHA256 over SHA-256, whose message digest is
     * {@code sha256Digest}, whose signing-certificate-v2 names
     * {@code signerCertificate} by its SHA-256 hash, and whose
     * signature verifies with that certificate's public key
     */
    public boolean verifies(byte[] cmsSignature, byte[] sha256Digest, X509Certificate signerCertificate) {
        final var signer = onlySigner(cmsSignature).orElse(null);
        if (signer == null || signer.getSignedAttributes() == null) {
            return false;
        }
        return usesEcdsaWithSha256(signer)
                && digestMatches(signer.getSignedAttributes(), sha256Digest)
                && namesCertificate(signer.getSignedAttributes(), signerCertificate)
                && signatureVerifies(signer, signerCertificate);
    }

    private static Optional<SignerInformation> onlySigner(byte[] cmsSignature) {
        try {
            final var signers = new CMSSignedData(cmsSignature).getSignerInfos().getSigners();
            return signers.size() == 1 ? Optional.of(signers.iterator().next()) : Optional.empty();
        } catch (CMSException | RuntimeException malformed) {
            // Untrusted bytes: BouncyCastle reports bad structure as runtime exceptions too.
            return Optional.empty();
        }
    }

    private static boolean usesEcdsaWithSha256(SignerInformation signer) {
        return NISTObjectIdentifiers.id_sha256.getId().equals(signer.getDigestAlgOID())
                && X9ObjectIdentifiers.ecdsa_with_SHA256.getId().equals(signer.getEncryptionAlgOID());
    }

    private static boolean digestMatches(AttributeTable signedAttributes, byte[] sha256Digest) {
        final var attribute = signedAttributes.get(CMSAttributes.messageDigest);
        if (attribute == null || attribute.getAttrValues().size() != 1) {
            return false;
        }
        final var signedDigest = ASN1OctetString.getInstance(attribute.getAttrValues().getObjectAt(0)).getOctets();
        return MessageDigest.isEqual(signedDigest, sha256Digest);
    }

    /**
     * The first certificate id is the signer's, per RFC 5035.
     */
    private boolean namesCertificate(AttributeTable signedAttributes, X509Certificate signerCertificate) {
        final var attribute = signedAttributes.get(PKCSObjectIdentifiers.id_aa_signingCertificateV2);
        if (attribute == null || attribute.getAttrValues().size() != 1) {
            return false;
        }
        try {
            final var certificateIds = SigningCertificateV2.getInstance(attribute.getAttrValues().getObjectAt(0))
                    .getCerts();
            if (certificateIds.length == 0) {
                return false;
            }
            final ESSCertIDv2 signerId = certificateIds[0];
            final var expectedHash = MessageDigest.getInstance(DIGEST_ALGORITHM, provider)
                    .digest(signerCertificate.getEncoded());
            return NISTObjectIdentifiers.id_sha256.equals(signerId.getHashAlgorithm().getAlgorithm())
                    && MessageDigest.isEqual(signerId.getCertHash(), expectedHash);
        } catch (GeneralSecurityException | IllegalArgumentException malformed) {
            return false;
        }
    }

    private boolean signatureVerifies(SignerInformation signer, X509Certificate signerCertificate) {
        try {
            final var signature = Signature.getInstance(SIGNATURE_ALGORITHM, provider);
            signature.initVerify(signerCertificate.getPublicKey());
            signature.update(signer.getEncodedSignedAttributes());
            return signature.verify(signer.getSignature());
        } catch (GeneralSecurityException | IOException malformed) {
            return false;
        }
    }
}
