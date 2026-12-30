package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.RevocationReason;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.UnaryOperator;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;

/**
 * OCSP responders against MySQL: the new queries, a responder issued at
 * setup and by the daily job, and its key deleted once expired.
 *
 * <p>Rows dated by hand are valid around mid-2037, so the job other tests
 * run at the real time never sees them; {@code created_at} is a MySQL
 * {@code TIMESTAMP}, so it gets the current time.
 */
@QuarkusTest
class OcspResponderDatabaseTest {

    private static final Instant MOMENT = Instant.parse("2037-06-01T00:00:00Z");

    @Inject
    PkiAdministration pkiAdministration;

    @Inject
    OcspResponderLifecycle ocspResponderLifecycle;

    @Inject
    IntermediateLifecycle intermediateLifecycle;

    @Inject
    PlatformRoot platformRoot;

    @Inject
    CertificateAuthority certificateAuthority;

    @Inject
    CertificateRepository certificateRepository;

    @Inject
    AsymmetricKeyRepository asymmetricKeyRepository;

    @Inject
    KeyVault keyVault;

    @Test
    void listValidAt_findsIntermediatesValidAtTheMomentWhateverTheirStateBothEndsIncluded() {
        final var organizationId = UUID.randomUUID();
        final var startsNow = insertIntermediate(organizationId, MOMENT, MOMENT.plus(Duration.ofDays(30)));
        final var endsNow = insertIntermediate(organizationId, MOMENT.minus(Duration.ofDays(30)), MOMENT);
        final var retired = insertIntermediate(organizationId, MOMENT.minus(Duration.ofDays(30)),
                MOMENT.plus(Duration.ofDays(60)), row -> row.setActive(false).setRetiredAt(MOMENT));
        final var revoked = insertIntermediate(organizationId, MOMENT.minus(Duration.ofDays(30)),
                MOMENT.plus(Duration.ofDays(90)), row -> row.setRevokedAt(Instant.now().truncatedTo(ChronoUnit.SECONDS))
                        .setRevocationReason(RevocationReason.KEY_COMPROMISE)
                        .setCompromisedAt(Instant.now().truncatedTo(ChronoUnit.SECONDS)));
        final var expired = insertIntermediate(organizationId, MOMENT.minus(Duration.ofDays(30)),
                MOMENT.minusSeconds(1));
        final var notYetValid = insertIntermediate(organizationId, MOMENT.plusSeconds(1),
                MOMENT.plus(Duration.ofDays(30)));
        final var ours = Set.of(startsNow, endsNow, retired, revoked, expired, notYetValid);

        final var valid = inTransaction(() -> certificateRepository.listValidAt(CertificateType.INTERMEDIATE, MOMENT))
                .stream().map(Certificate::getId).filter(ours::contains).toList();

        assertThat(valid, contains(endsNow, startsNow, retired, revoked));
    }

    @Test
    void setUp_issuesAResponderUnderTheNewIntermediateWithItsOwnKey() throws Exception {
        final var intermediate = pkiAdministration.setUp(UUID.randomUUID(), "Barangay Responding");

        final var responders = inTransaction(() -> certificateRepository.listByIssuerCertificateIdAndType(
                intermediate.id(), CertificateType.OCSP_RESPONDER));

        assertThat(responders.size(), is(1));
        final var responder = responders.getFirst();
        assertThat(responder.getNotBefore(), is(intermediate.notBefore()));
        assertThat(responder.getNotAfter(), is(intermediate.notBefore().plus(OcspResponderIssuer.VALIDITY)));
        final var responderCertificate = PemEncoding.decodeCertificate(responder.getCertificatePem());
        responderCertificate.verify(intermediateCertificate(intermediate.id()).getPublicKey());
        assertThat(responderCertificate.getExtendedKeyUsage(), contains(KeyPurposeId.id_kp_OCSPSigning.getId()));
        final var responderKey = inTransaction(() -> keyVault.loadPrivateKey(responder.getId()));
        assertThat(keyMatchesCertificate(responderKey, responderCertificate), is(true));
        final var responderSymmetricKey = inTransaction(() ->
                asymmetricKeyRepository.findById(responder.getId()).orElseThrow().getSymmetricKeyId());
        final var intermediateSymmetricKey = inTransaction(() ->
                asymmetricKeyRepository.findById(intermediate.id()).orElseThrow().getSymmetricKeyId());
        assertThat(responderSymmetricKey.equals(intermediateSymmetricKey), is(false));
    }

    @Test
    void listBySerialNumber_findsTheCertificate() {
        final var intermediate = pkiAdministration.setUp(UUID.randomUUID(), "Barangay Serial");

        final var found = inTransaction(() -> certificateRepository.listBySerialNumber(intermediate.serialNumber()));

        assertThat(found.stream().map(Certificate::getId).toList(), contains(intermediate.id()));
    }

    @Test
    void ensureResponder_issuesForAnIntermediateWithoutOneAndThenNotAgain() {
        final var intermediateId = insertIntermediateWithKey(MOMENT.minus(Duration.ofDays(30)),
                MOMENT.plus(Duration.ofDays(365)));

        final var renewal = ocspResponderLifecycle.ensureResponder(intermediateId, MOMENT).orElseThrow();

        assertThat(renewal.intermediateId(), is(intermediateId));
        assertThat(renewal.issued().notAfter(), is(MOMENT.plus(OcspResponderIssuer.VALIDITY)));
        assertThat(ocspResponderLifecycle.ensureResponder(intermediateId, MOMENT).isPresent(), is(false));
        assertThat(ocspResponderLifecycle.listValidIntermediateIds(MOMENT), hasItem(intermediateId));
    }

    @Test
    void ensureResponder_thirtyDaysBeforeItExpires_retiresItAndIssuesTheNextOne() {
        final var intermediateId = insertIntermediateWithKey(MOMENT.minus(Duration.ofDays(30)),
                MOMENT.plus(Duration.ofDays(365)));
        final var first = ocspResponderLifecycle.ensureResponder(intermediateId, MOMENT).orElseThrow();
        final var replacedAt = first.issued().notAfter().minus(Duration.ofDays(30));

        final var second = ocspResponderLifecycle.ensureResponder(intermediateId, replacedAt).orElseThrow();

        assertThat(second.replacedId(), is(first.issued().id()));
        final var retired = inTransaction(() -> certificateRepository.findById(first.issued().id()).orElseThrow());
        assertThat(retired.isActive(), is(false));
        assertThat(retired.getRetiredAt(), is(replacedAt));
    }

    @Test
    void destroyKey_deletesAnExpiredRespondersKeyAndKeepsItsCertificate() {
        final var intermediateId = insertIntermediateWithKey(MOMENT.minus(Duration.ofDays(30)),
                MOMENT.plus(Duration.ofDays(365)));
        final var responderId = ocspResponderLifecycle.ensureResponder(intermediateId, MOMENT).orElseThrow()
                .issued().id();
        final var afterExpiry = MOMENT.plus(OcspResponderIssuer.VALIDITY).plusSeconds(1);

        assertThat(intermediateLifecycle.listExpiredKeyHolderIds(afterExpiry), hasItem(responderId));
        final var destruction = intermediateLifecycle.destroyKey(responderId, afterExpiry).orElseThrow();

        assertThat(destruction.certificateId(), is(responderId));
        assertThat(inTransaction(() -> asymmetricKeyRepository.findById(responderId).isPresent()), is(false));
        assertThat(inTransaction(() -> certificateRepository.findById(responderId).isPresent()), is(true));
        assertThat(inTransaction(() -> asymmetricKeyRepository.findById(intermediateId).isPresent()), is(true));
    }

    private UUID insertIntermediate(UUID organizationId, Instant notBefore, Instant notAfter) {
        return insertIntermediate(organizationId, notBefore, notAfter, row -> row);
    }

    private UUID insertIntermediate(UUID organizationId, Instant notBefore, Instant notAfter,
                                    UnaryOperator<Certificate> rowChange) {
        final var rootId = platformRoot.certificate().orElseThrow().getId();
        final var certificate = certificateAuthority.issueRoot(certificateAuthority.generateKeyPair(),
                SubjectNames.intermediate("Barangay Responder", 2037), notBefore, notAfter);
        return inTransaction(() -> certificateRepository.insert(rowChange.apply(Certificate.issued(organizationId,
                CertificateType.INTERMEDIATE, certificate, rootId, Instant.now()))).getId());
    }

    /**
     * A real intermediate under the root, with its key stored, as setup
     * leaves it but with chosen validity.
     */
    private UUID insertIntermediateWithKey(Instant notBefore, Instant notAfter) {
        final var root = platformRoot.requireSigningRoot();
        final var keyPair = certificateAuthority.generateKeyPair();
        final var certificate = certificateAuthority.issueIntermediate(keyPair.getPublic(),
                SubjectNames.intermediate("Barangay Responder", 2037), root.privateKey(), root.certificate(),
                notBefore, notAfter, URI.create("https://securedoc.example/pki/crl/root.crl"));
        return inTransaction(() -> {
            final var row = certificateRepository.insert(Certificate.issued(UUID.randomUUID(),
                    CertificateType.INTERMEDIATE, certificate, root.row().getId(), Instant.now()));
            keyVault.storePrivateKey(row.getId(), keyPair.getPrivate(), Instant.now());
            return row.getId();
        });
    }

    private X509Certificate intermediateCertificate(UUID intermediateId) {
        return inTransaction(() -> PemEncoding.decodeCertificate(
                certificateRepository.findById(intermediateId).orElseThrow().getCertificatePem()));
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
