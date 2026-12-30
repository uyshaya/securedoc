package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.SignatureStatus;
import com.oppshan.securedoc.pki.api.VerificationOutcome;
import com.oppshan.securedoc.pki.api.VerifyRequest;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * Rules of {@link LocalSignatureVerifier} with the repository mocked. Keys,
 * certificates and signatures are real.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LocalSignatureVerifierTest {

    private static final String APPROVER = "Maria Santos";
    private static final Instant ROOT_NOT_BEFORE = Instant.parse("2025-01-01T00:00:00Z");
    private static final Instant INTERMEDIATE_NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant INTERMEDIATE_NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final Instant SIGNED_AT = Instant.parse("2026-12-20T03:15:00Z");
    private static final URI REVOCATION_LIST = URI.create("https://securedoc.example/pki/crl/issuer.crl");
    private static final byte[] SIGNED_CONTENT = "the bytes the PDF signature covers".getBytes(StandardCharsets.UTF_8);

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();
    private final DetachedCmsSigner detachedCmsSigner = new DetachedCmsSigner();

    @Mock
    private CertificateRepository certificateRepository;

    private LocalSignatureVerifier verifier;
    private UUID organizationId;
    private KeyPair rootKeyPair;
    private Certificate root;
    private KeyPair intermediateKeyPair;
    private Certificate intermediate;
    private KeyPair leafKeyPair;
    private Certificate leaf;

    @BeforeEach
    void setUpChain() {
        verifier = new LocalSignatureVerifier(certificateRepository, new DetachedCmsVerifier(),
                Logger.getLogger(LocalSignatureVerifierTest.class));
        organizationId = UUID.randomUUID();

        rootKeyPair = certificateAuthority.generateKeyPair();
        root = store(Certificate.issued(null, CertificateType.ROOT, rootCertificate(rootKeyPair), null,
                ROOT_NOT_BEFORE));

        intermediateKeyPair = certificateAuthority.generateKeyPair();
        intermediate = store(Certificate.issued(organizationId, CertificateType.INTERMEDIATE,
                intermediateCertificate(intermediateKeyPair, rootKeyPair, certificateOf(root)), root.getId(),
                INTERMEDIATE_NOT_BEFORE));

        leafKeyPair = certificateAuthority.generateKeyPair();
        leaf = store(Certificate.issued(organizationId, CertificateType.LEAF, leafCertificate(leafKeyPair),
                intermediate.getId(), SIGNED_AT));

        given(certificateRepository.findById(any(UUID.class))).willReturn(Optional.empty());
        givenStored(root);
        givenStored(intermediate);
        givenStored(leaf);
    }

    @Nested
    class Valid {

        @Test
        void verify_acceptsADocumentSignedByItsLeafAtExactlyTheLeafsNotBefore() {
            final var outcome = verifier.verify(verifyRequest(signature(), SIGNED_AT));

            assertThat(outcome.status(), is(SignatureStatus.VALID));
        }

        @Test
        void verify_returnsTheApproverNamedInTheLeaf() {
            final var outcome = verifier.verify(verifyRequest(signature(), SIGNED_AT));

            assertThat(outcome.approverName(), is(APPROVER));
        }

        @Test
        void verify_acceptsSigningAtExactlyTheIntermediatesNotAfter() {
            final var outcome = verifier.verify(verifyRequestWithLeafValidFrom(INTERMEDIATE_NOT_AFTER,
                    INTERMEDIATE_NOT_AFTER));

            assertThat(outcome.status(), is(SignatureStatus.VALID));
        }

        @Test
        void verify_keepsAnOlderDocumentValidAfterItsIntermediateIsRetired() {
            intermediate.setActive(false);

            assertThat(verifier.verify(verifyRequest(signature(), SIGNED_AT)).status(), is(SignatureStatus.VALID));
        }
    }

    @Nested
    class InvalidSignature {

        @Test
        void verify_refusesASignatureOverOtherBytes() {
            final var otherDigest = sha256("other bytes".getBytes(StandardCharsets.UTF_8));
            final var request = new VerifyRequest(organizationId, leaf.getId(), otherDigest, signature(), SIGNED_AT);

            assertFailed(verifier.verify(request), SignatureStatus.INVALID_SIGNATURE);
        }

        @Test
        void verify_refusesASignatureMadeWithAnotherKey() {
            final var otherKeyPair = certificateAuthority.generateKeyPair();
            final var otherSignature = detachedCmsSigner.sign(otherKeyPair.getPrivate(),
                    List.of(leafCertificate(otherKeyPair)), sha256(SIGNED_CONTENT));

            assertFailed(verifier.verify(verifyRequest(otherSignature, SIGNED_AT)), SignatureStatus.INVALID_SIGNATURE);
        }

        @Test
        void verify_refusesBytesThatAreNotASignature() {
            final var notASignature = "not a signature".getBytes(StandardCharsets.UTF_8);

            assertFailed(verifier.verify(verifyRequest(notASignature, SIGNED_AT)), SignatureStatus.INVALID_SIGNATURE);
        }
    }

    @Nested
    class Untrusted {

        @Test
        void verify_refusesALeafThatIsNotOnRecord() {
            final var request = new VerifyRequest(organizationId, UUID.randomUUID(), sha256(SIGNED_CONTENT),
                    signature(), SIGNED_AT);

            assertFailed(verifier.verify(request), SignatureStatus.UNTRUSTED);
        }

        @Test
        void verify_refusesALeafOfAnotherOrganization() {
            final var request = new VerifyRequest(UUID.randomUUID(), leaf.getId(), sha256(SIGNED_CONTENT),
                    signature(), SIGNED_AT);

            assertFailed(verifier.verify(request), SignatureStatus.UNTRUSTED);
        }

        @Test
        void verify_refusesACertificateThatIsNotALeaf() {
            final var request = new VerifyRequest(organizationId, intermediate.getId(), sha256(SIGNED_CONTENT),
                    signature(), SIGNED_AT);

            assertFailed(verifier.verify(request), SignatureStatus.UNTRUSTED);
        }

        @Test
        void verify_refusesWhenTheIntermediateIsNotOnRecord() {
            given(certificateRepository.findById(intermediate.getId())).willReturn(Optional.empty());

            assertFailed(verifier.verify(verifyRequest(signature(), SIGNED_AT)), SignatureStatus.UNTRUSTED);
        }

        @Test
        void verify_refusesWhenTheIntermediateBelongsToAnotherOrganization() {
            intermediate.setOrganizationId(UUID.randomUUID());

            assertFailed(verifier.verify(verifyRequest(signature(), SIGNED_AT)), SignatureStatus.UNTRUSTED);
        }

        @Test
        void verify_refusesWhenTheLeafNamesNoIssuer() {
            leaf.setIssuerCertificateId(null);

            assertFailed(verifier.verify(verifyRequest(signature(), SIGNED_AT)), SignatureStatus.UNTRUSTED);
        }

        @Test
        void verify_refusesWhenTheIntermediatesIssuerIsNotARoot() {
            root.setCertificateType(CertificateType.INTERMEDIATE);

            assertFailed(verifier.verify(verifyRequest(signature(), SIGNED_AT)), SignatureStatus.UNTRUSTED);
        }

        @Test
        void verify_refusesAnIntermediateSignedByAnotherRoot() {
            final var foreignRootKeyPair = certificateAuthority.generateKeyPair();
            final var foreignRootCertificate = rootCertificate(foreignRootKeyPair);
            intermediate.setCertificatePem(PemEncoding.encode(intermediateCertificate(intermediateKeyPair,
                    foreignRootKeyPair, foreignRootCertificate)));

            assertFailed(verifier.verify(verifyRequest(signature(), SIGNED_AT)), SignatureStatus.UNTRUSTED);
        }

        @Test
        void verify_refusesSigningOneSecondBeforeTheLeafIsValid() {
            final var outcome = verifier.verify(verifyRequest(signature(), SIGNED_AT.minusSeconds(1)));

            assertFailed(outcome, SignatureStatus.UNTRUSTED);
        }

        @Test
        void verify_refusesSigningOneSecondAfterTheIntermediateExpires() {
            final var outcome = verifier.verify(verifyRequestWithLeafValidFrom(INTERMEDIATE_NOT_AFTER,
                    INTERMEDIATE_NOT_AFTER.plusSeconds(1)));

            assertFailed(outcome, SignatureStatus.UNTRUSTED);
        }
    }

    @Nested
    class Revoked {

        @Test
        void verify_refusesARevokedLeafWhateverTheTime() {
            leaf.setRevokedAt(SIGNED_AT.plusSeconds(86_400));

            final var outcome = verifier.verify(verifyRequest(signature(), SIGNED_AT));

            assertThat(outcome.status(), is(SignatureStatus.REVOKED));
            assertThat(outcome.approverName(), is(APPROVER));
        }

        @Test
        void verify_refusesWhenTheIntermediateWasCompromisedOneSecondBeforeSigning() {
            intermediate.setRevokedAt(SIGNED_AT.plusSeconds(86_400)).setCompromisedAt(SIGNED_AT.minusSeconds(1));

            assertThat(verifier.verify(verifyRequest(signature(), SIGNED_AT)).status(), is(SignatureStatus.REVOKED));
        }

        @Test
        void verify_refusesWhenTheIntermediateWasCompromisedExactlyAtSigning() {
            intermediate.setRevokedAt(SIGNED_AT.plusSeconds(86_400)).setCompromisedAt(SIGNED_AT);

            assertThat(verifier.verify(verifyRequest(signature(), SIGNED_AT)).status(), is(SignatureStatus.REVOKED));
        }

        @Test
        void verify_acceptsWhenTheIntermediateWasCompromisedOneSecondAfterSigning() {
            intermediate.setRevokedAt(SIGNED_AT.plusSeconds(86_400)).setCompromisedAt(SIGNED_AT.plusSeconds(1));

            assertThat(verifier.verify(verifyRequest(signature(), SIGNED_AT)).status(), is(SignatureStatus.VALID));
        }

        @Test
        void verify_refusesWhenTheIntermediateWasRevokedWithoutCompromiseBeforeSigning() {
            intermediate.setRevokedAt(SIGNED_AT.minusSeconds(1));

            assertThat(verifier.verify(verifyRequest(signature(), SIGNED_AT)).status(), is(SignatureStatus.REVOKED));
        }

        @Test
        void verify_acceptsWhenTheIntermediateWasRevokedWithoutCompromiseAfterSigning() {
            intermediate.setRevokedAt(SIGNED_AT.plusSeconds(1));

            assertThat(verifier.verify(verifyRequest(signature(), SIGNED_AT)).status(), is(SignatureStatus.VALID));
        }

        @Test
        void verify_refusesWhenTheRootWasCompromisedBeforeSigning() {
            root.setRevokedAt(SIGNED_AT.plusSeconds(86_400)).setCompromisedAt(SIGNED_AT.minusSeconds(1));

            assertThat(verifier.verify(verifyRequest(signature(), SIGNED_AT)).status(), is(SignatureStatus.REVOKED));
        }

        @Test
        void verify_acceptsWhenTheRootWasRevokedAfterSigning() {
            root.setRevokedAt(SIGNED_AT.plusSeconds(1));

            assertThat(verifier.verify(verifyRequest(signature(), SIGNED_AT)).status(), is(SignatureStatus.VALID));
        }
    }

    private VerifyRequest verifyRequest(byte[] cmsSignature, Instant signedAt) {
        return new VerifyRequest(organizationId, leaf.getId(), sha256(SIGNED_CONTENT), cmsSignature, signedAt);
    }

    /**
     * Replaces the leaf with one valid from {@code leafNotBefore} for a day,
     * past the intermediate's expiry so only the intermediate's validity is
     * in question, signs with it, and asks about {@code signedAt}.
     */
    private VerifyRequest verifyRequestWithLeafValidFrom(Instant leafNotBefore, Instant signedAt) {
        leafKeyPair = certificateAuthority.generateKeyPair();
        final var certificate = certificateAuthority.issueLeaf(leafKeyPair.getPublic(),
                SubjectNames.leaf("Barangay San Roque", "REQ-2026-0001", APPROVER), intermediateKeyPair.getPrivate(),
                certificateOf(intermediate), leafNotBefore, leafNotBefore.plusSeconds(86_400), REVOCATION_LIST, null);
        leaf.setCertificatePem(PemEncoding.encode(certificate));
        return verifyRequest(signature(), signedAt);
    }

    private byte[] signature() {
        return detachedCmsSigner.sign(leafKeyPair.getPrivate(), List.of(certificateOf(leaf)),
                sha256(SIGNED_CONTENT));
    }

    private X509Certificate rootCertificate(KeyPair keyPair) {
        return certificateAuthority.issueRoot(keyPair, SubjectNames.platformRoot(), ROOT_NOT_BEFORE,
                Instant.parse("2045-01-01T00:00:00Z"));
    }

    private X509Certificate intermediateCertificate(KeyPair keyPair, KeyPair issuerKeyPair,
                                                    X509Certificate issuerCertificate) {
        return certificateAuthority.issueIntermediate(keyPair.getPublic(),
                SubjectNames.intermediate("Barangay San Roque", 2026), issuerKeyPair.getPrivate(), issuerCertificate,
                INTERMEDIATE_NOT_BEFORE, INTERMEDIATE_NOT_AFTER, REVOCATION_LIST);
    }

    private X509Certificate leafCertificate(KeyPair keyPair) {
        return certificateAuthority.issueLeaf(keyPair.getPublic(),
                SubjectNames.leaf("Barangay San Roque", "REQ-2026-0001", APPROVER), intermediateKeyPair.getPrivate(),
                certificateOf(intermediate), SIGNED_AT, INTERMEDIATE_NOT_AFTER, REVOCATION_LIST, null);
    }

    private static X509Certificate certificateOf(Certificate row) {
        return PemEncoding.decodeCertificate(row.getCertificatePem());
    }

    private static Certificate store(Certificate certificate) {
        return certificate.setId(UUID.randomUUID());
    }

    private void givenStored(Certificate certificate) {
        given(certificateRepository.findById(certificate.getId())).willReturn(Optional.of(certificate));
    }

    private static void assertFailed(VerificationOutcome outcome, SignatureStatus status) {
        assertThat(outcome.status(), is(status));
        assertThat(outcome.approverName(), is(nullValue()));
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
