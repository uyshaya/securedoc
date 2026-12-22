package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.DocumentSigner;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.SignRequest;
import com.oppshan.securedoc.testing.CmsSignatures;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Document signing end to end against MySQL, under the SecureDoc root the
 * server created at startup.
 */
@QuarkusTest
class LocalDocumentSignerIntegrationTest {

    private static final byte[] DOCUMENT_BYTES = "a stamped PDF".getBytes(StandardCharsets.UTF_8);

    @Inject
    DocumentSigner documentSigner;

    @Inject
    PkiAdministration pkiAdministration;

    @Inject
    CertificateRepository certificateRepository;

    @Inject
    AsymmetricKeyRepository asymmetricKeyRepository;

    @Test
    void sign_issuesLeafThatValidatesUpToTheRootAndSignsTheDocument() throws Exception {
        final var organizationId = UUID.randomUUID();
        final var intermediateSummary = pkiAdministration.setUp(organizationId, "Barangay Signing");
        final var signedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        final var result = documentSigner.sign(new SignRequest(organizationId, sha256(DOCUMENT_BYTES),
                "REQ-INTEGRATION-1", "Maria Santos", signedAt));

        final var leafRow = inTransaction(() -> certificateRepository.findById(result.leafCertificateId()).orElseThrow());
        assertThat(leafRow.getCertificateType(), is(CertificateType.LEAF));
        assertThat(leafRow.getOrganizationId(), is(organizationId));
        assertThat(leafRow.getIssuerCertificateId(), is(intermediateSummary.id()));

        final var leaf = PemEncoding.decodeCertificate(leafRow.getCertificatePem());
        final var intermediate = certificateOf(intermediateSummary.id());
        final var root = issuerCertificateOf(intermediateSummary.id());
        validatePath(List.of(leaf, intermediate), root, signedAt);

        assertThat(CmsSignatures.verifies(result.cmsSignature(), DOCUMENT_BYTES, leaf), is(true));
    }

    @Test
    void sign_carriesAChainThatValidatesUpToTheRoot() throws Exception {
        final var organizationId = UUID.randomUUID();
        final var intermediateSummary = pkiAdministration.setUp(organizationId, "Barangay Carried Chain");
        final var signedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        final var result = documentSigner.sign(new SignRequest(organizationId, sha256(DOCUMENT_BYTES),
                "REQ-INTEGRATION-4", "Maria Santos", signedAt));

        final var root = issuerCertificateOf(intermediateSummary.id());
        final var carried = CmsSignatures.certificates(result.cmsSignature());
        assertThat(carried, hasItem(root));
        final var leaf = carried.stream()
                .filter(certificate -> certificate.getBasicConstraints() == -1)
                .findFirst().orElseThrow();
        validatePath(List.of(leaf, certificateOf(intermediateSummary.id())), root, signedAt);
        assertThat(carried, hasItem(certificateOf(intermediateSummary.id())));
    }

    @Test
    void sign_storesNoKeyForTheLeaf() {
        final var organizationId = UUID.randomUUID();
        pkiAdministration.setUp(organizationId, "Barangay No Leaf Key");

        final var result = documentSigner.sign(new SignRequest(organizationId, sha256(DOCUMENT_BYTES),
                "REQ-INTEGRATION-2", "Maria Santos", Instant.now().truncatedTo(ChronoUnit.SECONDS)));

        assertThat(inTransaction(() -> asymmetricKeyRepository.findById(result.leafCertificateId())).isPresent(),
                is(false));
    }

    @Test
    void sign_forOrganizationWithoutSigning_refusesAndStoresNoLeaf() {
        final var organizationId = UUID.randomUUID();
        final var request = new SignRequest(organizationId, sha256(DOCUMENT_BYTES), "REQ-INTEGRATION-3",
                "Maria Santos", Instant.now().truncatedTo(ChronoUnit.SECONDS));

        final var exception = assertThrows(PkiException.class, () -> documentSigner.sign(request));

        assertThat(exception.getCode(), is(PkiException.Code.NOT_SET_UP));
        assertThat(inTransaction(() -> certificateRepository.listActiveByOrganizationIdAndType(organizationId,
                CertificateType.LEAF)).isEmpty(), is(true));
    }

    private X509Certificate certificateOf(UUID certificateId) {
        final var row = inTransaction(() -> certificateRepository.findById(certificateId).orElseThrow());
        return PemEncoding.decodeCertificate(row.getCertificatePem());
    }

    private X509Certificate issuerCertificateOf(UUID certificateId) {
        final var row = inTransaction(() -> certificateRepository.findById(certificateId).orElseThrow());
        return certificateOf(row.getIssuerCertificateId());
    }

    private static void validatePath(List<X509Certificate> chain, X509Certificate root, Instant moment)
            throws Exception {
        final var path = CertificateFactory.getInstance("X.509").generateCertPath(chain);
        final var parameters = new PKIXParameters(Set.of(new TrustAnchor(root, null)));
        parameters.setRevocationEnabled(false);
        parameters.setDate(Date.from(moment));
        CertPathValidator.getInstance("PKIX").validate(path, parameters);
    }

    private static <T> T inTransaction(Callable<T> work) {
        return QuarkusTransaction.requiringNew().call(work);
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
