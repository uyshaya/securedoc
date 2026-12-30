package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.RevocationReason;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.UnaryOperator;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

/**
 * Renewal and key deletion against MySQL: the queries that find the work,
 * the guarded retire, and what each step leaves in the database.
 *
 * <p>Rows are valid around mid-2037, years after the test run, so the
 * renewal job other tests run at the real time never sees them. Columns
 * written with the current time ({@code created_at}, {@code revoked_at},
 * {@code compromised_at}) are MySQL {@code TIMESTAMP}s, which end in
 * January 2038.
 */
@QuarkusTest
class IntermediateLifecycleDatabaseTest {

    private static final Instant MOMENT = Instant.parse("2037-06-01T00:00:00Z");

    @Inject
    IntermediateLifecycle intermediateLifecycle;

    @Inject
    PkiAdministration pkiAdministration;

    @Inject
    PlatformRoot platformRoot;

    @Inject
    CertificateAuthority certificateAuthority;

    @Inject
    CertificateRepository certificateRepository;

    @Inject
    AsymmetricKeyRepository asymmetricKeyRepository;

    @Inject
    SymmetricKeyRepository symmetricKeyRepository;

    @Inject
    KeyVault keyVault;

    @Test
    void listDueIntermediateIds_findsOnlyActiveValidOnesExpiringWithinSixtyDays() {
        final var organizationId = UUID.randomUUID();
        final var dueExactly = insert(organizationId, MOMENT.minus(365, ChronoUnit.DAYS),
                MOMENT.plus(60, ChronoUnit.DAYS));
        final var oneSecondOutside = insert(organizationId, MOMENT.minus(365, ChronoUnit.DAYS),
                MOMENT.plus(60, ChronoUnit.DAYS).plusSeconds(1));
        final var expired = insert(organizationId, MOMENT.minus(365, ChronoUnit.DAYS), MOMENT.minusSeconds(1));
        final var notYetValid = insert(organizationId, MOMENT.plusSeconds(1), MOMENT.plus(30, ChronoUnit.DAYS));
        final var retired = insert(organizationId, MOMENT.minus(365, ChronoUnit.DAYS),
                MOMENT.plus(30, ChronoUnit.DAYS), row -> row.setActive(false).setRetiredAt(MOMENT));
        final var revoked = insert(organizationId, MOMENT.minus(365, ChronoUnit.DAYS),
                MOMENT.plus(30, ChronoUnit.DAYS), row -> row.setRevokedAt(MOMENT.minus(1, ChronoUnit.DAYS))
                        .setRevocationReason(RevocationReason.KEY_COMPROMISE)
                        .setCompromisedAt(MOMENT.minus(2, ChronoUnit.DAYS)));
        final var ours = Set.of(dueExactly, oneSecondOutside, expired, notYetValid, retired, revoked);

        final var due = intermediateLifecycle.listDueIntermediateIds(MOMENT).stream()
                .filter(ours::contains)
                .toList();

        assertThat(due, contains(dueExactly));
    }

    @Test
    void retire_changesTheRowOnceAndRecordsWhen() {
        final var intermediateId = insert(UUID.randomUUID(), MOMENT.minus(365, ChronoUnit.DAYS),
                MOMENT.plus(30, ChronoUnit.DAYS));

        final int first = inTransaction(() -> certificateRepository.retire(intermediateId, MOMENT));
        final int second = inTransaction(() -> certificateRepository.retire(intermediateId, MOMENT.plusSeconds(60)));

        assertThat(first, is(1));
        assertThat(second, is(0));
        final var stored = inTransaction(() -> certificateRepository.findById(intermediateId).orElseThrow());
        assertThat(stored.isActive(), is(false));
        assertThat(stored.getRetiredAt(), is(MOMENT));
        assertThat(stored.statusAt(MOMENT), is(CertificateStatus.RETIRED));
    }

    @Test
    void listExpiredKeyHolderIds_findsExpiredIntermediatesThatStillHaveAKey() {
        final var organizationId = UUID.randomUUID();
        final var expiredWithKey = insertWithKey(organizationId, MOMENT.minus(365, ChronoUnit.DAYS),
                MOMENT.minusSeconds(1));
        final var expiredWithoutKey = insert(organizationId, MOMENT.minus(365, ChronoUnit.DAYS),
                MOMENT.minusSeconds(1));
        final var endingNowWithKey = insertWithKey(organizationId, MOMENT.minus(365, ChronoUnit.DAYS), MOMENT);
        final var ours = Set.of(expiredWithKey, expiredWithoutKey, endingNowWithKey);

        final var expired = intermediateLifecycle.listExpiredKeyHolderIds(MOMENT).stream()
                .filter(ours::contains)
                .toList();

        assertThat(expired, contains(expiredWithKey));
    }

    @Test
    void listExpiredKeyHolderIds_neverFindsTheRoot() {
        final var rootId = platformRoot.certificate().orElseThrow().getId();

        assertThat(intermediateLifecycle.listExpiredKeyHolderIds(Instant.parse("2100-01-01T00:00:00Z")),
                not(hasItem(rootId)));
    }

    @Test
    void destroyKey_deletesBothKeyRowsAndKeepsTheCertificate() {
        final var intermediateId = insertWithKey(UUID.randomUUID(), MOMENT.minus(365, ChronoUnit.DAYS),
                MOMENT.minusSeconds(1));
        final var symmetricKeyId = inTransaction(() ->
                asymmetricKeyRepository.findById(intermediateId).orElseThrow().getSymmetricKeyId());

        final var destruction = intermediateLifecycle.destroyKey(intermediateId, MOMENT).orElseThrow();

        assertThat(destruction.certificateId(), is(intermediateId));
        assertThat(inTransaction(() -> asymmetricKeyRepository.findById(intermediateId).isPresent()), is(false));
        assertThat(inTransaction(() -> symmetricKeyRepository.findById(symmetricKeyId).isPresent()), is(false));
        assertThat(inTransaction(() -> certificateRepository.findById(intermediateId).isPresent()), is(true));
        assertThat(intermediateLifecycle.destroyKey(intermediateId, MOMENT).isPresent(), is(false));
    }

    @Test
    void renew_retiresTheOldOneAndStoresASuccessorThatValidatesUnderTheRoot() throws Exception {
        final var organizationId = UUID.randomUUID();
        final var current = pkiAdministration.setUp(organizationId, "Barangay Renewed");
        final var renewedAt = current.notAfter().minus(60, ChronoUnit.DAYS);

        final var renewal = intermediateLifecycle.renew(current.id(), renewedAt).orElseThrow();

        final var retired = inTransaction(() -> certificateRepository.findById(current.id()).orElseThrow());
        assertThat(retired.isActive(), is(false));
        assertThat(retired.getRetiredAt(), is(renewedAt));
        final var successor = inTransaction(() -> certificateRepository.findById(renewal.issued().id())
                .orElseThrow());
        assertThat(successor.getOrganizationId(), is(organizationId));
        assertThat(successor.getNotBefore(), is(renewedAt));
        final var successorCertificate = PemEncoding.decodeCertificate(successor.getCertificatePem());
        validatePathAt(successorCertificate, platformRoot.requireSigningRoot().certificate(), renewedAt);
        final var successorKey = inTransaction(() -> keyVault.loadPrivateKey(successor.getId()));
        assertThat(keyMatchesCertificate(successorKey, successorCertificate), is(true));
        assertThat(intermediateLifecycle.renew(current.id(), renewedAt).isPresent(), is(false));
    }

    private UUID insert(UUID organizationId, Instant notBefore, Instant notAfter) {
        return insert(organizationId, notBefore, notAfter, row -> row);
    }

    private UUID insert(UUID organizationId, Instant notBefore, Instant notAfter, UnaryOperator<Certificate> rowChange) {
        final var rootId = platformRoot.certificate().orElseThrow().getId();
        final var certificate = certificateAuthority.issueRoot(certificateAuthority.generateKeyPair(),
                SubjectNames.intermediate("Barangay Lifecycle", 2036), notBefore, notAfter);
        return inTransaction(() -> certificateRepository.insert(rowChange.apply(Certificate.issued(organizationId,
                CertificateType.INTERMEDIATE, certificate, rootId, Instant.now()))).getId());
    }

    private UUID insertWithKey(UUID organizationId, Instant notBefore, Instant notAfter) {
        final var rootId = platformRoot.certificate().orElseThrow().getId();
        final var keyPair = certificateAuthority.generateKeyPair();
        final var certificate = certificateAuthority.issueRoot(keyPair,
                SubjectNames.intermediate("Barangay Lifecycle", 2036), notBefore, notAfter);
        return inTransaction(() -> {
            final var row = certificateRepository.insert(Certificate.issued(organizationId,
                    CertificateType.INTERMEDIATE, certificate, rootId, Instant.now()));
            keyVault.storePrivateKey(row.getId(), keyPair.getPrivate(), Instant.now());
            return row.getId();
        });
    }

    private static void validatePathAt(X509Certificate intermediate, X509Certificate root, Instant moment)
            throws Exception {
        final var path = CertificateFactory.getInstance("X.509").generateCertPath(List.of(intermediate));
        final var parameters = new PKIXParameters(Set.of(new TrustAnchor(root, null)));
        parameters.setRevocationEnabled(false);
        parameters.setDate(Date.from(moment));
        CertPathValidator.getInstance("PKIX").validate(path, parameters);
    }

    private static boolean keyMatchesCertificate(PrivateKey privateKey, X509Certificate certificate)
            throws GeneralSecurityException {
        final var data = "key check".getBytes(StandardCharsets.US_ASCII);
        final var signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(privateKey);
        signer.update(data);
        final var verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(certificate.getPublicKey());
        verifier.update(data);
        return verifier.verify(signer.sign());
    }

    private static <T> T inTransaction(Callable<T> work) {
        return QuarkusTransaction.requiringNew().call(work);
    }
}
