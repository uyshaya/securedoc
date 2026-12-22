package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiException;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import javax.security.auth.x500.X500Principal;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;

/**
 * Rules of {@link LocalPkiAdministration} with the repository, root and
 * key vault mocked. Keys and certificates are real.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LocalPkiAdministrationRulesTest {

    private static final String ORGANIZATION_NAME = "Barangay Rules";
    private static final String PUBLIC_BASE_URL = "https://securedoc.example";

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();
    private final CrlDistributionPoints crlDistributionPoints = new CrlDistributionPoints(PUBLIC_BASE_URL);

    @Mock
    private CertificateRepository certificateRepository;

    @Mock
    private PlatformRoot platformRoot;

    @Mock
    private KeyVault keyVault;

    @Captor
    private ArgumentCaptor<Certificate> insertedCertificateCaptor;

    private LocalPkiAdministration administration;
    private UUID organizationId;

    @BeforeEach
    void setUpAdministration() {
        administration = new LocalPkiAdministration(certificateRepository, platformRoot, certificateAuthority,
                crlDistributionPoints, keyVault, Logger.getLogger(LocalPkiAdministrationRulesTest.class));
        organizationId = UUID.randomUUID();
        given(certificateRepository.listActiveByOrganizationIdAndType(organizationId, CertificateType.INTERMEDIATE))
                .willReturn(List.of());
        given(certificateRepository.insert(any(Certificate.class))).willAnswer(invocation ->
                invocation.<Certificate>getArgument(0).setId(UUID.randomUUID()));
        willThrow(new PkiException(PkiException.Code.ROOT_NOT_CONFIGURED, "no root"))
                .given(platformRoot).requireSigningRoot();
    }

    @Nested
    class StatusRules {

        @Test
        void status_withoutRoot_hasNoRootAndIsNotSetUp() {
            final var status = administration.status(organizationId);

            assertThat(status.isRootConfigured(), is(false));
            assertThat(status.isSetUp(), is(false));
        }

        @Test
        void status_withRoot_summarizesRootRow() {
            final var root = givenRoot(Instant.parse("2046-01-01T00:00:00Z"));

            final var status = administration.status(organizationId);

            assertThat(status.root().id(), is(root.row().getId()));
            assertThat(status.root().type(), is(CertificateType.ROOT));
            assertThat(status.root().status(), is(CertificateStatus.VALID));
            assertThat(status.isSetUp(), is(false));
        }

        @Test
        void status_withIntermediate_isSetUp() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            final var intermediate = givenIntermediate();

            final var status = administration.status(organizationId);

            assertThat(status.isSetUp(), is(true));
            assertThat(status.intermediate().id(), is(intermediate.getId()));
            assertThat(status.intermediate().type(), is(CertificateType.INTERMEDIATE));
        }
    }

    @Nested
    class SetUpRules {

        @Test
        void setUp_refusesWhenAlreadySetUp() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            givenIntermediate();

            assertRefused(PkiException.Code.ALREADY_SET_UP);
            then(platformRoot).should(never()).requireSigningRoot();
        }

        @Test
        void setUp_refusesWithoutRoot() {
            assertRefused(PkiException.Code.ROOT_NOT_CONFIGURED);
        }

        @Test
        void setUp_issuesIntermediateSignedByRoot() throws GeneralSecurityException {
            final var root = givenRoot(Instant.parse("2046-01-01T00:00:00Z"));

            final var summary = administration.setUp(organizationId, ORGANIZATION_NAME);

            final var inserted = insertedIntermediate();
            final var certificate = PemEncoding.decodeCertificate(inserted.getCertificatePem());
            certificate.verify(root.certificate().getPublicKey());
            assertThat(inserted.getCertificateType(), is(CertificateType.INTERMEDIATE));
            assertThat(inserted.getOrganizationId(), is(organizationId));
            assertThat(inserted.getIssuerCertificateId(), is(root.row().getId()));
            assertThat(inserted.getSubjectDn(), is(storedForm(SubjectNames.intermediate(ORGANIZATION_NAME,
                    inserted.getNotBefore().atZone(ZoneOffset.UTC).getYear()))));
            assertThat(certificate.getBasicConstraints(), is(0));
            assertThat(summary.id(), is(inserted.getId()));
            assertThat(summary.status(), is(CertificateStatus.VALID));
        }

        @Test
        void setUp_namesRootRevocationListInIntermediate() {
            final var root = givenRoot(Instant.parse("2046-01-01T00:00:00Z"));

            administration.setUp(organizationId, ORGANIZATION_NAME);

            final var certificate = PemEncoding.decodeCertificate(insertedIntermediate().getCertificatePem());
            final var extension = certificate.getExtensionValue(Extension.cRLDistributionPoints.getId());
            assertThat(extension, is(notNullValue()));
            assertThat(new String(extension, StandardCharsets.US_ASCII)
                    .contains(crlDistributionPoints.forIssuer(root.row().getId()).toString()), is(true));
        }

        @Test
        void setUp_makesIntermediateValidForFiveYears() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));

            administration.setUp(organizationId, ORGANIZATION_NAME);

            final var inserted = insertedIntermediate();
            assertThat(inserted.getNotAfter(), is(inserted.getNotBefore().atZone(ZoneOffset.UTC)
                    .plusYears(LocalPkiAdministration.INTERMEDIATE_VALIDITY_YEARS).toInstant()));
        }

        @Test
        void setUp_endsIntermediateWithRootWhenRootExpiresSooner() {
            final var rootNotAfter = Instant.now().plus(400, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
            givenRoot(rootNotAfter);

            administration.setUp(organizationId, ORGANIZATION_NAME);

            assertThat(insertedIntermediate().getNotAfter(), is(rootNotAfter));
        }

        @Test
        void setUp_storesKeyUnderNewCertificateId() throws GeneralSecurityException {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));

            administration.setUp(organizationId, ORGANIZATION_NAME);

            final var inserted = insertedIntermediate();
            final var keyCaptor = ArgumentCaptor.forClass(PrivateKey.class);
            then(keyVault).should().storePrivateKey(eq(inserted.getId()), keyCaptor.capture(),
                    eq(inserted.getCreatedAt()));
            final var certificate = PemEncoding.decodeCertificate(inserted.getCertificatePem());
            assertThat(keyMatchesCertificate(keyCaptor.getValue(), certificate), is(true));
        }

        @Test
        void setUp_failsWhenKeyCannotBeStored() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            final var failure = new IllegalStateException("database unavailable");
            willThrow(failure).given(keyVault).storePrivateKey(any(), any(), any());

            final var thrown = assertThrows(IllegalStateException.class,
                    () -> administration.setUp(organizationId, ORGANIZATION_NAME));

            assertThat(thrown, is(sameInstance(failure)));
        }

        private void assertRefused(PkiException.Code code) {
            final var exception = assertThrows(PkiException.class,
                    () -> administration.setUp(organizationId, ORGANIZATION_NAME));
            assertThat(exception.getCode(), is(code));
            then(certificateRepository).should(never()).insert(any(Certificate.class));
            then(keyVault).should(never()).storePrivateKey(any(), any(), any());
        }

        private Certificate insertedIntermediate() {
            then(certificateRepository).should().insert(insertedCertificateCaptor.capture());
            return insertedCertificateCaptor.getValue();
        }
    }

    private PlatformRoot.SigningRoot givenRoot(Instant notAfter) {
        final var keyPair = certificateAuthority.generateKeyPair();
        final var notBefore = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        final var certificate = certificateAuthority.issueRoot(keyPair, SubjectNames.platformRoot(),
                notBefore, notAfter);
        final var row = Certificate.issued(null, CertificateType.ROOT, certificate, null, notBefore)
                .setId(UUID.randomUUID());
        final var signingRoot = new PlatformRoot.SigningRoot(row, certificate, keyPair.getPrivate());
        given(platformRoot.certificate()).willReturn(Optional.of(row));
        willReturn(signingRoot).given(platformRoot).requireSigningRoot();
        return signingRoot;
    }

    private Certificate givenIntermediate() {
        final var now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        final var certificate = certificateAuthority.issueRoot(certificateAuthority.generateKeyPair(),
                SubjectNames.intermediate(ORGANIZATION_NAME, 2026), now.minus(1, ChronoUnit.DAYS),
                now.plus(365, ChronoUnit.DAYS));
        final var intermediate = Certificate.issued(organizationId, CertificateType.INTERMEDIATE, certificate,
                UUID.randomUUID(), now).setId(UUID.randomUUID());
        given(certificateRepository.listActiveByOrganizationIdAndType(organizationId, CertificateType.INTERMEDIATE))
                .willReturn(List.of(intermediate));
        return intermediate;
    }

    private static boolean keyMatchesCertificate(PrivateKey privateKey, X509Certificate certificate)
            throws GeneralSecurityException {
        final var data = "key check".getBytes(StandardCharsets.US_ASCII);
        final var signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(privateKey);
        signer.update(data);
        final var signature = signer.sign();
        final var verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(certificate.getPublicKey());
        verifier.update(data);
        return verifier.verify(signature);
    }

    /**
     * The subject as {@code certificate.subject_dn} stores it: RFC 2253
     * order, most specific attribute first.
     */
    private static String storedForm(X500Name subject) {
        try {
            return new X500Principal(subject.getEncoded()).getName();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
