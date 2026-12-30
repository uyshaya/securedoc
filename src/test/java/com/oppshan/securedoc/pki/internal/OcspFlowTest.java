package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.dto.RequestCreate;
import com.oppshan.securedoc.model.AuditLog;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.RevocationReason;
import com.oppshan.securedoc.pki.api.RevokeRequest;
import com.oppshan.securedoc.service.DocumentGenerationService;
import com.oppshan.securedoc.service.DocumentService;
import com.oppshan.securedoc.service.MailService;
import com.oppshan.securedoc.service.RequestService;
import com.oppshan.securedoc.service.SigningCertificateRenewalJob;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.bouncycastle.asn1.ASN1IA5String;
import org.bouncycastle.asn1.x509.AccessDescription;
import org.bouncycastle.asn1.x509.AuthorityInformationAccess;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.ocsp.BasicOCSPResp;
import org.bouncycastle.cert.ocsp.CertificateID;
import org.bouncycastle.cert.ocsp.OCSPReqBuilder;
import org.bouncycastle.cert.ocsp.OCSPResp;
import org.bouncycastle.cert.ocsp.OCSPRespBuilder;
import org.bouncycastle.cert.ocsp.RevokedStatus;
import org.bouncycastle.cert.ocsp.UnknownStatus;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertPathValidator;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.PKIXReason;
import java.security.cert.PKIXRevocationChecker;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * OCSP end to end: documents approved through the real signing flow
 * (rendering mocked), revoked through {@link PkiAdministration}, and checked
 * by Java's own PKIX revocation checker, which asks the test server at the
 * OCSP address each leaf names; plus raw requests over HTTP.
 */
@QuarkusTest
class OcspFlowTest {

    private static final String RESPONSE_CONTENT_TYPE = "application/ocsp-response";

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Inject
    PkiAdministration pkiAdministration;

    @Inject
    PlatformRoot platformRoot;

    @Inject
    CertificateAuthority certificateAuthority;

    @Inject
    CrlDistributionPoints crlDistributionPoints;

    @Inject
    CertificateRepository certificateRepository;

    @Inject
    KeyVault keyVault;

    @Inject
    SigningCertificateRenewalJob renewalJob;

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

    @BeforeEach
    void seed() throws IOException {
        final var renderedPdf = blankPdf();
        given(generationService.generate(any(), any(Instant.class))).willReturn(renderedPdf);
        seeded = inTransaction(this::seedOrganization);
    }

    @Test
    void javasRevocationChecker_asksTheLeafsOcspAddressAndRejectsOnlyTheRevokedDocument() throws Exception {
        final var intermediateId = setUp();
        final var revokedDocument = issue();
        final var revoked = leafCertificateOf(revokedDocument);
        final var kept = leafCertificateOf(issue());
        revoke(revokedDocument.leafId());
        final var intermediate = certificateOf(intermediateId);

        final var refusal = assertThrows(CertPathValidatorException.class,
                () -> validateWithOcsp(revoked, intermediate));

        assertThat(refusal.getReason(), is(CertPathValidatorException.BasicReason.REVOKED));
        validateWithOcsp(kept, intermediate);
    }

    @Test
    void aLeafNamesTheServersOcspAddress() throws Exception {
        setUp();

        final var address = ocspAddressOf(leafCertificateOf(issue()));

        assertThat(address, is(URI.create("http://localhost:8081/pki/ocsp")));
    }

    @Test
    void post_answersGoodThenRevokedAtOnce() throws Exception {
        final var intermediateId = setUp();
        final var issued = issue();
        final var leaf = leafCertificateOf(issued);
        final var request = requestFor(certificateOf(intermediateId), leaf.getSerialNumber());

        final var before = post(ocspAddressOf(leaf), request);
        revoke(issued.leafId());
        final var after = post(ocspAddressOf(leaf), request);

        assertThat(before.statusCode(), is(200));
        assertThat(before.headers().firstValue("Content-Type").orElseThrow(), is(RESPONSE_CONTENT_TYPE));
        assertThat(singleStatus(before.body()), is(nullValue()));
        assertThat(singleStatus(after.body()), is(instanceOf(RevokedStatus.class)));
    }

    @Test
    void get_withThePercentEncodedRequestInThePath_answers() throws Exception {
        final var intermediateId = setUp();
        final var leaf = leafCertificateOf(issue());
        final var request = requestFor(certificateOf(intermediateId), leaf.getSerialNumber());
        final var path = URLEncoder.encode(Base64.getEncoder().encodeToString(request), StandardCharsets.UTF_8);

        final var response = httpClient.send(HttpRequest.newBuilder(
                URI.create(ocspAddressOf(leaf) + "/" + path)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());

        assertThat(response.statusCode(), is(200));
        assertThat(singleStatus(response.body()), is(nullValue()));
        assertThat(response.headers().firstValue("Cache-Control").orElseThrow(), is("public, max-age=300, no-transform"));
    }

    @Test
    void aSerialTheIntermediateNeverIssued_isUnknown() throws Exception {
        final var intermediateId = setUp();
        final var leaf = leafCertificateOf(issue());

        final var response = post(ocspAddressOf(leaf), requestFor(certificateOf(intermediateId), BigInteger.TEN));

        assertThat(singleStatus(response.body()), is(instanceOf(UnknownStatus.class)));
    }

    @Test
    void refusals_comeBackAsOcspStatusesNeverCached() throws Exception {
        setUp();
        final var leaf = leafCertificateOf(issue());
        final var root = platformRoot.requireSigningRoot().certificate();

        final var unauthorized = post(ocspAddressOf(leaf), requestFor(root, leaf.getSerialNumber()));
        final var malformed = post(ocspAddressOf(leaf), new byte[]{1, 2, 3});

        assertThat(unauthorized.statusCode(), is(200));
        assertThat(new OCSPResp(unauthorized.body()).getStatus(), is(OCSPRespBuilder.UNAUTHORIZED));
        assertThat(malformed.statusCode(), is(200));
        assertThat(new OCSPResp(malformed.body()).getStatus(), is(OCSPRespBuilder.MALFORMED_REQUEST));
        assertThat(malformed.headers().firstValue("Cache-Control").orElseThrow(), is("no-store"));
    }

    @Test
    void anIntermediateWithoutAResponder_saysTryLaterUntilTheDailyJobIssuesOne() throws Exception {
        final var intermediate = insertIntermediateWithoutResponder();
        final var leaf = leafCertificateOf(issue());
        final var request = requestFor(intermediate, leaf.getSerialNumber());

        final var before = post(ocspAddressOf(leaf), request);
        renewalJob.run(Instant.now());
        final var after = post(ocspAddressOf(leaf), request);

        assertThat(new OCSPResp(before.body()).getStatus(), is(OCSPRespBuilder.TRY_LATER));
        assertThat(singleStatus(after.body()), is(nullValue()));
        assertThat(auditEntries(AuditLog.ACTION_OCSP_RESPONDER_ISSUED).size(), is(1));
    }

    private void validateWithOcsp(X509Certificate leaf, X509Certificate intermediate) throws Exception {
        final var path = CertificateFactory.getInstance("X.509").generateCertPath(List.of(leaf, intermediate));
        final var parameters = new PKIXParameters(Set.of(
                new TrustAnchor(platformRoot.requireSigningRoot().certificate(), null)));
        // A revocation counts once its time is before the validation time.
        parameters.setDate(Date.from(Instant.now().plusSeconds(1)));
        final var validator = CertPathValidator.getInstance("PKIX");
        final var revocationChecker = (PKIXRevocationChecker) validator.getRevocationChecker();
        revocationChecker.setOptions(Set.of(PKIXRevocationChecker.Option.ONLY_END_ENTITY,
                PKIXRevocationChecker.Option.NO_FALLBACK));
        parameters.addCertPathChecker(revocationChecker);
        validator.validate(path, parameters);
    }

    private UUID setUp() {
        return pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName()).id();
    }

    private void revoke(UUID leafId) {
        // Whole seconds, as RevocationService passes them.
        pkiAdministration.revoke(new RevokeRequest(seeded.organizationId(), leafId,
                RevocationReason.PRIVILEGE_WITHDRAWN, null, Instant.now().truncatedTo(ChronoUnit.SECONDS)));
    }

    /**
     * What setup leaves, minus the OCSP responder: an intermediate under the
     * real root with its key stored.
     */
    private X509Certificate insertIntermediateWithoutResponder() {
        final var root = platformRoot.requireSigningRoot();
        final var keyPair = certificateAuthority.generateKeyPair();
        final var now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        final var certificate = certificateAuthority.issueIntermediate(keyPair.getPublic(),
                SubjectNames.intermediate(seeded.organizationName(), 2026), root.privateKey(), root.certificate(),
                now.minus(1, ChronoUnit.DAYS), now.plus(365, ChronoUnit.DAYS),
                crlDistributionPoints.forIssuer(root.row().getId()));
        inTransaction(() -> {
            final var row = certificateRepository.insert(Certificate.issued(seeded.organizationId(),
                    CertificateType.INTERMEDIATE, certificate, root.row().getId(), Instant.now()));
            keyVault.storePrivateKey(row.getId(), keyPair.getPrivate(), Instant.now());
            return row;
        });
        return certificate;
    }

    private static byte[] requestFor(X509Certificate issuer, BigInteger serialNumber) throws Exception {
        final var certificateId = new CertificateID(new JcaDigestCalculatorProviderBuilder().build()
                .get(CertificateID.HASH_SHA1), new JcaX509CertificateHolder(issuer), serialNumber);
        return new OCSPReqBuilder().addRequest(certificateId).build().getEncoded();
    }

    private HttpResponse<byte[]> post(URI address, byte[] request) throws Exception {
        return httpClient.send(HttpRequest.newBuilder(address)
                .header("Content-Type", "application/ocsp-request")
                .POST(HttpRequest.BodyPublishers.ofByteArray(request))
                .build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static Object singleStatus(byte[] encodedResponse) throws Exception {
        final var response = new OCSPResp(encodedResponse);
        assertThat(response.getStatus(), is(OCSPRespBuilder.SUCCESSFUL));
        return ((BasicOCSPResp) response.getResponseObject()).getResponses()[0].getCertStatus();
    }

    /**
     * The OCSP address in the leaf's Authority Information Access.
     */
    private static URI ocspAddressOf(X509Certificate certificate) throws IOException {
        final var access = AuthorityInformationAccess.getInstance(JcaX509ExtensionUtils.parseExtensionValue(
                certificate.getExtensionValue(Extension.authorityInfoAccess.getId())));
        final var description = access.getAccessDescriptions()[0];
        assertThat(description.getAccessMethod(), is(AccessDescription.id_ad_ocsp));
        return URI.create(ASN1IA5String.getInstance(description.getAccessLocation().getName()).getString());
    }

    private X509Certificate certificateOf(UUID certificateId) {
        return inTransaction(() -> PemEncoding.decodeCertificate(
                certificateRepository.findById(certificateId).orElseThrow().getCertificatePem()));
    }

    private X509Certificate leafCertificateOf(Issued issued) {
        return certificateOf(issued.leafId());
    }

    private List<AuditLog> auditEntries(String action) {
        return inTransaction(() -> entityManager
                .createQuery("FROM AuditLog WHERE organizationId = :organizationId AND action = :action",
                        AuditLog.class)
                .setParameter("organizationId", seeded.organizationId())
                .setParameter("action", action)
                .getResultList());
    }

    /**
     * Submits a request and approves it through the real signing flow.
     */
    private Issued issue() {
        final var submitted = inTransaction(() -> requestService.submitRequest(new RequestCreate()
                .setOrganizationId(seeded.organizationId())
                .setTemplateId(seeded.templateId())
                .setEmail("ocsp-resident+" + System.nanoTime() + "@example.test")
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
                .setName("OCSP Flow Barangay " + System.nanoTime())
                .setCode("OCSP-" + System.nanoTime())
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
                .setFirstName("Answering")
                .setLastName("Official")
                .setEmail("ocsp-owner+" + System.nanoTime() + "@example.test")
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
