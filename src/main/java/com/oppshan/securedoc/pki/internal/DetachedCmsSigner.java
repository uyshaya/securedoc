package com.oppshan.securedoc.pki.internal;

import jakarta.enterprise.context.ApplicationScoped;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1EncodableVector;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.DERSet;
import org.bouncycastle.asn1.cms.Attribute;
import org.bouncycastle.asn1.cms.AttributeTable;
import org.bouncycastle.asn1.cms.CMSAttributes;
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers;
import org.bouncycastle.asn1.ess.ESSCertIDv2;
import org.bouncycastle.asn1.ess.SigningCertificateV2;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.IssuerSerial;
import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cms.CMSAbsentContent;
import org.bouncycastle.cms.CMSException;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.cert.X509Certificate;
import java.util.List;

/**
 * Makes detached CMS signatures (RFC 5652) over a SHA-256 digest computed
 * elsewhere, in the form PAdES baseline B-B requires of a PDF signature
 * ({@code ETSI.CAdES.detached}): the signed attributes are the content type
 * ({@code id-data}), the message digest and the signing certificate
 * (ESS signing-certificate-v2), with no signing-time attribute, since PAdES
 * takes the signing time from the PDF's signature dictionary. The
 * signature is SHA256withECDSA over those attributes, and the certificates
 * passed in travel inside the CMS so a reader can build the chain.
 *
 * <p>Uses its own {@link BouncyCastleProvider} instance instead of
 * registering one globally.
 */
@ApplicationScoped
public class DetachedCmsSigner {

    private static final String SIGNATURE_ALGORITHM = "SHA256withECDSA";
    private static final String DIGEST_ALGORITHM = "SHA-256";
    private static final int SHA256_DIGEST_LENGTH = 32;

    private final Provider provider = new BouncyCastleProvider();

    /**
     * @param signerKey    the private key of {@code certificates}' first
     *                     entry
     * @param certificates the signer's certificate first, then its issuers
     * @param sha256Digest the SHA-256 digest of the content being signed
     * @return the DER-encoded CMS {@code SignedData}, without the content
     * @throws IllegalArgumentException when the digest isn't 32 bytes or no
     *                                  certificate is given
     */
    public byte[] sign(PrivateKey signerKey, List<X509Certificate> certificates, byte[] sha256Digest) {
        requireSha256Digest(sha256Digest);
        if (certificates.isEmpty()) {
            throw new IllegalArgumentException("The signer's certificate is required");
        }
        final var signerCertificate = certificates.getFirst();
        try {
            final var signedAttributes = signedAttributes(signerCertificate, sha256Digest);
            final var signerInfoGenerator = new JcaSignerInfoGeneratorBuilder(
                    new JcaDigestCalculatorProviderBuilder().setProvider(provider).build())
                    .setSignedAttributeGenerator(parameters -> signedAttributes)
                    .build(new JcaContentSignerBuilder(SIGNATURE_ALGORITHM).setProvider(provider).build(signerKey),
                            signerCertificate);
            final var generator = new CMSSignedDataGenerator();
            generator.addSignerInfoGenerator(signerInfoGenerator);
            generator.addCertificates(new JcaCertStore(certificates));
            return generator.generate(new CMSAbsentContent(), false).getEncoded(ASN1Encoding.DER);
        } catch (GeneralSecurityException | OperatorCreationException | CMSException | IOException exception) {
            throw new IllegalStateException("Could not make the CMS signature", exception);
        }
    }

    private static void requireSha256Digest(byte[] sha256Digest) {
        if (sha256Digest.length != SHA256_DIGEST_LENGTH) {
            throw new IllegalArgumentException("A SHA-256 digest is " + SHA256_DIGEST_LENGTH
                    + " bytes, not " + sha256Digest.length);
        }
    }

    /**
     * The message digest is the one passed in, not one computed by the
     * generator, whose content here is empty.
     */
    private static AttributeTable signedAttributes(X509Certificate signerCertificate, byte[] sha256Digest)
            throws GeneralSecurityException {
        final var attributes = new ASN1EncodableVector();
        attributes.add(new Attribute(CMSAttributes.contentType, new DERSet(CMSObjectIdentifiers.data)));
        attributes.add(new Attribute(CMSAttributes.messageDigest, new DERSet(new DEROctetString(sha256Digest))));
        attributes.add(new Attribute(PKCSObjectIdentifiers.id_aa_signingCertificateV2,
                new DERSet(signingCertificate(signerCertificate))));
        return new AttributeTable(attributes);
    }

    /**
     * Binds the signature to the signer's certificate by its SHA-256 hash
     * and its issuer and serial number, so the certificate can't be swapped
     * for another with the same key.
     */
    private static SigningCertificateV2 signingCertificate(X509Certificate signerCertificate)
            throws GeneralSecurityException {
        final var certificateHash = MessageDigest.getInstance(DIGEST_ALGORITHM)
                .digest(signerCertificate.getEncoded());
        final var issuer = new JcaX509CertificateHolder(signerCertificate).getIssuer();
        final var issuerSerial = new IssuerSerial(new GeneralNames(new GeneralName(issuer)),
                signerCertificate.getSerialNumber());
        return new SigningCertificateV2(new ESSCertIDv2(certificateHash, issuerSerial));
    }
}
