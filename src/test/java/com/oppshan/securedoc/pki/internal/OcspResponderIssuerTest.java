package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.net.URI;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OcspResponderIssuerTest {

    private static final Instant NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-06-01T08:00:00Z");

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();

    @Mock
    private CertificateRepository certificateRepository;

    @Mock
    private KeyVault keyVault;

    @Captor
    private ArgumentCaptor<Certificate> insertedCaptor;

    private OcspResponderIssuer issuer;
    private KeyPair intermediateKeyPair;

    @BeforeEach
    void setUp() {
        issuer = new OcspResponderIssuer(certificateRepository, certificateAuthority, keyVault);
        intermediateKeyPair = certificateAuthority.generateKeyPair();
        given(certificateRepository.insert(any(Certificate.class))).willAnswer(invocation ->
                invocation.<Certificate>getArgument(0).setId(UUID.randomUUID()));
    }

    @Test
    void issue_signsAResponderWithTheIntermediatesKeyAndStoresItsOwnKey() throws Exception {
        final var intermediate = intermediateRow(NOT_AFTER);

        final var responder = issuer.issue(intermediate, NOW);

        verify(certificateRepository).insert(insertedCaptor.capture());
        assertThat(insertedCaptor.getValue().getCertificateType(), is(CertificateType.OCSP_RESPONDER));
        assertThat(responder.getIssuerCertificateId(), is(intermediate.getId()));
        assertThat(responder.getOrganizationId(), is(intermediate.getOrganizationId()));
        assertThat(responder.isActive(), is(true));
        final var certificate = PemEncoding.decodeCertificate(responder.getCertificatePem());
        certificate.verify(intermediateKeyPair.getPublic());
        assertThat(certificate.getExtendedKeyUsage(), contains(KeyPurposeId.id_kp_OCSPSigning.getId()));
        assertThat(certificate.getSubjectX500Principal().getName(),
                is("CN=Barangay San Roque OCSP Responder 2026,O=Barangay San Roque,C=PH"));
        verify(keyVault).storePrivateKey(eq(responder.getId()), any(PrivateKey.class), eq(NOW));
    }

    @Test
    void issue_isValidForNinetyDays() {
        final var responder = issuer.issue(intermediateRow(NOT_AFTER), NOW);

        assertThat(responder.getNotBefore(), is(NOW));
        assertThat(responder.getNotAfter(), is(NOW.plus(Duration.ofDays(90))));
    }

    @Test
    void issue_endsWithTheIntermediateWhenThatIsSooner() {
        final var intermediateNotAfter = NOW.plus(Duration.ofDays(20));

        final var responder = issuer.issue(intermediateRow(intermediateNotAfter), NOW);

        assertThat(responder.getNotAfter(), is(intermediateNotAfter));
    }

    @Test
    void notAfterFor_exactlyNinetyDaysBeforeTheIntermediateExpires_isNinetyDays() {
        final var intermediate = intermediateRow(NOW.plus(Duration.ofDays(90)));

        assertThat(issuer.notAfterFor(intermediate, NOW), is(NOW.plus(Duration.ofDays(90))));
    }

    private Certificate intermediateRow(Instant notAfter) {
        final var rootKeyPair = certificateAuthority.generateKeyPair();
        final var rootCertificate = certificateAuthority.issueRoot(rootKeyPair, SubjectNames.platformRoot(),
                NOT_BEFORE, Instant.parse("2046-01-01T00:00:00Z"));
        final var certificate = certificateAuthority.issueIntermediate(intermediateKeyPair.getPublic(),
                SubjectNames.intermediate("Barangay San Roque", 2026), rootKeyPair.getPrivate(), rootCertificate,
                NOT_BEFORE, notAfter, URI.create("https://securedoc.example/pki/crl/root.crl"));
        final var intermediate = Certificate.issued(UUID.randomUUID(), CertificateType.INTERMEDIATE, certificate,
                UUID.randomUUID(), NOT_BEFORE).setId(UUID.randomUUID());
        given(keyVault.loadPrivateKey(intermediate.getId())).willReturn(intermediateKeyPair.getPrivate());
        return intermediate;
    }
}
