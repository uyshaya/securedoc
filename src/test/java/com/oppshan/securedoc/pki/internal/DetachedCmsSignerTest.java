package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.testing.CmsSignatures;
import org.bouncycastle.asn1.ASN1OctetString;
import org.bouncycastle.asn1.cms.CMSAttributes;
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers;
import org.bouncycastle.asn1.ess.SigningCertificateV2;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.bouncycastle.cms.CMSSignedData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DetachedCmsSignerTest {

    private static final Instant NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final URI REVOCATION_LIST = URI.create("https://securedoc.example/pki/crl/issuer.crl");
    private static final byte[] CONTENT = "the bytes a PDF signature covers".getBytes(StandardCharsets.UTF_8);

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();
    private final DetachedCmsSigner detachedCmsSigner = new DetachedCmsSigner();

    private KeyPair leafKeyPair;
    private X509Certificate leafCertificate;
    private X509Certificate intermediateCertificate;
    private X509Certificate rootCertificate;

    @BeforeEach
    void issueChain() {
        final var rootKeyPair = certificateAuthority.generateKeyPair();
        rootCertificate = certificateAuthority.issueRoot(rootKeyPair, SubjectNames.platformRoot(),
                NOT_BEFORE, Instant.parse("2046-01-01T00:00:00Z"));
        final var intermediateKeyPair = certificateAuthority.generateKeyPair();
        intermediateCertificate = certificateAuthority.issueIntermediate(intermediateKeyPair.getPublic(),
                SubjectNames.intermediate("Barangay San Roque", 2026), rootKeyPair.getPrivate(), rootCertificate,
                NOT_BEFORE, NOT_AFTER, REVOCATION_LIST);
        leafKeyPair = certificateAuthority.generateKeyPair();
        leafCertificate = certificateAuthority.issueLeaf(leafKeyPair.getPublic(),
                SubjectNames.leaf("Barangay San Roque", "REQ-2026-0001", "Maria Santos"),
                intermediateKeyPair.getPrivate(), intermediateCertificate, NOT_BEFORE, NOT_AFTER, REVOCATION_LIST, null);
    }

    @Test
    void sign_verifiesOverTheContentTheDigestCameFrom() throws Exception {
        final var cmsSignature = sign(sha256(CONTENT));

        assertThat(CmsSignatures.verifies(cmsSignature, CONTENT, leafCertificate), is(true));
    }

    @Test
    void sign_doesNotVerifyOverOtherContent() throws Exception {
        final var cmsSignature = sign(sha256(CONTENT));

        final var otherContent = "altered bytes".getBytes(StandardCharsets.UTF_8);
        assertThat(CmsSignatures.verifies(cmsSignature, otherContent, leafCertificate), is(false));
    }

    @Test
    void sign_doesNotVerifyWithAnotherCertificate() throws Exception {
        final var cmsSignature = sign(sha256(CONTENT));

        assertThat(CmsSignatures.verifies(cmsSignature, CONTENT, intermediateCertificate), is(false));
    }

    @Test
    void sign_leavesTheContentOut() throws Exception {
        final var cmsSignature = sign(sha256(CONTENT));

        assertThat(new CMSSignedData(cmsSignature).getSignedContent(), is(nullValue()));
    }

    @Test
    void sign_carriesTheWholeChain() throws Exception {
        final var cmsSignature = sign(sha256(CONTENT));

        assertThat(CmsSignatures.certificates(cmsSignature),
                containsInAnyOrder(leafCertificate, intermediateCertificate, rootCertificate));
    }

    @Test
    void sign_usesEcdsaWithSha256() throws Exception {
        final var signer = CmsSignatures.onlySigner(sign(sha256(CONTENT)), CONTENT);

        assertThat(signer.getEncryptionAlgOID(), is(X9ObjectIdentifiers.ecdsa_with_SHA256.getId()));
        assertThat(signer.getDigestAlgOID(), is(NISTObjectIdentifiers.id_sha256.getId()));
    }

    @Test
    void sign_signsThePadesAttributesWithTheGivenDigest() throws Exception {
        final var digest = sha256(CONTENT);

        final var attributes = CmsSignatures.onlySigner(sign(digest), CONTENT).getSignedAttributes();

        assertThat(attributes.get(CMSAttributes.contentType).getAttrValues().getObjectAt(0),
                is(CMSObjectIdentifiers.data));
        final var messageDigest = ASN1OctetString.getInstance(
                attributes.get(CMSAttributes.messageDigest).getAttrValues().getObjectAt(0)).getOctets();
        assertArrayEquals(digest, messageDigest);
    }

    @Test
    void sign_omitsTheSigningTimeAttribute() throws Exception {
        final var attributes = CmsSignatures.onlySigner(sign(sha256(CONTENT)), CONTENT).getSignedAttributes();

        assertThat(attributes.get(CMSAttributes.signingTime), is(nullValue()));
    }

    @Test
    void sign_namesTheSignersCertificateByItsHashAndSerialNumber() throws Exception {
        final var attributes = CmsSignatures.onlySigner(sign(sha256(CONTENT)), CONTENT).getSignedAttributes();

        final var signingCertificate = SigningCertificateV2.getInstance(
                attributes.get(PKCSObjectIdentifiers.id_aa_signingCertificateV2).getAttrValues().getObjectAt(0));
        final var certificateId = signingCertificate.getCerts()[0];
        assertArrayEquals(sha256(leafCertificate.getEncoded()), certificateId.getCertHash());
        assertThat(certificateId.getIssuerSerial().getSerial().getValue(), is(leafCertificate.getSerialNumber()));
    }

    @Test
    void sign_refusesDigestOneByteShort() {
        final var privateKey = leafKeyPair.getPrivate();
        final var chain = List.of(leafCertificate);

        assertThrows(IllegalArgumentException.class, () -> detachedCmsSigner.sign(privateKey, chain, new byte[31]));
    }

    @Test
    void sign_refusesDigestOneByteLong() {
        final var privateKey = leafKeyPair.getPrivate();
        final var chain = List.of(leafCertificate);

        assertThrows(IllegalArgumentException.class, () -> detachedCmsSigner.sign(privateKey, chain, new byte[33]));
    }

    @Test
    void sign_refusesWithoutTheSignersCertificate() {
        final var privateKey = leafKeyPair.getPrivate();
        final var digest = sha256(CONTENT);

        assertThrows(IllegalArgumentException.class, () -> detachedCmsSigner.sign(privateKey, List.of(), digest));
    }

    private byte[] sign(byte[] digest) {
        return detachedCmsSigner.sign(leafKeyPair.getPrivate(),
                List.of(leafCertificate, intermediateCertificate, rootCertificate), digest);
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
