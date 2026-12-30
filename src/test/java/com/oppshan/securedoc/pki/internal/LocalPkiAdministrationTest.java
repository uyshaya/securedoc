package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.RevocationReason;
import com.oppshan.securedoc.pki.api.RevokeRequest;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.junit.jupiter.api.Test;

import javax.security.auth.x500.X500Principal;
import java.io.IOException;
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
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Signing setup end to end against MySQL, under the SecureDoc root the
 * server created at startup.
 */
@QuarkusTest
class LocalPkiAdministrationTest {

    @Inject
    PkiAdministration pkiAdministration;

    @Inject
    PlatformRoot platformRoot;

    @Inject
    CertificateRepository certificateRepository;

    @Inject
    SymmetricKeyRepository symmetricKeyRepository;

    @Inject
    AsymmetricKeyRepository asymmetricKeyRepository;

    @Inject
    KeyVault keyVault;

    @Inject
    CrlDistributionPoints crlDistributionPoints;

    @Test
    void startup_createsOneRootWithItsKeyEncryptedInTheDatabase() {
        final List<Certificate> roots = inTransaction(() ->
                certificateRepository.listActiveByType(CertificateType.ROOT));
        assertThat(roots, hasSize(1));
        final var root = roots.getFirst();
        assertThat(root.getOrganizationId(), is(nullValue()));
        assertThat(root.getSubjectDn(), is(storedForm(SubjectNames.platformRoot())));

        final var privateKey = keyVault.loadPrivateKey(root.getId());
        assertThat(keyMatchesCertificate(privateKey, PemEncoding.decodeCertificate(root.getCertificatePem())),
                is(true));
    }

    @Test
    void startup_keepsExistingRootOnRestart() {
        final var before = inTransaction(() -> certificateRepository.listActiveByType(CertificateType.ROOT));

        platformRoot.createIfMissing(Instant.now().truncatedTo(ChronoUnit.SECONDS));

        final var after = inTransaction(() -> certificateRepository.listActiveByType(CertificateType.ROOT));
        assertThat(after, is(before));
    }

    @Test
    void setUp_issuesIntermediateThatValidatesUpToRoot() throws Exception {
        final var organizationId = UUID.randomUUID();

        final var installed = pkiAdministration.setUp(organizationId, "Barangay Integration");

        final var status = pkiAdministration.status(organizationId);
        assertThat(status.isSetUp(), is(true));
        assertThat(status.intermediate().id(), is(installed.id()));
        assertThat(status.intermediate().status(), is(CertificateStatus.VALID));

        final var stored = inTransaction(() -> certificateRepository.findById(installed.id()).orElseThrow());
        assertThat(stored.getIssuerCertificateId(), is(status.root().id()));
        assertThat(stored.getOrganizationId(), is(organizationId));

        final var rootRow = inTransaction(() -> certificateRepository.findById(status.root().id()).orElseThrow());
        final var rootCertificate = PemEncoding.decodeCertificate(rootRow.getCertificatePem());
        final var intermediate = PemEncoding.decodeCertificate(stored.getCertificatePem());
        validatePath(intermediate, rootCertificate);
        assertThat(new String(intermediate.getExtensionValue(Extension.cRLDistributionPoints.getId()),
                StandardCharsets.US_ASCII).contains(crlDistributionPoints.forIssuer(rootRow.getId()).toString()),
                is(true));

        final var signingKey = keyVault.loadPrivateKey(installed.id());
        assertThat(keyMatchesCertificate(signingKey, intermediate), is(true));
    }

    @Test
    void setUp_encryptsEachPrivateKeyWithItsOwnSymmetricKey() {
        final var root = inTransaction(() -> certificateRepository.listActiveByType(CertificateType.ROOT)).getFirst();

        final var first = pkiAdministration.setUp(UUID.randomUUID(), "Barangay First");
        final var second = pkiAdministration.setUp(UUID.randomUUID(), "Barangay Second");

        final var symmetricKeyIds = List.of(symmetricKeyIdFor(root.getId()), symmetricKeyIdFor(first.id()),
                symmetricKeyIdFor(second.id()));
        assertThat(Set.copyOf(symmetricKeyIds), hasSize(3));
        symmetricKeyIds.forEach(symmetricKeyId -> assertThat(
                inTransaction(() -> symmetricKeyRepository.findById(symmetricKeyId)).isPresent(), is(true)));
    }

    @Test
    void setUp_refusesSecondSetUpAndKeepsOneIntermediate() {
        final var organizationId = UUID.randomUUID();
        pkiAdministration.setUp(organizationId, "Barangay Twice");

        final var exception = assertThrows(PkiException.class,
                () -> pkiAdministration.setUp(organizationId, "Barangay Twice"));

        assertThat(exception.getCode(), is(PkiException.Code.ALREADY_SET_UP));
        assertThat(inTransaction(() -> certificateRepository.listActiveByOrganizationIdAndType(organizationId,
                CertificateType.INTERMEDIATE)), hasSize(1));
    }

    @Test
    void setUp_keepsLongOrganizationNameInSubject() {
        final var longName = "Barangay " + "N".repeat(246);

        final var installed = pkiAdministration.setUp(UUID.randomUUID(), longName);

        assertThat(installed.subject().contains(longName), is(true));
    }

    @Test
    void revoke_storesTheRevocationAndChangesTheRowOnlyOnce() {
        final var organizationId = UUID.randomUUID();
        final var intermediate = pkiAdministration.setUp(organizationId, "Barangay Revoked Once");
        final var revokedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        pkiAdministration.revoke(new RevokeRequest(organizationId, intermediate.id(),
                RevocationReason.KEY_COMPROMISE, intermediate.notBefore(), revokedAt));
        final int secondUpdate = inTransaction(() -> certificateRepository.revoke(intermediate.id(),
                revokedAt.plusSeconds(60), RevocationReason.KEY_COMPROMISE, revokedAt));

        assertThat(secondUpdate, is(0));
        final var stored = inTransaction(() -> certificateRepository.findById(intermediate.id()).orElseThrow());
        assertThat(stored.getRevokedAt(), is(revokedAt));
        assertThat(stored.getRevocationReason(), is(RevocationReason.KEY_COMPROMISE));
        assertThat(stored.getCompromisedAt(), is(intermediate.notBefore()));
        assertThat(pkiAdministration.status(organizationId).isSetUp(), is(false));
        assertThat(pkiAdministration.revokedCertificates(organizationId).get(0).id(), is(intermediate.id()));
    }

    private UUID symmetricKeyIdFor(UUID certificateId) {
        return inTransaction(() -> asymmetricKeyRepository.findById(certificateId).orElseThrow().getSymmetricKeyId());
    }

    private static void validatePath(X509Certificate intermediate, X509Certificate root) throws Exception {
        final var path = CertificateFactory.getInstance("X.509").generateCertPath(List.of(intermediate));
        final var parameters = new PKIXParameters(Set.of(new TrustAnchor(root, null)));
        parameters.setRevocationEnabled(false);
        CertPathValidator.getInstance("PKIX").validate(path, parameters);
    }

    private static <T> T inTransaction(Callable<T> work) {
        return QuarkusTransaction.requiringNew().call(work);
    }

    private static boolean keyMatchesCertificate(PrivateKey privateKey, X509Certificate certificate) {
        try {
            final var data = "key check".getBytes(StandardCharsets.US_ASCII);
            final var signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(privateKey);
            signer.update(data);
            final var signature = signer.sign();
            final var verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(certificate.getPublicKey());
            verifier.update(data);
            return verifier.verify(signature);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(exception);
        }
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
