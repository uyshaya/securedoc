package com.oppshan.securedoc.testing;

import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.CMSSignerDigestMismatchException;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.security.Provider;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks detached CMS signatures in tests the way a PDF reader does: the
 * signer's message digest must match the content and the signature must
 * verify with the given certificate.
 */
public final class CmsSignatures {

    private static final Provider PROVIDER = new BouncyCastleProvider();

    private CmsSignatures() {
    }

    /**
     * @return whether {@code cmsSignature}'s one signer signed
     *         {@code content} with {@code signerCertificate}'s key; false
     *         as well when the content's digest doesn't match the signed one
     */
    public static boolean verifies(byte[] cmsSignature, byte[] content, X509Certificate signerCertificate)
            throws Exception {
        final var verifier = new JcaSimpleSignerInfoVerifierBuilder().setProvider(PROVIDER).build(signerCertificate);
        try {
            return onlySigner(cmsSignature, content).verify(verifier);
        } catch (CMSSignerDigestMismatchException digestMismatch) {
            return false;
        }
    }

    /**
     * The one signer of a detached CMS signature over {@code content}.
     */
    public static SignerInformation onlySigner(byte[] cmsSignature, byte[] content) throws Exception {
        final var signers = new CMSSignedData(new CMSProcessableByteArray(content), cmsSignature)
                .getSignerInfos().getSigners();
        if (signers.size() != 1) {
            throw new AssertionError("Expected one signer, found " + signers.size());
        }
        return signers.iterator().next();
    }

    /**
     * The certificates the CMS signature carries, in its own order.
     */
    public static List<X509Certificate> certificates(byte[] cmsSignature) throws Exception {
        final var converter = new JcaX509CertificateConverter().setProvider(PROVIDER);
        final var certificates = new ArrayList<X509Certificate>();
        for (final X509CertificateHolder holder : new CMSSignedData(cmsSignature).getCertificates()
                .getMatches(null)) {
            certificates.add(converter.getCertificate(holder));
        }
        return certificates;
    }
}
