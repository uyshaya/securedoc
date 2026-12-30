package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.RevocationReason;
import org.bouncycastle.asn1.ASN1GeneralizedTime;
import org.bouncycastle.asn1.ASN1IA5String;
import org.bouncycastle.asn1.ocsp.OCSPObjectIdentifiers;
import org.bouncycastle.asn1.x509.AccessDescription;
import org.bouncycastle.asn1.x509.AuthorityInformationAccess;
import org.bouncycastle.asn1.x509.AuthorityKeyIdentifier;
import org.bouncycastle.asn1.x509.CRLDistPoint;
import org.bouncycastle.asn1.x509.CRLNumber;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.SubjectKeyIdentifier;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigInteger;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.cert.CRLReason;
import java.security.cert.CertPathValidator;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertStore;
import java.security.cert.CertificateFactory;
import java.security.cert.CollectionCertStoreParameters;
import java.security.cert.PKIXParameters;
import java.security.cert.PKIXRevocationChecker;
import java.security.cert.TrustAnchor;
import java.security.cert.X509CRL;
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
import static org.hamcrest.Matchers.hasSize;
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
                NOT_BEFORE, LEAF_NOT_AFTER, INTERMEDIATE_REVOCATION_LIST, null);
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

    @Nested
    class OcspResponder {

        private static final URI OCSP_ADDRESS = URI.create("https://securedoc.example/pki/ocsp");

        private KeyPair responderKeyPair;
        private X509Certificate responderCertificate;

        @BeforeEach
        void issueResponder() {
            responderKeyPair = certificateAuthority.generateKeyPair();
            responderCertificate = certificateAuthority.issueOcspResponder(responderKeyPair.getPublic(),
                    SubjectNames.ocspResponder("Barangay San Roque", 2026), intermediateKeyPair.getPrivate(),
                    intermediateCertificate, NOT_BEFORE, NOT_BEFORE.plus(90, ChronoUnit.DAYS));
        }

        @Test
        void isSignedByTheIntermediateAndNamesIt() throws Exception {
            responderCertificate.verify(intermediateKeyPair.getPublic());
            assertThat(responderCertificate.getIssuerX500Principal(),
                    is(intermediateCertificate.getSubjectX500Principal()));
            assertArrayEquals(subjectKeyIdentifier(intermediateCertificate),
                    authorityKeyIdentifier(responderCertificate));
        }

        @Test
        void isNotACaAndMayOnlySign() {
            assertThat(responderCertificate.getBasicConstraints(), is(-1));
            final var keyUsage = responderCertificate.getKeyUsage();
            assertThat(keyUsage[DIGITAL_SIGNATURE], is(true));
            assertThat(keyUsage[NON_REPUDIATION], is(false));
            assertThat(keyUsage[KEY_CERT_SIGN], is(false));
            assertThat(keyUsage[CRL_SIGN], is(false));
        }

        @Test
        void mayOnlySignOcspAnswers() throws Exception {
            assertThat(responderCertificate.getExtendedKeyUsage(),
                    contains(KeyPurposeId.id_kp_OCSPSigning.getId()));
        }

        @Test
        void carriesOcspNoCheckAndNoRevocationList() {
            assertThat(responderCertificate.getExtensionValue(OCSPObjectIdentifiers.id_pkix_ocsp_nocheck.getId()),
                    is(not(nullValue())));
            assertThat(responderCertificate.getExtensionValue(Extension.cRLDistributionPoints.getId()),
                    is(nullValue()));
            assertThat(responderCertificate.getExtensionValue(Extension.authorityInfoAccess.getId()),
                    is(nullValue()));
        }

        @Test
        void usesTheRequestedValidity() {
            assertThat(responderCertificate.getNotBefore().toInstant(), is(NOT_BEFORE));
            assertThat(responderCertificate.getNotAfter().toInstant(), is(NOT_BEFORE.plus(90, ChronoUnit.DAYS)));
        }

        @Test
        void aLeafGivenAnOcspAddress_namesItAsItsAuthorityInformationAccess() throws Exception {
            final var leaf = certificateAuthority.issueLeaf(certificateAuthority.generateKeyPair().getPublic(),
                    SubjectNames.leaf("Barangay San Roque", "REQ-1", "Ana Reyes"), intermediateKeyPair.getPrivate(),
                    intermediateCertificate, NOT_BEFORE, LEAF_NOT_AFTER, INTERMEDIATE_REVOCATION_LIST, OCSP_ADDRESS);

            final var access = AuthorityInformationAccess.getInstance(JcaX509ExtensionUtils.parseExtensionValue(
                    leaf.getExtensionValue(Extension.authorityInfoAccess.getId())));

            assertThat(access.getAccessDescriptions().length, is(1));
            final var description = access.getAccessDescriptions()[0];
            assertThat(description.getAccessMethod(), is(AccessDescription.id_ad_ocsp));
            assertThat(description.getAccessLocation().getTagNo(), is(GeneralName.uniformResourceIdentifier));
            assertThat(ASN1IA5String.getInstance(description.getAccessLocation().getName()).getString(),
                    is(OCSP_ADDRESS.toString()));
            assertThat(revocationListPoints(leaf), contains(INTERMEDIATE_REVOCATION_LIST.toString()));
        }

        @Test
        void aLeafWithoutAnOcspAddress_hasNoAuthorityInformationAccess() {
            assertThat(leafCertificate.getExtensionValue(Extension.authorityInfoAccess.getId()), is(nullValue()));
        }
    }

    @Nested
    class RevocationList {

        private static final Instant THIS_UPDATE = Instant.parse("2026-06-01T08:00:00Z");
        private static final Instant NEXT_UPDATE = Instant.parse("2026-06-02T08:00:00Z");
        private static final Instant REVOKED_AT = Instant.parse("2026-05-20T03:00:00Z");
        private static final Instant COMPROMISED_AT = Instant.parse("2026-05-18T01:30:00Z");
        private static final BigInteger CRL_NUMBER = BigInteger.valueOf(1_780_000_000_000L);
        private static final String ECDSA_WITH_SHA256 = "1.2.840.10045.4.3.2";

        @Test
        void isSignedByTheIssuerAndNamesIt() throws Exception {
            final var crl = intermediateList(List.of());

            crl.verify(intermediateCertificate.getPublicKey());
            assertThat(crl.getIssuerX500Principal(), is(intermediateCertificate.getSubjectX500Principal()));
            assertThat(crl.getSigAlgOID(), is(ECDSA_WITH_SHA256));
            assertThat(crl.getVersion(), is(2));
        }

        @Test
        void failsVerificationWithAnotherKey() {
            final var crl = intermediateList(List.of());

            assertThrows(GeneralSecurityException.class, () -> crl.verify(rootCertificate.getPublicKey()));
        }

        @Test
        void carriesTheUpdateTimesAndCrlNumber() throws Exception {
            final var crl = intermediateList(List.of());

            assertThat(crl.getThisUpdate().toInstant(), is(THIS_UPDATE));
            assertThat(crl.getNextUpdate().toInstant(), is(NEXT_UPDATE));
            final var crlNumber = CRLNumber.getInstance(
                    JcaX509ExtensionUtils.parseExtensionValue(crl.getExtensionValue(Extension.cRLNumber.getId())));
            assertThat(crlNumber.getCRLNumber(), is(CRL_NUMBER));
        }

        @Test
        void linksItsAuthorityKeyIdentifierToTheIssuersSubjectKeyIdentifier() throws Exception {
            final var crl = intermediateList(List.of());

            final var extensionValue = crl.getExtensionValue(Extension.authorityKeyIdentifier.getId());
            final var authorityKeyIdentifier = AuthorityKeyIdentifier.getInstance(
                    JcaX509ExtensionUtils.parseExtensionValue(extensionValue)).getKeyIdentifierOctets();
            assertArrayEquals(subjectKeyIdentifier(intermediateCertificate), authorityKeyIdentifier);
        }

        @Test
        void withNothingRevoked_hasNoEntries() {
            final var crl = intermediateList(List.of());

            assertThat(crl.getRevokedCertificates(), is(nullValue()));
            assertThat(crl.isRevoked(leafCertificate), is(false));
        }

        @Test
        void listsARevokedLeafWithItsTimeAndReason() throws Exception {
            final var crl = intermediateList(List.of(new RevokedEntry(leafCertificate.getSerialNumber(), REVOKED_AT,
                    RevocationReason.PRIVILEGE_WITHDRAWN, null)));

            assertThat(crl.isRevoked(leafCertificate), is(true));
            final var entry = crl.getRevokedCertificate(leafCertificate.getSerialNumber());
            assertThat(entry.getRevocationDate().toInstant(), is(REVOKED_AT));
            assertThat(entry.getRevocationReason(), is(CRLReason.PRIVILEGE_WITHDRAWN));
            assertThat(entry.getExtensionValue(Extension.invalidityDate.getId()), is(nullValue()));
        }

        @Test
        void writesTheCompromiseTimeAsTheInvalidityDate() throws Exception {
            final var crl = certificateAuthority.issueRevocationList(rootCertificate, rootKeyPair.getPrivate(),
                    List.of(new RevokedEntry(intermediateCertificate.getSerialNumber(), REVOKED_AT,
                            RevocationReason.KEY_COMPROMISE, COMPROMISED_AT)),
                    THIS_UPDATE, NEXT_UPDATE, CRL_NUMBER);

            crl.verify(rootCertificate.getPublicKey());
            final var entry = crl.getRevokedCertificate(intermediateCertificate.getSerialNumber());
            assertThat(entry.getRevocationReason(), is(CRLReason.KEY_COMPROMISE));
            final var invalidityDate = ASN1GeneralizedTime.getInstance(JcaX509ExtensionUtils.parseExtensionValue(
                    entry.getExtensionValue(Extension.invalidityDate.getId())));
            assertThat(invalidityDate.getDate().toInstant(), is(COMPROMISED_AT));
        }

        @ParameterizedTest
        @EnumSource(RevocationReason.class)
        void mapsEveryReasonToItsCrlReasonCode(RevocationReason reason) throws Exception {
            final var crl = intermediateList(List.of(
                    new RevokedEntry(leafCertificate.getSerialNumber(), REVOKED_AT, reason, null)));

            final var entry = crl.getRevokedCertificate(leafCertificate.getSerialNumber());
            assertThat(entry.getRevocationReason().name(), is(reason.name()));
        }

        @Test
        void listsEveryEntryGiven() {
            final var otherSerial = BigInteger.valueOf(42);
            final var crl = intermediateList(List.of(
                    new RevokedEntry(leafCertificate.getSerialNumber(), REVOKED_AT,
                            RevocationReason.PRIVILEGE_WITHDRAWN, null),
                    new RevokedEntry(otherSerial, REVOKED_AT.plusSeconds(60),
                            RevocationReason.PRIVILEGE_WITHDRAWN, null)));

            assertThat(crl.getRevokedCertificates(), hasSize(2));
            assertThat(crl.getRevokedCertificate(otherSerial), is(not(nullValue())));
        }

        @Test
        void makesPkixValidationRejectARevokedLeafAndAcceptAGoodOne() throws Exception {
            final var otherLeafKeyPair = certificateAuthority.generateKeyPair();
            final var otherLeaf = certificateAuthority.issueLeaf(otherLeafKeyPair.getPublic(),
                    SubjectNames.intermediate("Other Leaf", 2026), intermediateKeyPair.getPrivate(),
                    intermediateCertificate, NOT_BEFORE, LEAF_NOT_AFTER, INTERMEDIATE_REVOCATION_LIST, null);
            final var intermediateCrl = intermediateList(List.of(new RevokedEntry(leafCertificate.getSerialNumber(),
                    REVOKED_AT, RevocationReason.PRIVILEGE_WITHDRAWN, null)));
            final var rootCrl = certificateAuthority.issueRevocationList(rootCertificate, rootKeyPair.getPrivate(),
                    List.of(), THIS_UPDATE, NEXT_UPDATE, CRL_NUMBER);
            final var crlStore = CertStore.getInstance("Collection",
                    new CollectionCertStoreParameters(List.of(intermediateCrl, rootCrl)));

            assertThrows(CertPathValidatorException.class,
                    () -> validateWithRevocation(leafCertificate, crlStore));
            validateWithRevocation(otherLeaf, crlStore);
        }

        private void validateWithRevocation(X509Certificate leaf, CertStore crlStore) throws Exception {
            final var path = CertificateFactory.getInstance("X.509")
                    .generateCertPath(List.of(leaf, intermediateCertificate));
            final var parameters = new PKIXParameters(Set.of(new TrustAnchor(rootCertificate, null)));
            parameters.setRevocationEnabled(true);
            parameters.addCertStore(crlStore);
            parameters.setDate(Date.from(THIS_UPDATE.plus(1, ChronoUnit.HOURS)));
            final var validator = CertPathValidator.getInstance("PKIX");
            final var revocationChecker = (PKIXRevocationChecker) validator.getRevocationChecker();
            revocationChecker.setOptions(Set.of(PKIXRevocationChecker.Option.PREFER_CRLS,
                    PKIXRevocationChecker.Option.NO_FALLBACK));
            parameters.addCertPathChecker(revocationChecker);
            validator.validate(path, parameters);
        }

        private X509CRL intermediateList(List<RevokedEntry> revokedEntries) {
            return certificateAuthority.issueRevocationList(intermediateCertificate,
                    intermediateKeyPair.getPrivate(), revokedEntries, THIS_UPDATE, NEXT_UPDATE, CRL_NUMBER);
        }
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
