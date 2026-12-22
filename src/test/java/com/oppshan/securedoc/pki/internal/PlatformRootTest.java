package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiException;
import org.bouncycastle.asn1.x500.X500Name;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PlatformRootTest {

    private static final Instant NOW = Instant.parse("2026-12-19T08:00:00Z");
    private static final Logger LOGGER = Logger.getLogger(PlatformRootTest.class);

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();

    @Mock
    private CertificateRepository certificateRepository;

    @Mock
    private KeyVault keyVault;

    private PlatformRoot platformRoot;

    @BeforeEach
    void noRootYet() {
        platformRoot = new PlatformRoot(certificateRepository, certificateAuthority, keyVault, LOGGER);
        given(keyVault.isConfigured()).willReturn(true);
        given(certificateRepository.listActiveByType(CertificateType.ROOT)).willReturn(List.of());
        given(certificateRepository.insert(any(Certificate.class))).willAnswer(invocation ->
                invocation.<Certificate>getArgument(0).setId(UUID.randomUUID()));
    }

    @Test
    void createIfMissing_createsSelfSignedRootAndStoresItsKey() throws GeneralSecurityException {
        final var created = platformRoot.createIfMissing(NOW).orElseThrow();

        final var certificate = PemEncoding.decodeCertificate(created.getCertificatePem());
        certificate.verify(certificate.getPublicKey());
        assertThat(created.getCertificateType(), is(CertificateType.ROOT));
        assertThat(created.getOrganizationId(), is(nullValue()));
        assertThat(created.getIssuerCertificateId(), is(nullValue()));
        assertThat(created.getSubjectDn(), is(storedForm(SubjectNames.platformRoot())));
        assertThat(created.getNotBefore(), is(NOW));
        assertThat(created.getNotAfter(), is(Instant.parse("2046-12-19T08:00:00Z")));

        final var keyCaptor = ArgumentCaptor.forClass(PrivateKey.class);
        then(keyVault).should().storePrivateKey(eq(created.getId()), keyCaptor.capture(), eq(NOW));
        assertThat(keyMatchesCertificate(keyCaptor.getValue(), certificate), is(true));
    }

    @Test
    void createIfMissing_keepsExistingRootWhoseKeyOpens() {
        final var existing = givenExistingRoot();

        final var result = platformRoot.createIfMissing(NOW);

        assertThat(result, is(Optional.of(existing)));
        then(keyVault).should().loadPrivateKey(existing.getId());
        assertNothingStored();
    }

    @Test
    void createIfMissing_failsWhenExistingRootKeyDoesNotOpen() {
        final var existing = givenExistingRoot();
        final var failure = new IllegalStateException("does not open");
        given(keyVault.loadPrivateKey(existing.getId())).willThrow(failure);

        final var thrown = assertThrows(IllegalStateException.class, () -> platformRoot.createIfMissing(NOW));

        assertThat(thrown, is(sameInstance(failure)));
        assertNothingStored();
    }

    @Test
    void createIfMissing_failsWhenRootKeyCannotBeStored() {
        final var failure = new IllegalStateException("database unavailable");
        willThrow(failure).given(keyVault).storePrivateKey(any(), any(), any());

        final var thrown = assertThrows(IllegalStateException.class, () -> platformRoot.createIfMissing(NOW));

        assertThat(thrown, is(sameInstance(failure)));
    }

    @Test
    void createIfMissing_doesNothingWithoutMasterKey() {
        given(keyVault.isConfigured()).willReturn(false);

        assertThat(platformRoot.createIfMissing(NOW), is(Optional.empty()));
        then(certificateRepository).should(never()).listActiveByType(any());
        assertNothingStored();
    }

    @Test
    void certificate_isTheActiveRoot() {
        final var existing = givenExistingRoot();

        assertThat(platformRoot.certificate(), is(Optional.of(existing)));
    }

    @Test
    void certificate_isEmptyWithoutMasterKeyEvenWhenRootExists() {
        givenExistingRoot();
        given(keyVault.isConfigured()).willReturn(false);

        assertThat(platformRoot.certificate(), is(Optional.empty()));
    }

    @Test
    void certificate_isEmptyBeforeRootIsCreated() {
        assertThat(platformRoot.certificate(), is(Optional.empty()));
    }

    @Test
    void requireSigningRoot_returnsCertificateAndKey() {
        final var existing = givenExistingRoot();
        final var privateKey = certificateAuthority.generateKeyPair().getPrivate();
        given(keyVault.loadPrivateKey(existing.getId())).willReturn(privateKey);

        final var signingRoot = platformRoot.requireSigningRoot();

        assertThat(signingRoot.row(), is(existing));
        assertThat(signingRoot.certificate(), is(PemEncoding.decodeCertificate(existing.getCertificatePem())));
        assertThat(signingRoot.privateKey(), is(sameInstance(privateKey)));
    }

    @Test
    void requireSigningRoot_refusesWithoutMasterKey() {
        givenExistingRoot();
        given(keyVault.isConfigured()).willReturn(false);

        assertRootNotConfigured(() -> platformRoot.requireSigningRoot());
        then(keyVault).should(never()).loadPrivateKey(any());
    }

    @Test
    void requireSigningRoot_refusesBeforeRootIsCreated() {
        assertRootNotConfigured(() -> platformRoot.requireSigningRoot());
    }

    @Test
    void requireSigningRoot_failsWhenKeyDoesNotOpen() {
        final var existing = givenExistingRoot();
        given(keyVault.loadPrivateKey(existing.getId())).willThrow(new IllegalStateException("does not open"));

        assertThrows(IllegalStateException.class, () -> platformRoot.requireSigningRoot());
    }

    private Certificate givenExistingRoot() {
        final var keyPair = certificateAuthority.generateKeyPair();
        final var certificate = certificateAuthority.issueRoot(keyPair, SubjectNames.platformRoot(),
                NOW.minusSeconds(3600), Instant.parse("2046-01-01T00:00:00Z"));
        final var row = Certificate.issued(null, CertificateType.ROOT, certificate, null, NOW)
                .setId(UUID.randomUUID());
        given(certificateRepository.listActiveByType(CertificateType.ROOT)).willReturn(List.of(row));
        return row;
    }

    private void assertNothingStored() {
        then(certificateRepository).should(never()).insert(any(Certificate.class));
        then(keyVault).should(never()).storePrivateKey(any(), any(), any());
    }

    private static void assertRootNotConfigured(Runnable action) {
        final var exception = assertThrows(PkiException.class, action::run);
        assertThat(exception.getCode(), is(PkiException.Code.ROOT_NOT_CONFIGURED));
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
