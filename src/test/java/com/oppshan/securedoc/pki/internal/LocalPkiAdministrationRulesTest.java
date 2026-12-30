package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateRenewal;
import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.KeyDestruction;
import com.oppshan.securedoc.pki.api.OcspResponderRenewal;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.Revocation;
import com.oppshan.securedoc.pki.api.RevocationReason;
import com.oppshan.securedoc.pki.api.RevokeRequest;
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
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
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

    @Mock
    private IntermediateLifecycle intermediateLifecycle;

    @Mock
    private OcspResponderIssuer ocspResponderIssuer;

    @Mock
    private OcspResponderLifecycle ocspResponderLifecycle;

    @Captor
    private ArgumentCaptor<Certificate> insertedCertificateCaptor;

    private LocalPkiAdministration administration;
    private UUID organizationId;

    @BeforeEach
    void setUpAdministration() {
        final var intermediateIssuer = new IntermediateIssuer(certificateRepository, certificateAuthority,
                crlDistributionPoints, keyVault);
        administration = new LocalPkiAdministration(certificateRepository, platformRoot, intermediateIssuer,
                intermediateLifecycle, ocspResponderIssuer, ocspResponderLifecycle, keyVault,
                Logger.getLogger(LocalPkiAdministrationRulesTest.class));
        organizationId = UUID.randomUUID();
        given(certificateRepository.listActiveByOrganizationIdAndType(organizationId, CertificateType.INTERMEDIATE))
                .willReturn(List.of());
        given(certificateRepository.insert(any(Certificate.class))).willAnswer(invocation ->
                invocation.<Certificate>getArgument(0).setId(UUID.randomUUID()));
        willThrow(new PkiException(PkiException.Code.ROOT_NOT_CONFIGURED, "no root"))
                .given(platformRoot).requireSigningRoot();
        given(certificateRepository.findById(any())).willReturn(Optional.empty());
        given(certificateRepository.revoke(any(), any(), any(), any())).willReturn(1);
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
        void status_withExpiredIntermediate_isNotSetUp() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            givenActiveIntermediates(intermediateRow(daysFromNow(-400), daysFromNow(-1)));

            assertThat(administration.status(organizationId).isSetUp(), is(false));
        }

        @Test
        void status_withNotYetValidIntermediate_isNotSetUp() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            givenActiveIntermediates(intermediateRow(daysFromNow(1), daysFromNow(400)));

            assertThat(administration.status(organizationId).isSetUp(), is(false));
        }

        @Test
        void status_withRetiredIntermediate_isNotSetUp() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            givenActiveIntermediates(intermediateRow(daysFromNow(-1), daysFromNow(365)).setActive(false));

            assertThat(administration.status(organizationId).isSetUp(), is(false));
        }

        @Test
        void status_withRevokedIntermediate_isNotSetUp() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            givenActiveIntermediates(intermediateRow(daysFromNow(-1), daysFromNow(365))
                    .setRevokedAt(Instant.now().minusSeconds(60)));

            assertThat(administration.status(organizationId).isSetUp(), is(false));
        }

        @Test
        void status_picksTheUsableIntermediatePastAnExpiredOne() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            final var usable = intermediateRow(daysFromNow(-1), daysFromNow(365));
            givenActiveIntermediates(intermediateRow(daysFromNow(-400), daysFromNow(-1)), usable);

            assertThat(administration.status(organizationId).intermediate().id(), is(usable.getId()));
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
        void setUp_issuesNewIntermediateWhenTheOnlyOneExpired() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            givenActiveIntermediates(intermediateRow(daysFromNow(-400), daysFromNow(-1)));

            administration.setUp(organizationId, ORGANIZATION_NAME);

            then(certificateRepository).should().insert(any(Certificate.class));
        }

        @Test
        void setUp_issuesNewIntermediateWhenTheOnlyOneIsRevoked() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            givenActiveIntermediates(intermediateRow(daysFromNow(-1), daysFromNow(365))
                    .setRevokedAt(Instant.now().minusSeconds(60)));

            administration.setUp(organizationId, ORGANIZATION_NAME);

            then(certificateRepository).should().insert(any(Certificate.class));
        }

        @Test
        void setUp_issuesNewIntermediateWhenTheOnlyOneIsRetired() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            givenActiveIntermediates(intermediateRow(daysFromNow(-1), daysFromNow(365)).setActive(false));

            administration.setUp(organizationId, ORGANIZATION_NAME);

            then(certificateRepository).should().insert(any(Certificate.class));
        }

        @Test
        void setUp_issuesNewIntermediateWhenTheOnlyOneIsNotYetValid() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            givenActiveIntermediates(intermediateRow(daysFromNow(1), daysFromNow(400)));

            administration.setUp(organizationId, ORGANIZATION_NAME);

            then(certificateRepository).should().insert(any(Certificate.class));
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
        void setUp_issuesTheNewIntermediatesOcspResponderAtTheSameMoment() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));

            administration.setUp(organizationId, ORGANIZATION_NAME);

            final var inserted = insertedIntermediate();
            then(ocspResponderIssuer).should().issue(inserted, inserted.getNotBefore());
        }

        @Test
        void setUp_whenTheResponderCantBeIssued_fails() {
            givenRoot(Instant.parse("2046-01-01T00:00:00Z"));
            given(ocspResponderIssuer.issue(any(), any())).willThrow(new IllegalStateException("key won't store"));

            assertThrows(IllegalStateException.class, () -> administration.setUp(organizationId, ORGANIZATION_NAME));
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
                    .plusYears(IntermediateIssuer.VALIDITY_YEARS).toInstant()));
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

    @Nested
    class RevokeRules {

        private final Instant revokedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        @Test
        void revoke_leaf_writesTheWithdrawalAndReturnsItRevoked() {
            final var leaf = givenStored(leafRow(organizationId));

            final var summary = administration.revoke(new RevokeRequest(organizationId, leaf.getId(),
                    RevocationReason.PRIVILEGE_WITHDRAWN, null, revokedAt));

            then(certificateRepository).should().revoke(leaf.getId(), revokedAt,
                    RevocationReason.PRIVILEGE_WITHDRAWN, null);
            assertThat(summary.id(), is(leaf.getId()));
            assertThat(summary.status(), is(CertificateStatus.REVOKED));
            assertThat(summary.revocation(), is(new Revocation(revokedAt, RevocationReason.PRIVILEGE_WITHDRAWN,
                    null)));
            assertThat(summary.documentReference(), is("doc-ref-1"));
        }

        @Test
        void revoke_intermediate_acceptsCompromiseExactlyAtItsStart() {
            final var intermediate = givenStored(intermediateRow(daysFromNow(-10), daysFromNow(365)));

            final var summary = administration.revoke(new RevokeRequest(organizationId, intermediate.getId(),
                    RevocationReason.KEY_COMPROMISE, intermediate.getNotBefore(), revokedAt));

            then(certificateRepository).should().revoke(intermediate.getId(), revokedAt,
                    RevocationReason.KEY_COMPROMISE, intermediate.getNotBefore());
            assertThat(summary.revocation().compromisedAt(), is(intermediate.getNotBefore()));
        }

        @Test
        void revoke_intermediate_acceptsCompromiseExactlyAtTheRevocation() {
            final var intermediate = givenStored(intermediateRow(daysFromNow(-10), daysFromNow(365)));

            administration.revoke(new RevokeRequest(organizationId, intermediate.getId(),
                    RevocationReason.KEY_COMPROMISE, revokedAt, revokedAt));

            then(certificateRepository).should().revoke(intermediate.getId(), revokedAt,
                    RevocationReason.KEY_COMPROMISE, revokedAt);
        }

        @Test
        void revoke_intermediate_refusesCompromiseOneSecondBeforeItsStart() {
            final var intermediate = givenStored(intermediateRow(daysFromNow(-10), daysFromNow(365)));

            assertRevokeRefused(new RevokeRequest(organizationId, intermediate.getId(),
                            RevocationReason.KEY_COMPROMISE, intermediate.getNotBefore().minusSeconds(1), revokedAt),
                    PkiException.Code.INVALID_COMPROMISE_TIME);
        }

        @Test
        void revoke_intermediate_refusesCompromiseOneSecondAfterTheRevocation() {
            final var intermediate = givenStored(intermediateRow(daysFromNow(-10), daysFromNow(365)));

            assertRevokeRefused(new RevokeRequest(organizationId, intermediate.getId(),
                            RevocationReason.KEY_COMPROMISE, revokedAt.plusSeconds(1), revokedAt),
                    PkiException.Code.INVALID_COMPROMISE_TIME);
        }

        @Test
        void revoke_intermediate_refusesWithoutCompromiseTime() {
            final var intermediate = givenStored(intermediateRow(daysFromNow(-10), daysFromNow(365)));

            assertRevokeRefused(new RevokeRequest(organizationId, intermediate.getId(),
                    RevocationReason.KEY_COMPROMISE, null, revokedAt), PkiException.Code.INVALID_COMPROMISE_TIME);
        }

        @Test
        void revoke_intermediate_refusesAnyReasonButKeyCompromise() {
            final var intermediate = givenStored(intermediateRow(daysFromNow(-10), daysFromNow(365)));

            assertRevokeRefused(new RevokeRequest(organizationId, intermediate.getId(),
                    RevocationReason.PRIVILEGE_WITHDRAWN, null, revokedAt), PkiException.Code.REASON_NOT_ALLOWED);
        }

        @Test
        void revoke_leaf_refusesKeyCompromise() {
            final var leaf = givenStored(leafRow(organizationId));

            assertRevokeRefused(new RevokeRequest(organizationId, leaf.getId(),
                    RevocationReason.KEY_COMPROMISE, revokedAt, revokedAt), PkiException.Code.REASON_NOT_ALLOWED);
        }

        @Test
        void revoke_leaf_refusesACompromiseTime() {
            final var leaf = givenStored(leafRow(organizationId));

            assertRevokeRefused(new RevokeRequest(organizationId, leaf.getId(),
                    RevocationReason.PRIVILEGE_WITHDRAWN, revokedAt, revokedAt), PkiException.Code.REASON_NOT_ALLOWED);
        }

        @Test
        void revoke_refusesTheRootAsUnknown() {
            final var root = givenStored(givenRoot(Instant.parse("2046-01-01T00:00:00Z")).row());

            assertRevokeRefused(new RevokeRequest(organizationId, root.getId(),
                    RevocationReason.KEY_COMPROMISE, revokedAt, revokedAt), PkiException.Code.UNKNOWN_CERTIFICATE);
        }

        @Test
        void revoke_refusesAnOcspResponderAsUnknown() {
            final var responder = givenStored(intermediateRow(daysFromNow(-1), daysFromNow(89))
                    .setCertificateType(CertificateType.OCSP_RESPONDER));

            assertRevokeRefused(new RevokeRequest(organizationId, responder.getId(),
                    RevocationReason.KEY_COMPROMISE, revokedAt, revokedAt), PkiException.Code.UNKNOWN_CERTIFICATE);
            then(certificateRepository).should(never()).revoke(any(), any(), any(), any());
        }

        @Test
        void revoke_refusesAnotherOrganizationsCertificateAsUnknown() {
            final var leaf = givenStored(leafRow(UUID.randomUUID()));

            assertRevokeRefused(new RevokeRequest(organizationId, leaf.getId(),
                    RevocationReason.PRIVILEGE_WITHDRAWN, null, revokedAt), PkiException.Code.UNKNOWN_CERTIFICATE);
        }

        @Test
        void revoke_refusesAnUnknownCertificate() {
            assertRevokeRefused(new RevokeRequest(organizationId, UUID.randomUUID(),
                    RevocationReason.PRIVILEGE_WITHDRAWN, null, revokedAt), PkiException.Code.UNKNOWN_CERTIFICATE);
        }

        @Test
        void revoke_refusesAnAlreadyRevokedCertificate() {
            final var leaf = givenStored(leafRow(organizationId).setRevokedAt(revokedAt.minusSeconds(60)));

            assertRevokeRefused(new RevokeRequest(organizationId, leaf.getId(),
                    RevocationReason.PRIVILEGE_WITHDRAWN, null, revokedAt), PkiException.Code.ALREADY_REVOKED);
        }

        @Test
        void revoke_reportsAlreadyRevokedWhenAnotherRevocationWonTheRace() {
            final var leaf = givenStored(leafRow(organizationId));
            given(certificateRepository.revoke(any(), any(), any(), any())).willReturn(0);

            final var exception = assertThrows(PkiException.class, () -> administration.revoke(
                    new RevokeRequest(organizationId, leaf.getId(), RevocationReason.PRIVILEGE_WITHDRAWN, null,
                            revokedAt)));

            assertThat(exception.getCode(), is(PkiException.Code.ALREADY_REVOKED));
        }

        private void assertRevokeRefused(RevokeRequest revokeRequest, PkiException.Code code) {
            final var exception = assertThrows(PkiException.class, () -> administration.revoke(revokeRequest));
            assertThat(exception.getCode(), is(code));
            then(certificateRepository).should(never()).revoke(any(), any(), any(), any());
        }
    }

    @Nested
    class LookupRules {

        @Test
        void certificate_summarizesTheOrganizationsOwnLeaf() {
            final var leaf = givenStored(leafRow(organizationId));

            final var summary = administration.certificate(organizationId, leaf.getId()).orElseThrow();

            assertThat(summary.id(), is(leaf.getId()));
            assertThat(summary.approverName(), is("Ana Reyes"));
        }

        @Test
        void certificate_isEmptyForAnotherOrganizationsCertificate() {
            final var leaf = givenStored(leafRow(UUID.randomUUID()));

            assertThat(administration.certificate(organizationId, leaf.getId()).isPresent(), is(false));
        }

        @Test
        void certificate_isEmptyForTheRoot() {
            final var root = givenStored(givenRoot(Instant.parse("2046-01-01T00:00:00Z")).row());

            assertThat(administration.certificate(organizationId, root.getId()).isPresent(), is(false));
        }

        @Test
        void certificate_isEmptyForAnUnknownId() {
            assertThat(administration.certificate(organizationId, UUID.randomUUID()).isPresent(), is(false));
        }

        @Test
        void revokedCertificates_summarizesTheRevokedRowsInOrder() {
            final var newer = leafRow(organizationId).setRevokedAt(Instant.now().minusSeconds(10));
            final var older = intermediateRow(daysFromNow(-10), daysFromNow(365))
                    .setRevokedAt(Instant.now().minusSeconds(100))
                    .setRevocationReason(RevocationReason.KEY_COMPROMISE);
            given(certificateRepository.listRevokedByOrganizationId(organizationId))
                    .willReturn(List.of(newer, older));

            final var revoked = administration.revokedCertificates(organizationId);

            assertThat(revoked.stream().map(summary -> summary.id()).toList(),
                    contains(newer.getId(), older.getId()));
            assertThat(revoked.get(1).revocation().reason(), is(RevocationReason.KEY_COMPROMISE));
        }

        @Test
        void revokedCertificates_isEmptyWhenNothingIsRevoked() {
            given(certificateRepository.listRevokedByOrganizationId(organizationId)).willReturn(List.of());

            assertThat(administration.revokedCertificates(organizationId), is(empty()));
        }
    }

    @Nested
    class RenewalRules {

        private final Instant now = Instant.parse("2030-11-02T08:15:30.750Z");
        private final Instant wholeSecond = Instant.parse("2030-11-02T08:15:30Z");

        @BeforeEach
        void givenMasterKey() {
            given(keyVault.isConfigured()).willReturn(true);
        }

        @Test
        void renewDueIntermediates_renewsEachDueOneAtTheWholeSecond() {
            final var firstId = UUID.randomUUID();
            final var secondId = UUID.randomUUID();
            final var firstRenewal = renewal();
            final var secondRenewal = renewal();
            given(intermediateLifecycle.listDueIntermediateIds(wholeSecond)).willReturn(List.of(firstId, secondId));
            given(intermediateLifecycle.renew(firstId, wholeSecond)).willReturn(Optional.of(firstRenewal));
            given(intermediateLifecycle.renew(secondId, wholeSecond)).willReturn(Optional.of(secondRenewal));

            assertThat(administration.renewDueIntermediates(now), contains(firstRenewal, secondRenewal));
        }

        @Test
        void renewDueIntermediates_carriesOnPastOneThatFails() {
            final var failingId = UUID.randomUUID();
            final var nextId = UUID.randomUUID();
            final var nextRenewal = renewal();
            given(intermediateLifecycle.listDueIntermediateIds(wholeSecond)).willReturn(List.of(failingId, nextId));
            given(intermediateLifecycle.renew(failingId, wholeSecond))
                    .willThrow(new IllegalStateException("database hiccup"));
            given(intermediateLifecycle.renew(nextId, wholeSecond)).willReturn(Optional.of(nextRenewal));

            assertThat(administration.renewDueIntermediates(now), contains(nextRenewal));
        }

        @Test
        void renewDueIntermediates_leavesOutOnesThatWereSkipped() {
            final var skippedId = UUID.randomUUID();
            given(intermediateLifecycle.listDueIntermediateIds(wholeSecond)).willReturn(List.of(skippedId));
            given(intermediateLifecycle.renew(skippedId, wholeSecond)).willReturn(Optional.empty());

            assertThat(administration.renewDueIntermediates(now), is(empty()));
        }

        @Test
        void renewDueIntermediates_withoutMasterKey_renewsNothing() {
            given(keyVault.isConfigured()).willReturn(false);

            assertThat(administration.renewDueIntermediates(now), is(empty()));
            then(intermediateLifecycle).should(never()).listDueIntermediateIds(any());
            then(intermediateLifecycle).should(never()).renew(any(), any());
        }

        @Test
        void destroyExpiredKeys_deletesEachAndCarriesOnPastOneThatFails() {
            final var failingId = UUID.randomUUID();
            final var nextId = UUID.randomUUID();
            final var destruction = new KeyDestruction(organizationId, nextId, now.minusSeconds(1));
            given(intermediateLifecycle.listExpiredKeyHolderIds(now)).willReturn(List.of(failingId, nextId));
            given(intermediateLifecycle.destroyKey(failingId, now))
                    .willThrow(new IllegalStateException("database hiccup"));
            given(intermediateLifecycle.destroyKey(nextId, now)).willReturn(Optional.of(destruction));

            assertThat(administration.destroyExpiredKeys(now), contains(destruction));
        }

        @Test
        void renewOcspResponders_ensuresEachValidIntermediatesResponderAtTheWholeSecond() {
            final var firstId = UUID.randomUUID();
            final var secondId = UUID.randomUUID();
            final var first = responderRenewal(firstId);
            given(ocspResponderLifecycle.listValidIntermediateIds(wholeSecond)).willReturn(List.of(firstId, secondId));
            given(ocspResponderLifecycle.ensureResponder(firstId, wholeSecond)).willReturn(Optional.of(first));
            given(ocspResponderLifecycle.ensureResponder(secondId, wholeSecond)).willReturn(Optional.empty());

            assertThat(administration.renewOcspResponders(now), contains(first));
        }

        @Test
        void renewOcspResponders_carriesOnPastOneThatFails() {
            final var failingId = UUID.randomUUID();
            final var nextId = UUID.randomUUID();
            final var next = responderRenewal(nextId);
            given(ocspResponderLifecycle.listValidIntermediateIds(wholeSecond)).willReturn(List.of(failingId, nextId));
            given(ocspResponderLifecycle.ensureResponder(failingId, wholeSecond))
                    .willThrow(new IllegalStateException("database hiccup"));
            given(ocspResponderLifecycle.ensureResponder(nextId, wholeSecond)).willReturn(Optional.of(next));

            assertThat(administration.renewOcspResponders(now), contains(next));
        }

        @Test
        void renewOcspResponders_withoutMasterKey_issuesNothing() {
            given(keyVault.isConfigured()).willReturn(false);

            assertThat(administration.renewOcspResponders(now), is(empty()));
            then(ocspResponderLifecycle).should(never()).listValidIntermediateIds(any());
            then(ocspResponderLifecycle).should(never()).ensureResponder(any(), any());
        }

        @Test
        void destroyExpiredKeys_needsNoMasterKey() {
            given(keyVault.isConfigured()).willReturn(false);
            final var expiredId = UUID.randomUUID();
            final var destruction = new KeyDestruction(organizationId, expiredId, now.minusSeconds(1));
            given(intermediateLifecycle.listExpiredKeyHolderIds(now)).willReturn(List.of(expiredId));
            given(intermediateLifecycle.destroyKey(expiredId, now)).willReturn(Optional.of(destruction));

            assertThat(administration.destroyExpiredKeys(now), contains(destruction));
        }

        @Test
        void destroyExpiredKeys_withNothingExpired_deletesNothing() {
            given(intermediateLifecycle.listExpiredKeyHolderIds(now)).willReturn(List.of());

            assertThat(administration.destroyExpiredKeys(now), is(empty()));
            then(intermediateLifecycle).should(never()).destroyKey(any(), any());
        }

        @Test
        void intermediates_listsEveryIntermediateNewestFirstWithItsState() {
            final var current = intermediateRow(daysFromNow(-1), daysFromNow(365));
            final var retiredAt = daysFromNow(-1);
            final var retired = intermediateRow(daysFromNow(-1800), daysFromNow(30))
                    .setActive(false)
                    .setRetiredAt(retiredAt);
            given(certificateRepository.listByOrganizationIdAndType(organizationId, CertificateType.INTERMEDIATE))
                    .willReturn(List.of(current, retired));

            final var intermediates = administration.intermediates(organizationId);

            assertThat(intermediates.stream().map(summary -> summary.id()).toList(),
                    contains(current.getId(), retired.getId()));
            assertThat(intermediates.get(0).status(), is(CertificateStatus.VALID));
            assertThat(intermediates.get(1).status(), is(CertificateStatus.RETIRED));
            assertThat(intermediates.get(1).retiredAt(), is(retiredAt));
        }

        private OcspResponderRenewal responderRenewal(UUID intermediateId) {
            final var issued = intermediateRow(daysFromNow(0), daysFromNow(90))
                    .setCertificateType(CertificateType.OCSP_RESPONDER)
                    .toSummary(Instant.now());
            return new OcspResponderRenewal(organizationId, intermediateId, issued, null);
        }

        private CertificateRenewal renewal() {
            final var retired = intermediateRow(daysFromNow(-1800), daysFromNow(60)).toSummary(Instant.now());
            final var issued = intermediateRow(daysFromNow(0), daysFromNow(1800)).toSummary(Instant.now());
            return new CertificateRenewal(organizationId, retired, issued);
        }
    }

    private Certificate givenStored(Certificate certificate) {
        given(certificateRepository.findById(certificate.getId())).willReturn(Optional.of(certificate));
        return certificate;
    }

    private void givenActiveIntermediates(Certificate... intermediates) {
        given(certificateRepository.listActiveByOrganizationIdAndType(organizationId, CertificateType.INTERMEDIATE))
                .willReturn(List.of(intermediates));
    }

    private Certificate intermediateRow(Instant notBefore, Instant notAfter) {
        final var certificate = certificateAuthority.issueRoot(certificateAuthority.generateKeyPair(),
                SubjectNames.intermediate(ORGANIZATION_NAME, 2026), notBefore, notAfter);
        return Certificate.issued(organizationId, CertificateType.INTERMEDIATE, certificate, UUID.randomUUID(),
                notBefore).setId(UUID.randomUUID());
    }

    private Certificate leafRow(UUID leafOrganizationId) {
        final var notBefore = daysFromNow(-1);
        final var certificate = certificateAuthority.issueRoot(certificateAuthority.generateKeyPair(),
                SubjectNames.leaf(ORGANIZATION_NAME, "doc-ref-1", "Ana Reyes"), notBefore, daysFromNow(365));
        return Certificate.issued(leafOrganizationId, CertificateType.LEAF, certificate, UUID.randomUUID(),
                notBefore).setId(UUID.randomUUID());
    }

    private static Instant daysFromNow(int days) {
        return Instant.now().plus(days, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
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
