package com.oppshan.securedoc.pki.internal;

import org.bouncycastle.asn1.ASN1IA5String;
import org.bouncycastle.asn1.x509.AuthorityKeyIdentifier;
import org.bouncycastle.asn1.x509.CRLDistPoint;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.SubjectKeyIdentifier;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Set;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CertificateAuthorityTest {

    private static final Instant NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant ROOT_NOT_AFTER = Instant.parse("2046-01-01T00:00:00Z");
    private static final Instant INTERMEDIATE_NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final Instant LEAF_NOT_AFTER = INTERMEDIATE_NOT_AFTER;
    private static final URI ROOT_REVOCATION_LIST = URI.create("https://securedoc.example/pki/crl/root.crl");
    private static final URI INTERMEDIATE_REVOCATION_LIST =
            URI.create("https://securedoc.example/pki/crl/intermediate.crl");

    // KeyUsage bit positions in X509Certificate.getKeyUsage().
    private static final int DIGITAL_SIGNATURE = 0;
    private static final int NON_REPUDIATION = 1;
    private static final int KEY_CERT_SIGN = 5;
    private static final int CRL_SIGN = 6;

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();

    private KeyPair rootKeyPair;
    private X509Certificate rootCertificate;
    private KeyPair intermediateKeyPair;
    private X509Certificate intermediateCertificate;
    private KeyPair leafKeyPair;
    private X509Certificate leafCertificate;

    @BeforeEach
    void issueChain() {
        rootKeyPair = certificateAuthority.generateKeyPair();
        rootCertificate = certificateAuthority.issueRoot(rootKeyPair,
                SubjectNames.platformRoot(), NOT_BEFORE, ROOT_NOT_AFTER);

        intermediateKeyPair = certificateAuthority.generateKeyPair();
        intermediateCertificate = certificateAuthority.issueIntermediate(intermediateKeyPair.getPublic(),
                SubjectNames.intermediate("Barangay San Roque", 2026), rootKeyPair.getPrivate(), rootCertificate,
                NOT_BEFORE, INTERMEDIATE_NOT_AFTER, ROOT_REVOCATION_LIST);

        leafKeyPair = certificateAuthority.generateKeyPair();
        leafCertificate = certificateAuthority.issueLeaf(leafKeyPair.getPublic(),
                SubjectNames.intermediate("Leaf Holder", 2026), intermediateKeyPair.getPrivate(), intermediateCertificate,
                NOT_BEFORE, LEAF_NOT_AFTER, INTERMEDIATE_REVOCATION_LIST);
    }

    @Test
    void shouldGenerateDistinctP256KeyPairs() {
        final var publicKey = (ECPublicKey) rootKeyPair.getPublic();

        assertThat(rootKeyPair.getPrivate().getAlgorithm(), is("EC"));
        assertThat(publicKey.getParams().getCurve().getField().getFieldSize(), is(256));
        assertThat(intermediateKeyPair.getPublic(), is(not(rootKeyPair.getPublic())));
    }

    @Test
    void shouldIssueRootAsSelfSignedCaThatSignsOnlyIntermediates() throws GeneralSecurityException {
        rootCertificate.verify(rootKeyPair.getPublic());

        assertThat(rootCertificate.getIssuerX500Principal(), is(rootCertificate.getSubjectX500Principal()));
        assertThat(rootCertificate.getBasicConstraints(), is(1));
        assertThat(rootCertificate.getSigAlgName().toUpperCase(), is("SHA256WITHECDSA"));
        assertCaKeyUsage(rootCertificate);
    }

    @Test
    void shouldIssueIntermediateAsPathLengthZeroCaSignedByRoot() throws Exception {
        intermediateCertificate.verify(rootKeyPair.getPublic());

        assertThat(intermediateCertificate.getBasicConstraints(), is(0));
        assertCaKeyUsage(intermediateCertificate);
        assertArrayEquals(new JcaX509CertificateHolder(rootCertificate).getSubject().getEncoded(),
                new JcaX509CertificateHolder(intermediateCertificate).getIssuer().getEncoded());
        assertThrows(GeneralSecurityException.class,
                () -> intermediateCertificate.verify(intermediateKeyPair.getPublic()));
    }

    @Test
    void shouldIssueLeafAsNonRepudiationEndEntitySignedByIntermediate() throws GeneralSecurityException {
        leafCertificate.verify(intermediateKeyPair.getPublic());

        final var keyUsage = leafCertificate.getKeyUsage();
        assertThat(leafCertificate.getBasicConstraints(), is(-1));
        assertThat(keyUsage[DIGITAL_SIGNATURE], is(true));
        assertThat(keyUsage[NON_REPUDIATION], is(true));
        assertThat(keyUsage[KEY_CERT_SIGN], is(false));
        assertThat(leafCertificate.getIssuerX500Principal(), is(intermediateCertificate.getSubjectX500Principal()));
    }

    @Test
    void shouldUseRequestedValidityWindow() {
        assertThat(rootCertificate.getNotBefore(), is(Date.from(NOT_BEFORE)));
        assertThat(rootCertificate.getNotAfter(), is(Date.from(ROOT_NOT_AFTER)));
        assertThat(intermediateCertificate.getNotAfter(), is(Date.from(INTERMEDIATE_NOT_AFTER)));
        assertThat(leafCertificate.getNotAfter(), is(Date.from(LEAF_NOT_AFTER)));
    }

    @Test
    void shouldLinkEachAuthorityKeyIdentifierToItsIssuersSubjectKeyIdentifier() throws Exception {
        assertArrayEquals(subjectKeyIdentifier(rootCertificate), authorityKeyIdentifier(rootCertificate));
        assertArrayEquals(subjectKeyIdentifier(rootCertificate), authorityKeyIdentifier(intermediateCertificate));
        assertArrayEquals(subjectKeyIdentifier(intermediateCertificate), authorityKeyIdentifier(leafCertificate));
    }

    @Test
    void shouldIssuePositiveDistinctSerialNumbers() {
        final var serialNumbers = Set.of(rootCertificate.getSerialNumber(),
                intermediateCertificate.getSerialNumber(), leafCertificate.getSerialNumber());

        assertThat(serialNumbers.size(), is(3));
        for (final var serialNumber : serialNumbers) {
            assertThat(serialNumber.compareTo(BigInteger.ZERO), is(greaterThan(0)));
        }
    }

    @Test
    void shouldPassStandardPkixPathValidationFromLeafToRoot() throws Exception {
        final var certificateFactory = CertificateFactory.getInstance("X.509");
        final var path = certificateFactory.generateCertPath(List.of(leafCertificate, intermediateCertificate));
        final var parameters = new PKIXParameters(Set.of(new TrustAnchor(rootCertificate, null)));
        parameters.setRevocationEnabled(false);
        parameters.setDate(Date.from(NOT_BEFORE.plus(1, ChronoUnit.DAYS)));

        CertPathValidator.getInstance("PKIX").validate(path, parameters);
    }

    @Test
    void shouldFailPathValidationAgainstAnotherRoot() throws Exception {
        final var otherRootKeyPair = certificateAuthority.generateKeyPair();
        final var otherRoot = certificateAuthority.issueRoot(otherRootKeyPair,
                SubjectNames.platformRoot(), NOT_BEFORE, ROOT_NOT_AFTER);
        final var path = CertificateFactory.getInstance("X.509")
                .generateCertPath(List.of(leafCertificate, intermediateCertificate));
        final var parameters = new PKIXParameters(Set.of(new TrustAnchor(otherRoot, null)));
        parameters.setRevocationEnabled(false);
        parameters.setDate(Date.from(NOT_BEFORE.plus(1, ChronoUnit.DAYS)));

        assertThrows(GeneralSecurityException.class,
                () -> CertPathValidator.getInstance("PKIX").validate(path, parameters));
    }

    @Test
    void shouldNameRootRevocationListInIntermediate() throws Exception {
        assertThat(revocationListPoints(intermediateCertificate), contains(ROOT_REVOCATION_LIST.toString()));
    }

    @Test
    void shouldNameIntermediateRevocationListInLeaf() throws Exception {
        assertThat(revocationListPoints(leafCertificate), contains(INTERMEDIATE_REVOCATION_LIST.toString()));
    }

    @Test
    void shouldLeaveRootWithoutRevocationListPoint() {
        assertThat(rootCertificate.getExtensionValue(Extension.cRLDistributionPoints.getId()), is(nullValue()));
    }

    @Test
    void shouldMarkRevocationListPointNonCritical() {
        assertThat(intermediateCertificate.getCriticalExtensionOIDs()
                .contains(Extension.cRLDistributionPoints.getId()), is(false));
    }

    private static void assertCaKeyUsage(X509Certificate certificate) {
        final var keyUsage = certificate.getKeyUsage();
        assertThat(keyUsage[KEY_CERT_SIGN], is(true));
        assertThat(keyUsage[CRL_SIGN], is(true));
        assertThat(keyUsage[DIGITAL_SIGNATURE], is(false));
    }

    private static List<String> revocationListPoints(X509Certificate certificate) throws Exception {
        final var extensionValue = certificate.getExtensionValue(Extension.cRLDistributionPoints.getId());
        final var distributionPoints = CRLDistPoint.getInstance(JcaX509ExtensionUtils.parseExtensionValue(extensionValue));
        return Arrays.stream(distributionPoints.getDistributionPoints())
                .flatMap(point -> Arrays.stream(
                        GeneralNames.getInstance(point.getDistributionPoint().getName()).getNames()))
                .filter(name -> name.getTagNo() == GeneralName.uniformResourceIdentifier)
                .map(name -> ASN1IA5String.getInstance(name.getName()).getString())
                .toList();
    }

    private static byte[] subjectKeyIdentifier(X509Certificate certificate) throws Exception {
        final var extensionValue = certificate.getExtensionValue(Extension.subjectKeyIdentifier.getId());
        return SubjectKeyIdentifier.getInstance(JcaX509ExtensionUtils.parseExtensionValue(extensionValue))
                .getKeyIdentifier();
    }

    private static byte[] authorityKeyIdentifier(X509Certificate certificate) throws Exception {
        final var extensionValue = certificate.getExtensionValue(Extension.authorityKeyIdentifier.getId());
        return AuthorityKeyIdentifier.getInstance(JcaX509ExtensionUtils.parseExtensionValue(extensionValue))
                .getKeyIdentifierOctets();
    }
}
