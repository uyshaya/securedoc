package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.RevocationReason;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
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

import java.security.PrivateKey;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;

/**
 * Rules of {@link IntermediateLifecycle}: when an intermediate is renewed,
 * what the renewal writes, and when an expired intermediate's key is
 * deleted. The repository, root and key vault are mocked; keys and
 * certificates are real.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class IntermediateLifecycleTest {

    private static final String ORGANIZATION_NAME = "Barangay San Roque, \"Uno\"";
    private static final Instant NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final Instant ROOT_NOT_AFTER = Instant.parse("2046-01-01T00:00:00Z");
    private static final Instant SIXTY_DAYS_BEFORE_EXPIRY = NOT_AFTER.minus(60, ChronoUnit.DAYS);

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();
    private final CrlDistributionPoints crlDistributionPoints = new CrlDistributionPoints("https://securedoc.example");

    @Mock
    private CertificateRepository certificateRepository;

    @Mock
    private PlatformRoot platformRoot;

    @Mock
    private KeyVault keyVault;

    @Mock
    private OcspResponderIssuer ocspResponderIssuer;

    @Captor
    private ArgumentCaptor<Certificate> insertedCaptor;

    private IntermediateLifecycle lifecycle;
    private UUID organizationId;
    private PlatformRoot.SigningRoot root;
    private Certificate current;

    @BeforeEach
    void setUpLifecycle() {
        final var intermediateIssuer = new IntermediateIssuer(certificateRepository, certificateAuthority,
                crlDistributionPoints, keyVault);
        lifecycle = new IntermediateLifecycle(certificateRepository, platformRoot, intermediateIssuer,
                ocspResponderIssuer, keyVault, Logger.getLogger(IntermediateLifecycleTest.class));
        organizationId = UUID.randomUUID();
        root = givenRoot(ROOT_NOT_AFTER);
        current = intermediateRow(NOT_BEFORE, NOT_AFTER);
        given(certificateRepository.retire(any(), any())).willReturn(1);
        given(certificateRepository.insert(any(Certificate.class))).willAnswer(invocation ->
                invocation.<Certificate>getArgument(0).setId(UUID.randomUUID()));
        given(certificateRepository.findById(any())).willReturn(Optional.empty());
        givenStored(current);
    }

    @Nested
    class Renewing {

        @Test
        void renew_exactlySixtyDaysBeforeExpiry_retiresTheOldOneAndIssuesItsSuccessor() {
            final var renewal = lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY).orElseThrow();

            then(certificateRepository).should().retire(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY);
            final var successor = insertedSuccessor();
            assertThat(renewal.organizationId(), is(organizationId));
            assertThat(renewal.issued().id(), is(successor.getId()));
            assertThat(renewal.retired().id(), is(current.getId()));
            assertThat(renewal.retired().status(), is(CertificateStatus.RETIRED));
            assertThat(renewal.retired().retiredAt(), is(SIXTY_DAYS_BEFORE_EXPIRY));
            assertThat(renewal.issued().status(), is(CertificateStatus.VALID));
        }

        @Test
        void renew_issuesTheSuccessorsOcspResponderInTheSameStep() {
            lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY);

            final var successor = insertedSuccessor();
            then(ocspResponderIssuer).should().issue(successor, SIXTY_DAYS_BEFORE_EXPIRY);
        }

        @Test
        void renew_whenTheSuccessorsResponderCantBeIssued_failsSoTheTransactionRollsBack() {
            final var responderFailure = new IllegalStateException("responder key won't store");
            given(ocspResponderIssuer.issue(any(), any())).willThrow(responderFailure);

            final var exception = assertThrows(IllegalStateException.class,
                    () -> lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY));

            assertThat(exception, is(responderFailure));
        }

        @Test
        void renew_issuesTheSuccessorUnderTheRootForTheSameOrganization() throws Exception {
            lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY);

            final var successor = insertedSuccessor();
            final var certificate = PemEncoding.decodeCertificate(successor.getCertificatePem());
            certificate.verify(root.certificate().getPublicKey());
            assertThat(successor.getOrganizationId(), is(organizationId));
            assertThat(successor.getCertificateType(), is(CertificateType.INTERMEDIATE));
            assertThat(successor.getIssuerCertificateId(), is(root.row().getId()));
            assertThat(SubjectNames.organizationOf(certificate), is(ORGANIZATION_NAME));
            assertThat(commonName(certificate), is(ORGANIZATION_NAME + " Issuing CA 2030"));
        }

        @Test
        void renew_makesTheSuccessorValidFromNowForFiveYears() {
            lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY);

            final var successor = insertedSuccessor();
            assertThat(successor.getNotBefore(), is(SIXTY_DAYS_BEFORE_EXPIRY));
            assertThat(successor.getNotAfter(), is(SIXTY_DAYS_BEFORE_EXPIRY.atZone(ZoneOffset.UTC)
                    .plusYears(IntermediateIssuer.VALIDITY_YEARS).toInstant()));
        }

        @Test
        void renew_storesTheSuccessorsKeyUnderTheSuccessor() {
            lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY);

            final var successor = insertedSuccessor();
            final var keyCaptor = ArgumentCaptor.forClass(PrivateKey.class);
            then(keyVault).should().storePrivateKey(eq(successor.getId()), keyCaptor.capture(),
                    eq(SIXTY_DAYS_BEFORE_EXPIRY));
            assertThat(keyCaptor.getValue().getAlgorithm(), is("EC"));
        }

        @Test
        void renew_endsTheSuccessorWithTheRootWhenTheRootExpiresSooner() {
            final var rootNotAfter = NOT_AFTER.plusSeconds(1);
            givenRoot(rootNotAfter);

            lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY).orElseThrow();

            assertThat(insertedSuccessor().getNotAfter(), is(rootNotAfter));
        }

        @Test
        void renew_whenTheRootExpiresWithTheIntermediate_skipsAndWritesNothing() {
            givenRoot(NOT_AFTER);

            final var renewal = lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY);

            assertThat(renewal.isPresent(), is(false));
            assertNothingWritten();
        }

        @Test
        void renew_whenTheRootExpiresFirst_skipsAndWritesNothing() {
            givenRoot(NOT_AFTER.minusSeconds(1));

            final var renewal = lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY);

            assertThat(renewal.isPresent(), is(false));
            assertNothingWritten();
        }

        @Test
        void renew_oneSecondBeforeTheWindowOpens_writesNothing() {
            final var renewal = lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY.minusSeconds(1));

            assertThat(renewal.isPresent(), is(false));
            assertNothingWritten();
        }

        @Test
        void renew_atExactlyTheExpiry_stillRenews() {
            final var renewal = lifecycle.renew(current.getId(), NOT_AFTER);

            assertThat(renewal.isPresent(), is(true));
        }

        @Test
        void renew_onceExpired_writesNothing() {
            final var renewal = lifecycle.renew(current.getId(), NOT_AFTER.plusSeconds(1));

            assertThat(renewal.isPresent(), is(false));
            assertNothingWritten();
        }

        @Test
        void renew_whenRevokedMeanwhile_writesNothing() {
            current.setRevokedAt(SIXTY_DAYS_BEFORE_EXPIRY).setRevocationReason(RevocationReason.KEY_COMPROMISE);

            final var renewal = lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY);

            assertThat(renewal.isPresent(), is(false));
            assertNothingWritten();
        }

        @Test
        void renew_whenAlreadyRetired_writesNothing() {
            current.setActive(false).setRetiredAt(SIXTY_DAYS_BEFORE_EXPIRY.minusSeconds(1));

            final var renewal = lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY);

            assertThat(renewal.isPresent(), is(false));
            assertNothingWritten();
        }

        @Test
        void renew_whenTheCertificateIsGone_writesNothing() {
            final var renewal = lifecycle.renew(UUID.randomUUID(), SIXTY_DAYS_BEFORE_EXPIRY);

            assertThat(renewal.isPresent(), is(false));
            assertNothingWritten();
        }

        @Test
        void renew_aLeaf_writesNothing() {
            final var leaf = givenStored(leafRow());

            final var renewal = lifecycle.renew(leaf.getId(), SIXTY_DAYS_BEFORE_EXPIRY);

            assertThat(renewal.isPresent(), is(false));
            assertNothingWritten();
        }

        @Test
        void renew_whenAnotherRenewalRetiredItFirst_issuesNothing() {
            given(certificateRepository.retire(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY)).willReturn(0);

            final var renewal = lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY);

            assertThat(renewal.isPresent(), is(false));
            then(certificateRepository).should(never()).insert(any(Certificate.class));
            then(keyVault).should(never()).storePrivateKey(any(), any(), any());
        }

        @Test
        void renew_withoutASigningRoot_refusesBeforeRetiring() {
            willThrow(new PkiException(PkiException.Code.ROOT_NOT_CONFIGURED, "no root"))
                    .given(platformRoot).requireSigningRoot();

            final var exception = assertThrows(PkiException.class,
                    () -> lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY));

            assertThat(exception.getCode(), is(PkiException.Code.ROOT_NOT_CONFIGURED));
            assertNothingWritten();
        }

        @Test
        void renew_whenTheKeyCantBeStored_failsSoTheTransactionRollsBack() {
            final var storeFailure = new IllegalStateException("No PKI master key configured");
            willThrow(storeFailure).given(keyVault).storePrivateKey(any(), any(), any());

            final var exception = assertThrows(IllegalStateException.class,
                    () -> lifecycle.renew(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY));

            assertThat(exception, is(storeFailure));
        }

        private void assertNothingWritten() {
            then(certificateRepository).should(never()).retire(any(), any());
            then(certificateRepository).should(never()).insert(any(Certificate.class));
            then(keyVault).should(never()).storePrivateKey(any(), any(), any());
            then(ocspResponderIssuer).should(never()).issue(any(), any());
        }
    }

    @Nested
    class DestroyingKeys {

        @Test
        void destroyKey_oneSecondAfterExpiry_deletesTheKeyAndReportsIt() {
            given(keyVault.destroyPrivateKey(current.getId())).willReturn(true);

            final var destruction = lifecycle.destroyKey(current.getId(), NOT_AFTER.plusSeconds(1)).orElseThrow();

            assertThat(destruction.organizationId(), is(organizationId));
            assertThat(destruction.certificateId(), is(current.getId()));
            assertThat(destruction.expiredAt(), is(NOT_AFTER));
            then(certificateRepository).should(never()).delete(any(Certificate.class));
        }

        @Test
        void destroyKey_atExactlyTheExpiry_keepsTheKey() {
            final var destruction = lifecycle.destroyKey(current.getId(), NOT_AFTER);

            assertThat(destruction.isPresent(), is(false));
            then(keyVault).should(never()).destroyPrivateKey(any());
        }

        @Test
        void destroyKey_ofARetiredIntermediateStillValid_keepsTheKey() {
            current.setActive(false).setRetiredAt(SIXTY_DAYS_BEFORE_EXPIRY);

            final var destruction = lifecycle.destroyKey(current.getId(), SIXTY_DAYS_BEFORE_EXPIRY.plusSeconds(1));

            assertThat(destruction.isPresent(), is(false));
            then(keyVault).should(never()).destroyPrivateKey(any());
        }

        @Test
        void destroyKey_ofARevokedIntermediateOnceExpired_deletesTheKey() {
            current.setRevokedAt(NOT_BEFORE.plusSeconds(60)).setRevocationReason(RevocationReason.KEY_COMPROMISE);
            given(keyVault.destroyPrivateKey(current.getId())).willReturn(true);

            final var destruction = lifecycle.destroyKey(current.getId(), NOT_AFTER.plusSeconds(1));

            assertThat(destruction.isPresent(), is(true));
        }

        @Test
        void destroyKey_ofAnOcspResponderOnceExpired_deletesTheKey() {
            final var responder = givenStored(intermediateRow(NOT_BEFORE, NOT_BEFORE.plus(Duration.ofDays(90)))
                    .setCertificateType(CertificateType.OCSP_RESPONDER));
            given(keyVault.destroyPrivateKey(responder.getId())).willReturn(true);

            final var destruction = lifecycle.destroyKey(responder.getId(), responder.getNotAfter().plusSeconds(1))
                    .orElseThrow();

            assertThat(destruction.certificateId(), is(responder.getId()));
            assertThat(destruction.expiredAt(), is(responder.getNotAfter()));
        }

        @Test
        void destroyKey_ofAnOcspResponderAtExactlyItsExpiry_keepsTheKey() {
            final var responder = givenStored(intermediateRow(NOT_BEFORE, NOT_BEFORE.plus(Duration.ofDays(90)))
                    .setCertificateType(CertificateType.OCSP_RESPONDER));

            assertThat(lifecycle.destroyKey(responder.getId(), responder.getNotAfter()).isPresent(), is(false));
            then(keyVault).should(never()).destroyPrivateKey(any());
        }

        @Test
        void destroyKey_ofTheRoot_keepsTheKey() {
            givenStored(root.row());

            final var destruction = lifecycle.destroyKey(root.row().getId(), ROOT_NOT_AFTER.plusSeconds(1));

            assertThat(destruction.isPresent(), is(false));
            then(keyVault).should(never()).destroyPrivateKey(any());
        }

        @Test
        void destroyKey_whenNoKeyIsStoredAnyMore_reportsNothing() {
            given(keyVault.destroyPrivateKey(current.getId())).willReturn(false);

            final var destruction = lifecycle.destroyKey(current.getId(), NOT_AFTER.plusSeconds(1));

            assertThat(destruction.isPresent(), is(false));
        }

        @Test
        void destroyKey_whenTheCertificateIsGone_reportsNothing() {
            final var destruction = lifecycle.destroyKey(UUID.randomUUID(), NOT_AFTER.plusSeconds(1));

            assertThat(destruction.isPresent(), is(false));
            then(keyVault).should(never()).destroyPrivateKey(any());
        }
    }

    @Nested
    class Listing {

        @Test
        void listDueIntermediateIds_asksForIntermediatesExpiringWithinSixtyDays() {
            given(certificateRepository.listDueForRenewal(CertificateType.INTERMEDIATE, SIXTY_DAYS_BEFORE_EXPIRY,
                    NOT_AFTER)).willReturn(List.of(current));

            assertThat(lifecycle.listDueIntermediateIds(SIXTY_DAYS_BEFORE_EXPIRY), contains(current.getId()));
        }

        @Test
        void listExpiredKeyHolderIds_listsExpiredIntermediatesThenExpiredResponders() {
            final var now = NOT_AFTER.plusSeconds(1);
            final var responder = intermediateRow(NOT_BEFORE, NOT_BEFORE.plus(Duration.ofDays(90)))
                    .setCertificateType(CertificateType.OCSP_RESPONDER);
            given(certificateRepository.listExpiredWithStoredKey(CertificateType.INTERMEDIATE, now))
                    .willReturn(List.of(current));
            given(certificateRepository.listExpiredWithStoredKey(CertificateType.OCSP_RESPONDER, now))
                    .willReturn(List.of(responder));

            assertThat(lifecycle.listExpiredKeyHolderIds(now), contains(current.getId(), responder.getId()));
            then(certificateRepository).should(never()).listExpiredWithStoredKey(eq(CertificateType.ROOT), any());
            then(certificateRepository).should(never()).listExpiredWithStoredKey(eq(CertificateType.LEAF), any());
        }
    }

    private Certificate insertedSuccessor() {
        then(certificateRepository).should().insert(insertedCaptor.capture());
        return insertedCaptor.getValue();
    }

    private Certificate givenStored(Certificate certificate) {
        given(certificateRepository.findById(certificate.getId())).willReturn(Optional.of(certificate));
        return certificate;
    }

    private Certificate intermediateRow(Instant notBefore, Instant notAfter) {
        final var certificate = certificateAuthority.issueIntermediate(certificateAuthority.generateKeyPair()
                        .getPublic(), SubjectNames.intermediate(ORGANIZATION_NAME, 2026), root.privateKey(),
                root.certificate(), notBefore, notAfter, crlDistributionPoints.forIssuer(root.row().getId()));
        return Certificate.issued(organizationId, CertificateType.INTERMEDIATE, certificate, root.row().getId(),
                notBefore).setId(UUID.randomUUID());
    }

    private Certificate leafRow() {
        final var certificate = certificateAuthority.issueRoot(certificateAuthority.generateKeyPair(),
                SubjectNames.leaf(ORGANIZATION_NAME, "doc-ref-1", "Ana Reyes"), NOT_BEFORE, NOT_AFTER);
        return Certificate.issued(organizationId, CertificateType.LEAF, certificate, current.getId(), NOT_BEFORE)
                .setId(UUID.randomUUID());
    }

    private PlatformRoot.SigningRoot givenRoot(Instant notAfter) {
        final var keyPair = certificateAuthority.generateKeyPair();
        final var notBefore = Instant.parse("2025-12-01T00:00:00Z");
        final var certificate = certificateAuthority.issueRoot(keyPair, SubjectNames.platformRoot(),
                notBefore, notAfter);
        final var row = Certificate.issued(null, CertificateType.ROOT, certificate, null, notBefore)
                .setId(UUID.randomUUID());
        final var signingRoot = new PlatformRoot.SigningRoot(row, certificate, keyPair.getPrivate());
        willReturn(signingRoot).given(platformRoot).requireSigningRoot();
        return signingRoot;
    }

    private static String commonName(X509Certificate certificate) throws CertificateEncodingException {
        return new JcaX509CertificateHolder(certificate).getSubject().getRDNs(BCStyle.CN)[0].getFirst().getValue()
                .toString();
    }
}
