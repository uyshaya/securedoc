package com.oppshan.securedoc.pki.internal;

import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class DetachedCmsVerifierTest {

    private static final Instant NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final URI REVOCATION_LIST = URI.create("https://securedoc.example/pki/crl/issuer.crl");
    private static final byte[] CONTENT = "the bytes a PDF signature covers".getBytes(StandardCharsets.UTF_8);
    private static final Provider PROVIDER = new BouncyCastleProvider();

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();
    private final DetachedCmsSigner detachedCmsSigner = new DetachedCmsSigner();
    private final DetachedCmsVerifier detachedCmsVerifier = new DetachedCmsVerifier();

    private KeyPair intermediateKeyPair;
    private X509Certificate intermediateCertificate;
    private KeyPair leafKeyPair;
    private X509Certificate leafCertificate;

    @BeforeEach
    void issueChain() {
        final var rootKeyPair = certificateAuthority.generateKeyPair();
        final var rootCertificate = certificateAuthority.issueRoot(rootKeyPair, SubjectNames.platformRoot(),
                NOT_BEFORE, Instant.parse("2046-01-01T00:00:00Z"));
        intermediateKeyPair = certificateAuthority.generateKeyPair();
        intermediateCertificate = certificateAuthority.issueIntermediate(intermediateKeyPair.getPublic(),
                SubjectNames.intermediate("Barangay San Roque", 2026), rootKeyPair.getPrivate(), rootCertificate,
                NOT_BEFORE, NOT_AFTER, REVOCATION_LIST);
        leafKeyPair = certificateAuthority.generateKeyPair();
        leafCertificate = issueLeaf(leafKeyPair);
    }

    @Test
    void verifies_aSignatureOverTheDigestWithTheLeaf() {
        assertThat(detachedCmsVerifier.verifies(sign(sha256(CONTENT)), sha256(CONTENT), leafCertificate), is(true));
    }

    @Test
    void verifies_ignoresZeroPaddingAfterTheSignature() {
        final var padded = Arrays.copyOf(sign(sha256(CONTENT)), 9000);

        assertThat(detachedCmsVerifier.verifies(padded, sha256(CONTENT), leafCertificate), is(true));
    }

    @Test
    void verifies_failsForAnotherDigest() {
        final var otherDigest = sha256("other bytes".getBytes(StandardCharsets.UTF_8));

        assertThat(detachedCmsVerifier.verifies(sign(sha256(CONTENT)), otherDigest, leafCertificate), is(false));
    }

    @Test
    void verifies_failsForAnotherKeysCertificate() {
        final var otherLeaf = issueLeaf(certificateAuthority.generateKeyPair());

        assertThat(detachedCmsVerifier.verifies(sign(sha256(CONTENT)), sha256(CONTENT), otherLeaf), is(false));
    }

    @Test
    void verifies_failsForAnotherCertificateOfTheSameKey() {
        final var sameKeyOtherCertificate = issueLeaf(leafKeyPair);

        assertThat(detachedCmsVerifier.verifies(sign(sha256(CONTENT)), sha256(CONTENT), sameKeyOtherCertificate),
                is(false));
    }

    @Test
    void verifies_failsWithoutTheSigningCertificateAttribute() throws Exception {
        final var withoutSigningCertificate = standardSignature("SHA256withECDSA", false, 1);

        assertThat(detachedCmsVerifier.verifies(withoutSigningCertificate, sha256(CONTENT), leafCertificate),
                is(false));
    }

    @Test
    void verifies_failsWithoutSignedAttributes() throws Exception {
        final var directSignature = standardSignature("SHA256withECDSA", true, 1);

        assertThat(detachedCmsVerifier.verifies(directSignature, sha256(CONTENT), leafCertificate), is(false));
    }

    @Test
    void verifies_failsForAnotherDigestAlgorithm() throws Exception {
        final var sha384Signature = standardSignature("SHA384withECDSA", false, 1);

        assertThat(detachedCmsVerifier.verifies(sha384Signature, sha256(CONTENT), leafCertificate), is(false));
    }

    @Test
    void verifies_failsWithTwoSigners() throws Exception {
        final var twoSigners = standardSignature("SHA256withECDSA", false, 2);

        assertThat(detachedCmsVerifier.verifies(twoSigners, sha256(CONTENT), leafCertificate), is(false));
    }

    @Test
    void verifies_failsForBytesThatAreNotCms() {
        final var notCms = "not a signature".getBytes(StandardCharsets.UTF_8);

        assertThat(detachedCmsVerifier.verifies(notCms, sha256(CONTENT), leafCertificate), is(false));
    }

    @Test
    void verifies_failsForAnEmptySignature() {
        assertThat(detachedCmsVerifier.verifies(new byte[0], sha256(CONTENT), leafCertificate), is(false));
    }

    private byte[] sign(byte[] digest) {
        return detachedCmsSigner.sign(leafKeyPair.getPrivate(), List.of(leafCertificate), digest);
    }

    private X509Certificate issueLeaf(KeyPair keyPair) {
        return certificateAuthority.issueLeaf(keyPair.getPublic(),
                SubjectNames.leaf("Barangay San Roque", "REQ-2026-0001", "Maria Santos"),
                intermediateKeyPair.getPrivate(), intermediateCertificate, NOT_BEFORE, NOT_AFTER, REVOCATION_LIST, null);
    }

    /**
     * A detached CMS signature over {@link #CONTENT} with BouncyCastle's
     * standard attributes (no signing-certificate-v2), or none at all for a
     * direct signature, by {@code signerCount} signers using the leaf key.
     */
    private byte[] standardSignature(String algorithm, boolean directSignature, int signerCount) throws Exception {
        final var generator = new CMSSignedDataGenerator();
        for (int signer = 0; signer < signerCount; signer++) {
            generator.addSignerInfoGenerator(new JcaSignerInfoGeneratorBuilder(
                    new JcaDigestCalculatorProviderBuilder().setProvider(PROVIDER).build())
                    .setDirectSignature(directSignature)
                    .build(new JcaContentSignerBuilder(algorithm).setProvider(PROVIDER)
                            .build(leafKeyPair.getPrivate()), leafCertificate));
        }
        generator.addCertificates(new JcaCertStore(List.of(leafCertificate)));
        return generator.generate(new CMSProcessableByteArray(CONTENT), false).getEncoded();
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
