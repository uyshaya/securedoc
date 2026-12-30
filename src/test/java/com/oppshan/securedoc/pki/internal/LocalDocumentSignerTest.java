package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.SignRequest;
import com.oppshan.securedoc.testing.CmsSignatures;
import org.bouncycastle.asn1.ASN1IA5String;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x509.CRLDistPoint;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

/**
 * Rules of {@link LocalDocumentSigner} with the repository and key vault
 * mocked. Keys and certificates are real.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LocalDocumentSignerTest {

    private static final String PUBLIC_BASE_URL = "https://securedoc.example";
    private static final String ORGANIZATION_NAME = "Barangay San Roque, North";
    private static final String REFERENCE = "REQ-2026-0001";
    private static final String APPROVER = "Maria Santos";
    private static final Instant INTERMEDIATE_NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant INTERMEDIATE_NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final Instant SIGNED_AT = Instant.parse("2026-12-20T03:15:00Z");
    private static final byte[] DOCUMENT_BYTES = "the stamped PDF".getBytes(StandardCharsets.UTF_8);

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();
    private final CrlDistributionPoints crlDistributionPoints = new CrlDistributionPoints(PUBLIC_BASE_URL);

    @Mock
    private CertificateRepository certificateRepository;

    @Mock
    private KeyVault keyVault;

    private LocalDocumentSigner signer;
    private UUID organizationId;
    private KeyPair rootKeyPair;
    private Certificate root;
    private KeyPair intermediateKeyPair;
    private Certificate intermediate;

    @BeforeEach
    void setUpSigner() {
        signer = new LocalDocumentSigner(certificateRepository, certificateAuthority, new DetachedCmsSigner(),
                crlDistributionPoints, new OcspAddress(PUBLIC_BASE_URL), keyVault,
                Logger.getLogger(LocalDocumentSignerTest.class));
        organizationId = UUID.randomUUID();
        root = rootRow();
        intermediateKeyPair = certificateAuthority.generateKeyPair();
        intermediate = intermediateRow(intermediateKeyPair);

        given(keyVault.isConfigured()).willReturn(true);
        given(keyVault.loadPrivateKey(intermediate.getId())).willReturn(intermediateKeyPair.getPrivate());
        given(certificateRepository.listActiveByOrganizationIdAndType(organizationId, CertificateType.INTERMEDIATE))
                .willReturn(List.of(intermediate));
        given(certificateRepository.findById(root.getId())).willReturn(Optional.of(root));
        given(certificateRepository.insert(any(Certificate.class))).willAnswer(invocation ->
                invocation.<Certificate>getArgument(0).setId(UUID.randomUUID()));
    }

    @Nested
    class Signing {

        @Test
        void sign_cmsSignatureVerifiesWithTheLeafOverTheSignedBytes() throws Exception {
            final var result = signer.sign(signRequest(SIGNED_AT));

            assertThat(CmsSignatures.verifies(result.cmsSignature(), DOCUMENT_BYTES, leafCertificate()), is(true));
        }

        @Test
        void sign_cmsSignatureCarriesLeafIntermediateAndRoot() throws Exception {
            final var result = signer.sign(signRequest(SIGNED_AT));

            assertThat(CmsSignatures.certificates(result.cmsSignature()), containsInAnyOrder(leafCertificate(),
                    PemEncoding.decodeCertificate(intermediate.getCertificatePem()),
                    PemEncoding.decodeCertificate(root.getCertificatePem())));
        }

        @Test
        void sign_insertsLeafRowUnderTheIntermediate() {
            final var result = signer.sign(signRequest(SIGNED_AT));

            final var leaf = insertedLeaf();
            assertThat(leaf.getId(), is(result.leafCertificateId()));
            assertThat(leaf.getCertificateType(), is(CertificateType.LEAF));
            assertThat(leaf.getOrganizationId(), is(organizationId));
            assertThat(leaf.getIssuerCertificateId(), is(intermediate.getId()));
            assertThat(leaf.isActive(), is(true));
            assertThat(leaf.getCreatedAt(), is(SIGNED_AT));
        }

        @Test
        void sign_returnsTheSigningTime() {
            final var result = signer.sign(signRequest(SIGNED_AT));

            assertThat(result.signedAt(), is(SIGNED_AT));
        }

        @Test
        void sign_namesLeafAfterReferenceApproverAndTheIntermediatesOrganization() throws Exception {
            signer.sign(signRequest(SIGNED_AT));

            final var subject = new JcaX509CertificateHolder(leafCertificate()).getSubject();
            assertThat(attribute(subject, BCStyle.CN), is(REFERENCE));
            assertThat(attribute(subject, BCStyle.OU), is("Approved by " + APPROVER));
            assertThat(attribute(subject, BCStyle.O), is(ORGANIZATION_NAME));
        }

        @Test
        void sign_leafIsValidFromSigningTimeUntilTheIntermediateExpires() {
            signer.sign(signRequest(SIGNED_AT));

            final var leafCertificate = leafCertificate();
            assertThat(leafCertificate.getNotBefore().toInstant(), is(SIGNED_AT));
            assertThat(leafCertificate.getNotAfter().toInstant(), is(INTERMEDIATE_NOT_AFTER));
        }

        @Test
        void sign_leafIsAnEndEntitySignedByTheIntermediate() throws Exception {
            signer.sign(signRequest(SIGNED_AT));

            final var leafCertificate = leafCertificate();
            leafCertificate.verify(intermediateKeyPair.getPublic());
            assertThat(leafCertificate.getBasicConstraints(), is(-1));
            assertThat(revocationListPoint(leafCertificate),
                    is(crlDistributionPoints.forIssuer(intermediate.getId()).toString()));
        }

        @Test
        void sign_neverStoresTheLeafKey() {
            signer.sign(signRequest(SIGNED_AT));

            then(keyVault).should(never()).storePrivateKey(any(), any(), any());
        }

        @Test
        void sign_givesEveryDocumentItsOwnLeafKey() {
            signer.sign(signRequest(SIGNED_AT));
            signer.sign(signRequest(SIGNED_AT));

            final var captor = ArgumentCaptor.forClass(Certificate.class);
            then(certificateRepository).should(times(2)).insert(captor.capture());
            final var first = captor.getAllValues().getFirst().getPublicKeyPem();
            final var second = captor.getAllValues().getLast().getPublicKeyPem();
            assertThat(first, is(not(second)));
        }

        @Test
        void sign_signsAtExactlyTheIntermediatesNotBefore() {
            final var result = signer.sign(signRequest(INTERMEDIATE_NOT_BEFORE));

            assertThat(result.signedAt(), is(INTERMEDIATE_NOT_BEFORE));
        }

        @Test
        void sign_signsAtExactlyTheIntermediatesNotAfter() {
            final var result = signer.sign(signRequest(INTERMEDIATE_NOT_AFTER));

            assertThat(result.signedAt(), is(INTERMEDIATE_NOT_AFTER));
        }
    }

    @Nested
    class Refusals {

        @Test
        void sign_withoutMasterKey_refusesAsRootNotConfigured() {
            given(keyVault.isConfigured()).willReturn(false);

            final var exception = assertThrows(PkiException.class, () -> signer.sign(signRequest(SIGNED_AT)));

            assertThat(exception.getCode(), is(PkiException.Code.ROOT_NOT_CONFIGURED));
            assertNothingSignedOrWritten();
        }

        @Test
        void sign_withoutIntermediate_refusesAsNotSetUp() {
            given(certificateRepository.listActiveByOrganizationIdAndType(organizationId,
                    CertificateType.INTERMEDIATE)).willReturn(List.of());

            final var exception = assertThrows(PkiException.class, () -> signer.sign(signRequest(SIGNED_AT)));

            assertThat(exception.getCode(), is(PkiException.Code.NOT_SET_UP));
            assertNothingSignedOrWritten();
        }

        @Test
        void sign_oneSecondAfterIntermediateExpires_refusesAsNotSetUp() {
            final var request = signRequest(INTERMEDIATE_NOT_AFTER.plusSeconds(1));

            final var exception = assertThrows(PkiException.class, () -> signer.sign(request));

            assertThat(exception.getCode(), is(PkiException.Code.NOT_SET_UP));
            assertNothingSignedOrWritten();
        }

        @Test
        void sign_oneSecondBeforeIntermediateIsValid_refusesAsNotSetUp() {
            final var request = signRequest(INTERMEDIATE_NOT_BEFORE.minusSeconds(1));

            final var exception = assertThrows(PkiException.class, () -> signer.sign(request));

            assertThat(exception.getCode(), is(PkiException.Code.NOT_SET_UP));
            assertNothingSignedOrWritten();
        }

        @Test
        void sign_skipsANewerIntermediateThatIsNotYetValid() {
            final var newer = intermediateRow(certificateAuthority.generateKeyPair(),
                    SIGNED_AT.plusSeconds(1), INTERMEDIATE_NOT_AFTER.plus(365, ChronoUnit.DAYS));
            given(certificateRepository.listActiveByOrganizationIdAndType(organizationId,
                    CertificateType.INTERMEDIATE)).willReturn(List.of(newer, intermediate));

            signer.sign(signRequest(SIGNED_AT));

            assertThat(insertedLeaf().getIssuerCertificateId(), is(intermediate.getId()));
        }

        @Test
        void sign_usesTheNewIntermediateOnceTheOldOneHasExpired() {
            final var successorKeyPair = certificateAuthority.generateKeyPair();
            final var successor = intermediateRow(successorKeyPair, INTERMEDIATE_NOT_AFTER.minus(60, ChronoUnit.DAYS),
                    INTERMEDIATE_NOT_AFTER.plus(5 * 365, ChronoUnit.DAYS));
            given(certificateRepository.listActiveByOrganizationIdAndType(organizationId,
                    CertificateType.INTERMEDIATE)).willReturn(List.of(successor, intermediate));
            given(keyVault.loadPrivateKey(successor.getId())).willReturn(successorKeyPair.getPrivate());

            signer.sign(signRequest(INTERMEDIATE_NOT_AFTER.plusSeconds(1)));

            assertThat(insertedLeaf().getIssuerCertificateId(), is(successor.getId()));
        }

        @Test
        void sign_withARetiredIntermediateOnly_refusesAsNotSetUp() {
            intermediate.setActive(false).setRetiredAt(SIGNED_AT.minusSeconds(1));

            final var exception = assertThrows(PkiException.class, () -> signer.sign(signRequest(SIGNED_AT)));

            assertThat(exception.getCode(), is(PkiException.Code.NOT_SET_UP));
            assertNothingSignedOrWritten();
        }

        @Test
        void sign_whenIntermediateKeyDoesNotOpen_refusesAsUnusableWithTheCause() {
            final var keyFailure = new IllegalStateException("AES-GCM decryption failed");
            given(keyVault.loadPrivateKey(intermediate.getId())).willThrow(keyFailure);

            final var exception = assertThrows(PkiException.class, () -> signer.sign(signRequest(SIGNED_AT)));

            assertThat(exception.getCode(), is(PkiException.Code.INTERMEDIATE_UNUSABLE));
            assertThat(exception.getCause(), is(sameInstance(keyFailure)));
            then(certificateRepository).should(never()).insert(any(Certificate.class));
        }

        @Test
        void sign_whenTheIntermediatesIssuerIsMissing_refusesAsUnusable() {
            given(certificateRepository.findById(root.getId())).willReturn(Optional.empty());

            final var exception = assertThrows(PkiException.class, () -> signer.sign(signRequest(SIGNED_AT)));

            assertThat(exception.getCode(), is(PkiException.Code.INTERMEDIATE_UNUSABLE));
            assertNothingSignedOrWritten();
        }

        @Test
        void sign_withDigestThatIsNotSha256_failsBeforeTouchingAnyKey() {
            final var request = new SignRequest(organizationId, new byte[31], REFERENCE, APPROVER, SIGNED_AT);

            assertThrows(IllegalArgumentException.class, () -> signer.sign(request));

            assertNothingSignedOrWritten();
        }

        private void assertNothingSignedOrWritten() {
            then(keyVault).should(never()).loadPrivateKey(any());
            then(certificateRepository).should(never()).insert(any(Certificate.class));
        }
    }

    private SignRequest signRequest(Instant signedAt) {
        return new SignRequest(organizationId, sha256(DOCUMENT_BYTES), REFERENCE, APPROVER, signedAt);
    }

    private Certificate rootRow() {
        rootKeyPair = certificateAuthority.generateKeyPair();
        final var rootCertificate = certificateAuthority.issueRoot(rootKeyPair, SubjectNames.platformRoot(),
                INTERMEDIATE_NOT_BEFORE, Instant.parse("2046-01-01T00:00:00Z"));
        return Certificate.issued(null, CertificateType.ROOT, rootCertificate, null, INTERMEDIATE_NOT_BEFORE)
                .setId(UUID.randomUUID());
    }

    private Certificate intermediateRow(KeyPair keyPair) {
        return intermediateRow(keyPair, INTERMEDIATE_NOT_BEFORE, INTERMEDIATE_NOT_AFTER);
    }

    private Certificate intermediateRow(KeyPair keyPair, Instant notBefore, Instant notAfter) {
        final var rootCertificate = PemEncoding.decodeCertificate(root.getCertificatePem());
        final var certificate = certificateAuthority.issueIntermediate(keyPair.getPublic(),
                SubjectNames.intermediate(ORGANIZATION_NAME, 2026), rootKeyPair.getPrivate(), rootCertificate,
                notBefore, notAfter, crlDistributionPoints.forIssuer(UUID.randomUUID()));
        return Certificate.issued(organizationId, CertificateType.INTERMEDIATE, certificate, root.getId(),
                notBefore).setId(UUID.randomUUID());
    }

    private Certificate insertedLeaf() {
        final var captor = ArgumentCaptor.forClass(Certificate.class);
        then(certificateRepository).should().insert(captor.capture());
        return captor.getValue();
    }

    private X509Certificate leafCertificate() {
        return PemEncoding.decodeCertificate(insertedLeaf().getCertificatePem());
    }

    private static String revocationListPoint(X509Certificate certificate) throws Exception {
        final var extension = new JcaX509CertificateHolder(certificate).getExtension(Extension.cRLDistributionPoints);
        final var distributionPoint = CRLDistPoint.getInstance(extension.getParsedValue()).getDistributionPoints()[0];
        final var name = GeneralNames.getInstance(distributionPoint.getDistributionPoint().getName()).getNames()[0];
        assertThat(name.getTagNo(), is(GeneralName.uniformResourceIdentifier));
        return ASN1IA5String.getInstance(name.getName()).getString();
    }

    private static String attribute(X500Name subject, ASN1ObjectIdentifier type) {
        return subject.getRDNs(type)[0].getFirst().getValue().toString();
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
