package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.RequestCreate;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Request;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.testing.CmsSignatures;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * Approve end to end against MySQL: render (mocked, so LibreOffice isn't
 * needed), stamp, sign inside the PDF under the organization's
 * intermediate, save.
 */
@QuarkusTest
class DocumentIssuanceTest {

    @Inject
    DocumentService documentService;

    @Inject
    RequestService requestService;

    @Inject
    PkiAdministration pkiAdministration;

    @Inject
    EntityManager entityManager;

    @InjectMock
    DocumentGenerationService generationService;

    // Submitting a request would otherwise try to reach the real mailer.
    @InjectMock
    MailService mailService;

    private Seeded seeded;

    @BeforeEach
    void seedPendingRequest() throws IOException {
        seeded = QuarkusTransaction.requiringNew().call(this::seed);
        final var renderedPdf = blankPdf();
        given(generationService.generate(any(), any(Instant.class))).willReturn(renderedPdf);
    }

    @Test
    void approve_savesASignedDocumentAndCompletesTheRequest() throws Exception {
        pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName());

        final var issued = documentService.issueForRequest(seeded.requestId(), seeded.organizationId(),
                seeded.staffId());

        assertThat(issued, is(true));
        assertThat(requestStatus(), is(Request.Status.COMPLETED));
        final var document = issuedDocuments().getFirst();
        assertThat(document.getFileHash(), is(DocumentHash.sha256Hex(document.getDocumentData())));
        assertThat(document.getSignedAt(), is(document.getIssuedAt()));
        assertThat(pageOneText(document.getDocumentData()), containsString("Ref " + seeded.referenceNumber()));

        final var leaf = leafCertificate(document.getCertificateId());
        assertThat(leaf.getSubjectX500Principal().getName(), containsString("CN=" + seeded.referenceNumber()));
        assertThat(leaf.getSubjectX500Principal().getName(), containsString("OU=Approved by Issuing Staff"));
        final var storedSignature = Base64.getDecoder().decode(document.getDigitalSignature());
        assertThat(CmsSignatures.verifies(storedSignature, signedContent(document.getDocumentData()), leaf),
                is(true));
    }

    @Test
    void approve_embedsTheSignatureInThePdfForPdfReaders() throws Exception {
        pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName());

        documentService.issueForRequest(seeded.requestId(), seeded.organizationId(), seeded.staffId());

        final var document = issuedDocuments().getFirst();
        final var pdfBytes = document.getDocumentData();
        final var signature = onlySignature(pdfBytes);
        assertThat(signature.getSubFilter(), is(PDSignature.SUBFILTER_ETSI_CADES_DETACHED.getName()));
        assertThat(signature.getName(), is("Issuing Staff"));
        assertThat(signature.getSignDate().toInstant(), is(document.getSignedAt()));
        final var embeddedSignature = signature.getContents(pdfBytes);
        final var storedSignature = Base64.getDecoder().decode(document.getDigitalSignature());
        assertArrayEquals(storedSignature, Arrays.copyOf(embeddedSignature, storedSignature.length));

        final var leaf = leafCertificate(document.getCertificateId());
        assertThat(CmsSignatures.verifies(embeddedSignature, signature.getSignedContent(pdfBytes), leaf), is(true));
        assertThat(CmsSignatures.certificates(embeddedSignature), hasSize(3));
    }

    @Test
    void approve_signatureNoLongerVerifiesOnceACoveredByteChanges() throws Exception {
        pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName());

        documentService.issueForRequest(seeded.requestId(), seeded.organizationId(), seeded.staffId());

        final var document = issuedDocuments().getFirst();
        final var tampered = document.getDocumentData().clone();
        tampered[100] ^= 0x01;
        final var storedSignature = Base64.getDecoder().decode(document.getDigitalSignature());
        assertThat(CmsSignatures.verifies(storedSignature, signedContent(tampered),
                leafCertificate(document.getCertificateId())), is(false));
    }

    @Test
    void approve_withoutSigningSetUp_refusesAndLeavesTheRequestPending() {
        final var exception = assertThrows(BusinessException.class, () -> documentService.issueForRequest(
                seeded.requestId(), seeded.organizationId(), seeded.staffId()));

        assertThat(exception.getMessageCode(), is(MessageCode.SIGNING_NOT_SET_UP));
        assertThat(requestStatus(), is(Request.Status.PENDING));
        assertThat(issuedDocuments(), hasSize(0));
    }

    @Test
    void approve_whenRenderingFails_refusesAndLeavesTheRequestPending() {
        pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName());
        given(generationService.generate(any(), any(Instant.class)))
                .willThrow(BusinessException.documentRenderFailed(seeded.referenceNumber()));

        final var exception = assertThrows(BusinessException.class, () -> documentService.issueForRequest(
                seeded.requestId(), seeded.organizationId(), seeded.staffId()));

        assertThat(exception.getMessageCode(), is(MessageCode.DOCUMENT_RENDER_FAILED));
        assertThat(requestStatus(), is(Request.Status.PENDING));
        assertThat(issuedDocuments(), hasSize(0));
        assertThat(leafCount(), is(0L));
    }

    private Request.Status requestStatus() {
        return QuarkusTransaction.requiringNew().call(() ->
                entityManager.find(Request.class, seeded.requestId()).getStatus());
    }

    private List<Document> issuedDocuments() {
        return QuarkusTransaction.requiringNew().call(() -> entityManager
                .createQuery("FROM Document WHERE request.id = :requestId", Document.class)
                .setParameter("requestId", seeded.requestId())
                .getResultList());
    }

    private long leafCount() {
        return QuarkusTransaction.requiringNew().call(() -> ((Number) entityManager
                .createNativeQuery("SELECT COUNT(*) FROM certificate WHERE organization_id = :organizationId"
                        + " AND cert_type = 'LEAF'")
                .setParameter("organizationId", seeded.organizationId().toString())
                .getSingleResult()).longValue());
    }

    private X509Certificate leafCertificate(UUID certificateId) throws Exception {
        final var pem = QuarkusTransaction.requiringNew().call(() -> (String) entityManager
                .createNativeQuery("SELECT certificate_pem FROM certificate WHERE id = :id AND cert_type = 'LEAF'")
                .setParameter("id", certificateId.toString())
                .getSingleResult());
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
    }

    private Seeded seed() {
        final var organization = new Organization()
                .setType(Organization.Type.BARANGAY)
                .setName("Issuance Test Barangay " + System.nanoTime())
                .setCode("ISS-" + System.nanoTime())
                .setActive(true);
        entityManager.persist(organization);

        final var template = new DocumentTemplate()
                .setOrganization(organization)
                .setDocType(DocumentTemplate.DocType.BARANGAY_CLEARANCE)
                .setName("Barangay Clearance " + System.nanoTime())
                .setTemplateData("template placeholder".getBytes(StandardCharsets.UTF_8))
                .setMimeType(DocumentGenerationService.MIME_DOCX)
                .setActive(true);
        entityManager.persist(template);

        final var staff = new Staff()
                .setOrganization(organization)
                .setFirstName("Issuing")
                .setLastName("Staff")
                .setEmail("issuer+" + System.nanoTime() + "@example.test")
                .setPasswordHash("$2a$10$placeholderhashvaluefortestsxxxxxxxxxxxxxxxxxxxxxxx")
                .setRole(Staff.Role.ADMIN)
                .setActive(true);
        entityManager.persist(staff);
        entityManager.flush();

        final var submitted = requestService.submitRequest(new RequestCreate()
                .setOrganizationId(organization.getId())
                .setTemplateId(template.getId())
                .setEmail("resident+" + System.nanoTime() + "@example.test")
                .setFirstName("Test")
                .setLastName("Resident")
                .setSex("F")
                .setDateOfBirth(LocalDate.of(1990, 1, 1))
                .setStreet("Mabini St.")
                .setIdImageData(new byte[]{1, 2, 3, 4})
                .setPurpose("employment"));
        return new Seeded(organization.getId(), organization.getName(), staff.getId(), submitted.getId(),
                submitted.getReferenceNumber());
    }

    private static byte[] blankPdf() throws IOException {
        try (final var document = new PDDocument()) {
            document.addPage(new PDPage(PDRectangle.A4));
            final var output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private static PDSignature onlySignature(byte[] pdfBytes) throws IOException {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var signatures = document.getSignatureDictionaries();
            assertThat(signatures, hasSize(1));
            return signatures.getFirst();
        }
    }

    /**
     * The bytes the signature covers, read by the byte range of the
     * untampered document's signature field.
     */
    private byte[] signedContent(byte[] pdfBytes) throws IOException {
        final var original = issuedDocuments().getFirst().getDocumentData();
        return onlySignature(original).getSignedContent(pdfBytes);
    }

    private static String pageOneText(byte[] pdfBytes) throws IOException {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var stripper = new PDFTextStripper();
            stripper.setEndPage(1);
            return stripper.getText(document);
        }
    }

    private record Seeded(UUID organizationId, String organizationName, UUID staffId, UUID requestId,
                          String referenceNumber) {
    }
}
