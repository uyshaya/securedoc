package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.dto.RequestCreate;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * Verification end to end against MySQL: a request approved through the
 * real signing flow (rendering mocked, so LibreOffice isn't needed), then
 * checked the way the verifier portal checks it.
 */
@QuarkusTest
class SignedDocumentVerificationTest {

    @Inject
    VerificationService verificationService;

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

    private Issued issued;

    @BeforeEach
    void issueSignedDocument() throws IOException {
        final var renderedPdf = blankPdf();
        given(generationService.generate(any(), any(Instant.class))).willReturn(renderedPdf);
        final var seeded = QuarkusTransaction.requiringNew().call(this::seed);
        pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName());
        documentService.issueForRequest(seeded.requestId(), seeded.organizationId(), seeded.staffId());
        issued = QuarkusTransaction.requiringNew().call(() -> issuedFor(seeded));
    }

    @Test
    void verifyByToken_reportsAnApprovedDocumentValidWithItsApprover() {
        final var view = verificationService.verifyByToken(issued.verificationToken()).orElseThrow();

        assertThat(view.getResult(), is(Result.VALID));
        assertThat(view.getApproverName(), is("Issuing Staff"));
        assertThat(view.getOrganizationName(), is(issued.organizationName()));
        assertThat(view.getReferenceNumber(), is(issued.referenceNumber()));
    }

    @Test
    void verifyByReference_reportsTheSameDocumentValid() {
        final var view = verificationService.verifyByReference(issued.referenceNumber()).orElseThrow();

        assertThat(view.getResult(), is(Result.VALID));
    }

    @Test
    void verifyByToken_reportsTamperedOnceAStoredByteChanges() {
        QuarkusTransaction.requiringNew().run(() -> {
            final var document = entityManager.find(Document.class, issued.documentId());
            final var altered = document.getDocumentData().clone();
            altered[100] ^= 0x01;
            document.setDocumentData(altered);
        });

        assertThat(verificationService.verifyByToken(issued.verificationToken()).orElseThrow().getResult(),
                is(Result.TAMPERED));
    }

    @Test
    void verifyByToken_reportsRevokedOnceTheLeafIsRevoked() {
        QuarkusTransaction.requiringNew().run(() -> entityManager
                .createNativeQuery("UPDATE certificate SET revoked_at = :revokedAt WHERE id = :id")
                .setParameter("revokedAt", Instant.now())
                .setParameter("id", issued.leafId().toString())
                .executeUpdate());

        assertThat(verificationService.verifyByToken(issued.verificationToken()).orElseThrow().getResult(),
                is(Result.REVOKED));
    }

    @Test
    void verifyPage_openedFromTheQrCode_showsTheResultStraightAway() {
        final var page = RestAssured.given()
                .queryParam("token", issued.verificationToken())
                .get("/verify.xhtml")
                .then().statusCode(200)
                .extract().asString();

        assertThat(page, containsString("verify-result-VALID"));
        assertThat(page, containsString("Issuing Staff"));
        assertThat(page, containsString(issued.referenceNumber()));
    }

    @Test
    void verifyPage_withUnknownToken_showsNotFound() {
        final var page = RestAssured.given()
                .queryParam("token", UUID.randomUUID().toString())
                .get("/verify.xhtml")
                .then().statusCode(200)
                .extract().asString();

        assertThat(page, containsString("No issued document matches"));
    }

    @Test
    void verifyByToken_withUnknownToken_findsNothing() {
        assertThat(verificationService.verifyByToken(UUID.randomUUID().toString()).isEmpty(), is(true));
    }

    private Issued issuedFor(Seeded seeded) {
        final var document = entityManager
                .createQuery("FROM Document WHERE request.id = :requestId", Document.class)
                .setParameter("requestId", seeded.requestId())
                .getSingleResult();
        return new Issued(document.getId(), document.getVerificationToken(), document.getCertificateId(),
                seeded.referenceNumber(), seeded.organizationName());
    }

    private Seeded seed() {
        final var organization = new Organization()
                .setType(Organization.Type.BARANGAY)
                .setName("Verification Signed Barangay " + System.nanoTime())
                .setCode("VSB-" + System.nanoTime())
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
                .setEmail("verifier-issuer+" + System.nanoTime() + "@example.test")
                .setPasswordHash("$2a$10$placeholderhashvaluefortestsxxxxxxxxxxxxxxxxxxxxxxx")
                .setRole(Staff.Role.ADMIN)
                .setActive(true);
        entityManager.persist(staff);
        entityManager.flush();

        final var submitted = requestService.submitRequest(new RequestCreate()
                .setOrganizationId(organization.getId())
                .setTemplateId(template.getId())
                .setEmail("verifier-resident+" + System.nanoTime() + "@example.test")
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

    private record Seeded(UUID organizationId, String organizationName, UUID staffId, UUID requestId,
                          String referenceNumber) {
    }

    private record Issued(UUID documentId, String verificationToken, UUID leafId, String referenceNumber,
                          String organizationName) {
    }
}
