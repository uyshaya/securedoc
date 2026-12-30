package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.dto.RequestCreate;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.RevocationReason;
import com.oppshan.securedoc.pki.api.RevokeRequest;
import com.oppshan.securedoc.service.DocumentGenerationService;
import com.oppshan.securedoc.service.DocumentService;
import com.oppshan.securedoc.service.MailService;
import com.oppshan.securedoc.service.RequestService;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.bouncycastle.asn1.ASN1GeneralizedTime;
import org.bouncycastle.asn1.ASN1IA5String;
import org.bouncycastle.asn1.x509.CRLDistPoint;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.cert.CRLReason;
import java.security.cert.CertPathValidator;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertStore;
import java.security.cert.CertificateFactory;
import java.security.cert.CollectionCertStoreParameters;
import java.security.cert.PKIXParameters;
import java.security.cert.PKIXRevocationChecker;
import java.security.cert.TrustAnchor;
import java.security.cert.X509CRL;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * Revocation lists end to end: documents approved through the real signing
 * flow (rendering mocked), revoked through {@link PkiAdministration}, and
 * the lists fetched over HTTP from the very address each certificate names,
 * with no sign-in, then used for standard PKIX revocation checking.
 */
@QuarkusTest
class RevocationListFlowTest {

    private static final String CRL_CONTENT_TYPE = "application/pkix-crl";

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Inject
    PkiAdministration pkiAdministration;

    @Inject
    PlatformRoot platformRoot;

    @Inject
    CertificateRepository certificateRepository;

    @Inject
    DocumentService documentService;

    @Inject
    RequestService requestService;

    @Inject
    EntityManager entityManager;

    @InjectMock
    DocumentGenerationService generationService;

    @InjectMock
    MailService mailService;

    private Seeded seeded;
    private UUID intermediateId;

    @BeforeEach
    void seed() throws IOException {
        final var renderedPdf = blankPdf();
        given(generationService.generate(any(), any(Instant.class))).willReturn(renderedPdf);
        seeded = inTransaction(this::seedOrganization);
        intermediateId = pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName()).id();
    }

    @Test
    void revokingADocument_listsItInItsIssuersRevocationListAtOnce() throws Exception {
        final var revokedDocument = issue();
        final var revoked = leafCertificateOf(revokedDocument);
        final var kept = leafCertificateOf(issue());
        final var before = fetchRevocationList(revocationListAddress(revoked));

        revoke(revokedDocument.leafId(), RevocationReason.PRIVILEGE_WITHDRAWN, null);
        final var after = fetchRevocationList(revocationListAddress(revoked));

        assertThat(before.isRevoked(revoked), is(false));
        assertThat(after.isRevoked(revoked), is(true));
        assertThat(after.isRevoked(kept), is(false));
        assertThat(after.getRevokedCertificate(revoked.getSerialNumber()).getRevocationReason(),
                is(CRLReason.PRIVILEGE_WITHDRAWN));
        after.verify(intermediateCertificate().getPublicKey());
        assertThat(after.getIssuerX500Principal(), is(intermediateCertificate().getSubjectX500Principal()));
    }

    @Test
    void reportingTheIntermediateCompromised_listsItInTheRootsRevocationList() throws Exception {
        final var intermediate = intermediateCertificate();
        final var compromisedAt = intermediate.getNotBefore().toInstant();

        revoke(intermediateId, RevocationReason.KEY_COMPROMISE, compromisedAt);
        final var rootList = fetchRevocationList(revocationListAddress(intermediate));

        rootList.verify(platformRoot.requireSigningRoot().certificate().getPublicKey());
        final var entry = rootList.getRevokedCertificate(intermediate.getSerialNumber());
        assertThat(entry, is(not(nullValue())));
        assertThat(entry.getRevocationReason(), is(CRLReason.KEY_COMPROMISE));
        final var invalidityDate = ASN1GeneralizedTime.getInstance(JcaX509ExtensionUtils.parseExtensionValue(
                entry.getExtensionValue(Extension.invalidityDate.getId())));
        assertThat(invalidityDate.getDate().toInstant(), is(compromisedAt));
    }

    @Test
    void pkixWithTheFetchedLists_rejectsARevokedDocumentAndAcceptsAGoodOne() throws Exception {
        final var revokedDocument = issue();
        final var revoked = leafCertificateOf(revokedDocument);
        final var kept = leafCertificateOf(issue());
        revoke(revokedDocument.leafId(), RevocationReason.PRIVILEGE_WITHDRAWN, null);
        final var intermediate = intermediateCertificate();
        final var revocationLists = CertStore.getInstance("Collection", new CollectionCertStoreParameters(List.of(
                fetchRevocationList(revocationListAddress(kept)),
                fetchRevocationList(revocationListAddress(intermediate)))));

        assertThrows(CertPathValidatorException.class,
                () -> validateWithRevocation(revoked, intermediate, revocationLists));
        validateWithRevocation(kept, intermediate, revocationLists);
    }

    @Test
    void theListIsPublicAndServedAsACrl() throws Exception {
        final var address = revocationListAddress(leafCertificateOf(issue()));

        final var response = httpClient.send(HttpRequest.newBuilder(address).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertThat(response.statusCode(), is(200));
        assertThat(response.headers().firstValue("Content-Type").orElseThrow(), is(CRL_CONTENT_TYPE));
        assertThat(response.headers().firstValue("Last-Modified").isPresent(), is(true));
        assertThat(response.headers().firstValue("Cache-Control").orElseThrow(), is("public, max-age=300"));
    }

    @Test
    void head_answersWithoutABody() throws Exception {
        final var address = revocationListAddress(leafCertificateOf(issue()));

        final var response = httpClient.send(HttpRequest.newBuilder(address)
                .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofByteArray());

        assertThat(response.statusCode(), is(200));
        assertThat(response.headers().firstValue("Content-Type").orElseThrow(), is(CRL_CONTENT_TYPE));
        assertThat(response.body().length, is(0));
    }

    @Test
    void anUnknownIdOrALeaf_is404() throws Exception {
        final var issued = issue();
        final var address = revocationListAddress(leafCertificateOf(issued));
        final var base = address.toString().substring(0, address.toString().lastIndexOf('/') + 1);

        assertThat(statusOf(URI.create(base + UUID.randomUUID() + ".crl")), is(404));
        assertThat(statusOf(URI.create(base + issued.leafId() + ".crl")), is(404));
        assertThat(statusOf(URI.create(base + "not-an-id.crl")), is(404));
    }

    private void validateWithRevocation(X509Certificate leaf, X509Certificate intermediate, CertStore revocationLists)
            throws Exception {
        final var path = CertificateFactory.getInstance("X.509").generateCertPath(List.of(leaf, intermediate));
        final var parameters = new PKIXParameters(Set.of(
                new TrustAnchor(platformRoot.requireSigningRoot().certificate(), null)));
        parameters.addCertStore(revocationLists);
        // A revocation counts once its date is before the validation time.
        parameters.setDate(Date.from(Instant.now().plusSeconds(1)));
        final var validator = CertPathValidator.getInstance("PKIX");
        final var revocationChecker = (PKIXRevocationChecker) validator.getRevocationChecker();
        revocationChecker.setOptions(Set.of(PKIXRevocationChecker.Option.PREFER_CRLS,
                PKIXRevocationChecker.Option.NO_FALLBACK));
        parameters.addCertPathChecker(revocationChecker);
        validator.validate(path, parameters);
    }

    private void revoke(UUID certificateId, RevocationReason reason, Instant compromisedAt) {
        // Whole seconds, as RevocationService passes them.
        pkiAdministration.revoke(new RevokeRequest(seeded.organizationId(), certificateId, reason, compromisedAt,
                Instant.now().truncatedTo(ChronoUnit.SECONDS)));
    }

    private X509CRL fetchRevocationList(URI address) throws Exception {
        final var response = httpClient.send(HttpRequest.newBuilder(address).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode(), is(200));
        return (X509CRL) CertificateFactory.getInstance("X.509")
                .generateCRL(new ByteArrayInputStream(response.body()));
    }

    private int statusOf(URI address) throws Exception {
        return httpClient.send(HttpRequest.newBuilder(address).GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    /**
     * The address in the certificate's CRL distribution point.
     */
    private static URI revocationListAddress(X509Certificate certificate) throws IOException {
        final var distributionPoints = CRLDistPoint.getInstance(JcaX509ExtensionUtils.parseExtensionValue(
                certificate.getExtensionValue(Extension.cRLDistributionPoints.getId())));
        return Arrays.stream(distributionPoints.getDistributionPoints())
                .flatMap(point -> Arrays.stream(
                        GeneralNames.getInstance(point.getDistributionPoint().getName()).getNames()))
                .filter(name -> name.getTagNo() == GeneralName.uniformResourceIdentifier)
                .map(name -> URI.create(ASN1IA5String.getInstance(name.getName()).getString()))
                .findFirst().orElseThrow();
    }

    private X509Certificate intermediateCertificate() {
        return inTransaction(() -> PemEncoding.decodeCertificate(
                certificateRepository.findById(intermediateId).orElseThrow().getCertificatePem()));
    }

    private X509Certificate leafCertificateOf(Issued issued) {
        return inTransaction(() -> PemEncoding.decodeCertificate(
                certificateRepository.findById(issued.leafId()).orElseThrow().getCertificatePem()));
    }

    /**
     * Submits a request and approves it through the real signing flow.
     */
    private Issued issue() {
        final var submitted = inTransaction(() -> requestService.submitRequest(new RequestCreate()
                .setOrganizationId(seeded.organizationId())
                .setTemplateId(seeded.templateId())
                .setEmail("crl-resident+" + System.nanoTime() + "@example.test")
                .setFirstName("Test")
                .setLastName("Resident")
                .setSex("F")
                .setDateOfBirth(LocalDate.of(1990, 1, 1))
                .setStreet("Mabini St.")
                .setIdImageData(new byte[]{1, 2, 3, 4})
                .setPurpose("employment")));
        documentService.issueForRequest(submitted.getId(), seeded.organizationId(), seeded.ownerId());
        return inTransaction(() -> new Issued(entityManager
                .createQuery("FROM Document WHERE request.id = :requestId", Document.class)
                .setParameter("requestId", submitted.getId())
                .getSingleResult()
                .getCertificateId()));
    }

    private Seeded seedOrganization() {
        final var organization = new Organization()
                .setType(Organization.Type.BARANGAY)
                .setName("Revocation List Barangay " + System.nanoTime())
                .setCode("CRL-" + System.nanoTime())
                .setActive(true);
        entityManager.persist(organization);

        final var template = new DocumentTemplate()
                .setOrganization(organization)
                .setDocType(DocumentTemplate.DocType.BARANGAY_CLEARANCE)
                .setName("Barangay Clearance " + System.nanoTime())
                .setTemplateData("template placeholder".getBytes(StandardCharsets.UTF_8))
                .setMimeType("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                .setActive(true);
        entityManager.persist(template);

        final var owner = new Staff()
                .setOrganization(organization)
                .setFirstName("Revoking")
                .setLastName("Official")
                .setEmail("crl-owner+" + System.nanoTime() + "@example.test")
                .setPasswordHash("$2a$10$placeholderhashvaluefortestsxxxxxxxxxxxxxxxxxxxxxxx")
                .setRole(Staff.Role.OWNER)
                .setActive(true);
        entityManager.persist(owner);
        entityManager.flush();
        return new Seeded(organization.getId(), organization.getName(), template.getId(), owner.getId());
    }

    private static byte[] blankPdf() throws IOException {
        try (final var document = new PDDocument()) {
            document.addPage(new PDPage(PDRectangle.A4));
            final var output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private static <T> T inTransaction(Callable<T> work) {
        return QuarkusTransaction.requiringNew().call(work);
    }

    private record Seeded(UUID organizationId, String organizationName, UUID templateId, UUID ownerId) {
    }

    private record Issued(UUID leafId) {
    }
}
