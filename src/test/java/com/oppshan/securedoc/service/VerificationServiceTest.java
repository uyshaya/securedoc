package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.dto.RequestCreate;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Request;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.repository.OrganizationRepository;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class VerificationServiceTest {

    @Inject
    VerificationService verificationService;

    @Inject
    RequestService requestService;

    @Inject
    OrganizationRepository organizationRepository;

    @Inject
    EntityManager entityManager;

    // Submitting a request would otherwise try to reach the real mailer.
    @InjectMock
    MailService mailService;

    @Test
    @Transactional
    void shouldReportUnsignedWhenAnUnsignedDocumentsBytesMatchRecordedHash() {
        final var issued = issueDocument("VRF-OK-", "%PDF issued bytes".getBytes(StandardCharsets.UTF_8), null);

        final var result = verificationService.verifyByReference(issued.referenceNumber());

        assertThat(result.isPresent(), is(true));
        final var view = result.orElseThrow();
        assertThat(view.getResult(), is(DocumentVerificationView.Result.UNSIGNED));
        assertThat(view.getApproverName(), is(nullValue()));
        assertThat(view.getReferenceNumber(), is(issued.referenceNumber()));
        assertThat(view.getDocumentName(), is(issued.templateName()));
        assertThat(view.getOrganizationName(), is(issued.organizationName()));
        assertThat(view.getHolderName(), is("Test Q Resident"));
        assertThat(view.getFileHash(), is(issued.fileHash()));
    }

    @Test
    @Transactional
    void shouldReportTamperedWhenStoredBytesNoLongerMatchRecordedHash() {
        final var recordedHash = DocumentHash.sha256Hex("original bytes".getBytes(StandardCharsets.UTF_8));
        final var issued = issueDocument("VRF-TMP-",
                "altered bytes".getBytes(StandardCharsets.UTF_8), recordedHash);

        final var view = verificationService.verifyByReference(issued.referenceNumber()).orElseThrow();

        assertThat(view.getResult(), is(DocumentVerificationView.Result.TAMPERED));
    }

    @Test
    @Transactional
    void shouldMatchReferenceIgnoringCaseAndSurroundingSpaces() {
        final var issued = issueDocument("VRF-CASE-", "%PDF bytes".getBytes(StandardCharsets.UTF_8), null);

        final var typed = "  " + issued.referenceNumber().toUpperCase(Locale.ROOT) + "  ";
        final var result = verificationService.verifyByReference(typed);

        assertThat(result.isPresent(), is(true));
        assertThat(result.orElseThrow().getReferenceNumber(), is(issued.referenceNumber()));
    }

    @Test
    @Transactional
    void shouldReturnEmptyForRequestWithoutIssuedDocument() {
        final var organization = seedOrganization("VRF-PEND-");
        final var template = seedTemplate(organization);
        final var pending = requestService.submitRequest(newRequestCreate(organization, template));
        entityManager.flush();

        assertThat(verificationService.verifyByReference(pending.getReferenceNumber()).isEmpty(), is(true));
    }

    @Test
    @Transactional
    void shouldReturnEmptyForUnknownReference() {
        assertThat(verificationService.verifyByReference(UUID.randomUUID().toString()).isEmpty(), is(true));
    }

    @Test
    void shouldReturnEmptyForBlankReference() {
        assertThat(verificationService.verifyByReference(null).isEmpty(), is(true));
        assertThat(verificationService.verifyByReference("").isEmpty(), is(true));
        assertThat(verificationService.verifyByReference("   ").isEmpty(), is(true));
    }

    /**
     * Submits a request and persists a Document for it, the way approval
     * does. {@code recordedHash} null means "hash the bytes honestly";
     * passing a different hash simulates bytes altered after issuance.
     */
    private IssuedDocument issueDocument(String codePrefix, byte[] bytes, String recordedHash) {
        final var organization = seedOrganization(codePrefix);
        final var template = seedTemplate(organization);
        final var staff = seedStaff(organization);
        final var submitted = requestService.submitRequest(newRequestCreate(organization, template));
        entityManager.flush();

        final var request = entityManager.find(Request.class, submitted.getId());
        final var fileHash = recordedHash == null ? DocumentHash.sha256Hex(bytes) : recordedHash;
        final var document = new Document()
                .setRequest(request)
                .setIssuedBy(staff)
                .setFileName("Barangay Clearance - " + submitted.getReferenceNumber() + ".pdf")
                .setDocumentData(bytes)
                .setFileSize(bytes.length)
                .setFileHash(fileHash)
                .setVerificationToken(UUID.randomUUID().toString())
                .setIssuedAt(Instant.now().truncatedTo(ChronoUnit.SECONDS));
        entityManager.persist(document);
        request.setStatus(Request.Status.COMPLETED);
        entityManager.flush();

        return new IssuedDocument(submitted.getReferenceNumber(), template.getName(),
                organization.getName(), fileHash);
    }

    private Organization seedOrganization(String codePrefix) {
        final var organization = new Organization()
                .setType(Organization.Type.BARANGAY)
                .setName("Verification Test Barangay " + codePrefix)
                .setCode(codePrefix + System.nanoTime())
                .setActive(true);
        organizationRepository.insertWithSession(organization);
        entityManager.flush();
        return organization;
    }

    private DocumentTemplate seedTemplate(Organization organization) {
        final var template = new DocumentTemplate()
                .setOrganization(organization)
                .setDocType(DocumentTemplate.DocType.BARANGAY_CLEARANCE)
                .setName("Barangay Clearance " + System.nanoTime())
                .setTemplateData("template placeholder".getBytes(StandardCharsets.UTF_8))
                .setMimeType("application/pdf")
                .setActive(true);
        entityManager.persist(template);
        entityManager.flush();
        return template;
    }

    private Staff seedStaff(Organization organization) {
        final var staff = new Staff()
                .setOrganization(organization)
                .setFirstName("Issuing")
                .setLastName("Staff")
                .setEmail("issuer+" + System.nanoTime() + "@example.test")
                .setPasswordHash("$2a$10$placeholderhashvaluefortestsxxxxxxxxxxxxxxxxxxxxxxx")
                .setRole(Staff.Role.STAFF)
                .setActive(true);
        entityManager.persist(staff);
        entityManager.flush();
        return staff;
    }

    private static RequestCreate newRequestCreate(Organization organization, DocumentTemplate template) {
        return new RequestCreate()
                .setOrganizationId(organization.getId())
                .setTemplateId(template.getId())
                .setEmail("verify+" + System.nanoTime() + "@example.test")
                .setFirstName("Test")
                .setMiddleName("Q")
                .setLastName("Resident")
                .setSex("M")
                .setDateOfBirth(LocalDate.of(1990, 1, 1))
                .setStreet("Mabini St.")
                .setIdImageData(new byte[]{1, 2, 3, 4})
                .setPurpose("employment");
    }

    private record IssuedDocument(String referenceNumber, String templateName,
                                  String organizationName, String fileHash) {
    }
}
